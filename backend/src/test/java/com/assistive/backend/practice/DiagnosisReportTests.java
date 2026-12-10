package com.assistive.backend.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DiagnosisReportTests {
    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private String jwt;

    @BeforeEach
    void resetDemoPractice() throws Exception {
        Long userId = jdbc.sql("SELECT id FROM sys_user WHERE username = 'device-demo'")
                .query(Long.class).optional().orElseThrow();
        jdbc.sql("""
                DELETE i FROM practice_item i
                INNER JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId AND source_session_id IS NOT NULL")
                .param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId").param("userId", userId).update();
        HttpResult login = post("/auth/login",
                "{\"username\":\"device-demo\",\"password\":\"test-device-pass\"}", Map.of());
        assertEquals(200, login.status(), login.body().toString());
        jwt = login.body().path("data").path("token").asText();
    }

    @Test
    void reportGroupsRealCausesForEveryKnowledgePoint() throws Exception {
        List<JsonNode> graded = new ArrayList<>();
        graded.addAll(play(1, answer("mak", null), answer("ceek", 0), answer("dog", 3)));
        graded.addAll(play(2, answer("ship", 0), answer("fich", 0), answer("sop", 0)));
        graded.addAll(play(3, answer("shair", 0), answer("cick", 0), answer("zzzz", 0)));
        graded.addAll(play(4, answer("bel", 0), answer("hile", 0), answer("qqqq", 0)));
        graded.addAll(play(5, answer("tre", 0), answer("groan", 0), answer("feet", 0)));
        graded.addAll(play(6, answer("bot", 0), answer("ceet", 0), answer("road", 0)));

        assertCause(graded, "make", "mak", ErrorDiagnosis.UNSTABLE, "silent_e_missing_e");
        assertCause(graded, "cake", "ceek", ErrorDiagnosis.CONFUSED, "silent_e_as_ee");
        assertCause(graded, "game", "dog", ErrorDiagnosis.CANNOT_READ, "repeated_still_wrong");
        assertCause(graded, "ship", "ship", null, null);
        assertCause(graded, "fish", "fich", ErrorDiagnosis.CONFUSED, "sh_as_ch");
        assertCause(graded, "chair", "shair", ErrorDiagnosis.CONFUSED, "ch_as_sh");
        assertCause(graded, "bell", "bel", ErrorDiagnosis.UNSTABLE, "double_missing_one");
        assertCause(graded, "tree", "tre", ErrorDiagnosis.UNSTABLE, "ee_missing_one");
        assertCause(graded, "boat", "bot", ErrorDiagnosis.UNSTABLE, "oa_missing_letter");
        assertCause(graded, "road", "road", null, null);

        JsonNode mak = item(graded, "make");
        long makId = mak.path("itemId").asLong();
        String storedCause = jdbc.sql("SELECT error_cause FROM practice_item WHERE id = :id")
                .param("id", makId).query(String.class).single();
        String storedRule = jdbc.sql("SELECT error_rule FROM practice_item WHERE id = :id")
                .param("id", makId).query(String.class).single();
        assertEquals(ErrorDiagnosis.UNSTABLE, storedCause);
        assertEquals("silent_e_missing_e", storedRule);
        assertTrue(jdbc.sql("SELECT error_hint FROM practice_item WHERE id = :id")
                .param("id", makId).query(String.class).single().contains("漏写"));
        String correctCause = jdbc.sql("""
                SELECT error_cause FROM practice_item WHERE id = :id
                """).param("id", item(graded, "ship").path("itemId").asLong()).query(String.class).optional().orElse(null);
        assertTrue(correctCause == null || correctCause.isBlank());

        HttpResult report = get("/api/practice/report", auth());
        assertEquals(200, report.status(), report.body().toString());
        JsonNode data = report.body().path("data");
        assertEquals(18, data.path("answered").asInt());
        assertEquals(3, data.path("correct").asInt());
        Map<String, Integer> causes = Map.of(
                ErrorDiagnosis.CANNOT_READ, count(data, ErrorDiagnosis.CANNOT_READ),
                ErrorDiagnosis.UNSTABLE, count(data, ErrorDiagnosis.UNSTABLE),
                ErrorDiagnosis.CONFUSED, count(data, ErrorDiagnosis.CONFUSED));
        assertTrue(causes.get(ErrorDiagnosis.CANNOT_READ) > 0);
        assertTrue(causes.get(ErrorDiagnosis.UNSTABLE) > 0);
        assertTrue(causes.get(ErrorDiagnosis.CONFUSED) > 0);
        assertEquals(6, data.path("concepts").size());
        for (String code : List.of("silent_e", "sh", "ch", "double_consonant", "ee", "oa")) {
            JsonNode concept = concept(data, code);
            assertTrue(concept.path("answered").asInt() >= 1, code);
            assertTrue(concept.path("mistakes").size() >= 1, code);
        }
        JsonNode make = mistake(data, "silent_e", "make");
        assertEquals(ErrorDiagnosis.UNSTABLE, make.path("errorCause").asText());
        assertEquals("掌握不扎实", make.path("errorCauseLabel").asText());
        assertTrue(make.path("hint").asText().contains("漏写"));
        assertEquals(ErrorDiagnosis.CONFUSED, mistake(data, "sh", "fish").path("errorCause").asText());
        assertEquals(ErrorDiagnosis.CANNOT_READ, mistake(data, "silent_e", "game").path("errorCause").asText());
        assertEquals(3, mistake(data, "silent_e", "game").path("repeatCount").asInt());

        HttpResult attempts = get("/api/practice/attempts", auth());
        assertEquals(200, attempts.status(), attempts.body().toString());
        JsonNode ship = attempt(attempts.body().path("data"), "ship");
        assertTrue(ship.path("correct").asBoolean());
        assertTrue(ship.path("errorCause").isNull() || ship.path("errorCause").isMissingNode());
        JsonNode fish = attempt(attempts.body().path("data"), "fish");
        assertEquals(ErrorDiagnosis.CONFUSED, fish.path("errorCause").asText());
        assertEquals("知识点混淆", fish.path("errorCauseLabel").asText());
    }

    private void assertCause(List<JsonNode> graded, String spelling, String answer, String cause, String rule) {
        JsonNode item = item(graded, spelling);
        assertEquals(answer, item.path("submittedAnswer").asText(), spelling);
        if (cause == null) {
            assertTrue(item.path("correct").asBoolean(), spelling);
            assertTrue(item.path("errorCause").isNull() || item.path("errorCause").isMissingNode(), spelling);
            assertTrue(item.path("suggestion").isNull() || item.path("suggestion").isMissingNode(), spelling);
            return;
        }
        assertEquals(cause, item.path("errorCause").asText(), spelling);
        assertEquals(rule, item.path("errorRule").asText(), spelling);
        assertEquals(ErrorDiagnosis.label(cause), item.path("errorCauseLabel").asText(), spelling);
        assertTrue(item.path("suggestion").asText().length() > 0, spelling);
    }

    private JsonNode item(List<JsonNode> graded, String spelling) {
        return graded.stream().filter(node -> spelling.equals(node.path("expectedSpelling").asText()))
                .findFirst().orElseThrow();
    }

    private JsonNode concept(JsonNode report, String code) {
        for (JsonNode concept : report.path("concepts")) {
            if (code.equals(concept.path("code").asText())) {
                return concept;
            }
        }
        throw new AssertionError("缺少知识点 " + code);
    }

    private JsonNode mistake(JsonNode report, String code, String spelling) {
        for (JsonNode mistake : concept(report, code).path("mistakes")) {
            if (spelling.equals(mistake.path("spelling").asText())) {
                return mistake;
            }
        }
        throw new AssertionError(code + " 缺少错词 " + spelling);
    }

    private int count(JsonNode report, String code) {
        for (JsonNode cause : report.path("causes")) {
            if (code.equals(cause.path("code").asText())) {
                return cause.path("count").asInt();
            }
        }
        return 0;
    }

    private JsonNode attempt(JsonNode attempts, String spelling) {
        for (JsonNode attempt : attempts) {
            if (spelling.equals(attempt.path("spelling").asText())) {
                return attempt;
            }
        }
        throw new AssertionError("作答记录里没有 " + spelling);
    }

    private List<JsonNode> play(int unitId, String... bodies) throws Exception {
        HttpResult started = post("/api/practice/sessions", "{\"unitId\":" + unitId + "}", auth());
        assertEquals(200, started.status(), started.body().toString());
        String sessionId = started.body().path("data").path("sessionId").asText();
        String itemId = started.body().path("data").path("currentItem").path("itemId").asText();
        List<JsonNode> graded = new ArrayList<>();
        for (int index = 0; index < bodies.length; index++) {
            HttpResult result = post("/api/practice/sessions/" + sessionId + "/items/" + itemId + "/answer",
                    bodies[index], auth());
            assertEquals(200, result.status(), result.body().toString());
            graded.add(result.body().path("data").path("item"));
            if (index + 1 < bodies.length) {
                HttpResult session = get("/api/practice/sessions/" + sessionId, auth());
                itemId = session.body().path("data").path("currentItem").path("itemId").asText();
            }
        }
        return graded;
    }

    private String answer(String spelling, Integer repeats) throws Exception {
        ObjectNode body = json.createObjectNode();
        body.put("answer", spelling);
        if (repeats != null) {
            body.put("repeatCount", repeats);
            body.put("responseMs", 3000);
        }
        if (repeats != null && repeats >= 2) {
            body.put("responseMs", 9000);
            body.put("pauseMs", 400);
        }
        return json.writeValueAsString(body);
    }

    private Map<String, String> auth() {
        return Map.of("Authorization", "Bearer " + jwt);
    }

    private HttpResult post(String path, String body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(builder::header);
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new HttpResult(response.statusCode(), json.readTree(response.body()));
    }

    private HttpResult get(String path, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        headers.forEach(builder::header);
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new HttpResult(response.statusCode(), json.readTree(response.body()));
    }

    private record HttpResult(int status, JsonNode body) {
    }
}
