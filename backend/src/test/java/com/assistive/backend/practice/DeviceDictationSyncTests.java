package com.assistive.backend.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DeviceDictationSyncTests {
    private static final String TOKEN = "test-device-token";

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
        jdbc.sql("DELETE FROM practice_event WHERE user_id = :userId").param("userId", userId).update();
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
    void deviceRoundScoresWithSignalsAndDiagnosis() throws Exception {
        HttpResult missing = post("/api/device/dictation/sessions", "{}", Map.of());
        assertEquals(401, missing.status());

        HttpResult opened = post("/api/device/dictation/sessions",
                "{\"clientSessionId\":\"abcd1234\",\"deviceId\":\"sync-test\"}",
                Map.of("X-Device-Token", TOKEN));
        assertEquals(200, opened.status(), opened.body().toString());
        assertEquals("设备听写", opened.body().path("data").path("unitName").asText());
        assertEquals("IN_PROGRESS", opened.body().path("data").path("status").asText());
        String sessionId = opened.body().path("data").path("sessionId").asText();

        JsonNode apple = answer(sessionId, "apple", "苹果", "apple", "Apple!", 0, 1200);
        assertTrue(apple.path("item").path("correct").asBoolean());
        assertEquals("DEVICE", apple.path("item").path("source").asText());
        assertEquals("IN_PROGRESS", apple.path("status").asText());
        assertTrue(apple.path("item").path("errorCause").isNull() || apple.path("item").path("errorCause").isMissingNode());

        JsonNode fish = answer(sessionId, "fish", "鱼", "fich", "fish", 1, 2200);
        assertFalse(fish.path("item").path("correct").asBoolean());
        assertEquals("fish", fish.path("item").path("expectedSpelling").asText());
        assertEquals(ErrorDiagnosis.CONFUSED, fish.path("item").path("errorCause").asText());
        assertEquals("sh_as_ch", fish.path("item").path("errorRule").asText());
        assertEquals(1, fish.path("item").path("repeatCount").asInt());
        assertEquals(2200, fish.path("item").path("responseMs").asLong());
        assertEquals("fish", fish.path("item").path("asrText").asText());

        JsonNode cat = answer(sessionId, "cat", "猫", "kat", "K A T", 2, 9000);
        assertFalse(cat.path("item").path("correct").asBoolean());
        assertEquals(ErrorDiagnosis.UNSTABLE, cat.path("item").path("errorCause").asText());
        assertEquals("near_miss", cat.path("item").path("errorRule").asText());
        assertTrue(cat.path("item").path("suggestion").asText().length() > 0);

        String fishCode = jdbc.sql("""
                SELECT knowledge_code FROM practice_item WHERE id = :id
                """).param("id", fish.path("item").path("itemId").asLong()).query(String.class).single();
        String appleCode = jdbc.sql("""
                SELECT knowledge_code FROM practice_item WHERE id = :id
                """).param("id", apple.path("item").path("itemId").asLong()).query(String.class).single();
        String source = jdbc.sql("SELECT source FROM practice_item WHERE id = :id")
                .param("id", cat.path("item").path("itemId").asLong()).query(String.class).single();
        assertEquals("sh", fishCode);
        assertEquals("unclassified", appleCode);
        assertEquals("DEVICE", source);

        HttpResult finished = post("/api/device/dictation/sessions/" + sessionId + "/finish", "{}",
                Map.of("X-Device-Token", TOKEN));
        assertEquals(200, finished.status(), finished.body().toString());
        assertEquals("COMPLETED", finished.body().path("data").path("status").asText());

        HttpResult late = answerRaw(sessionId, "cat", "猫", "cat", "cat", 0, 1000);
        assertEquals(409, late.status());

        HttpResult attempts = get("/api/practice/attempts", auth());
        assertEquals(200, attempts.status(), attempts.body().toString());
        JsonNode rows = attempts.body().path("data");
        assertEquals(3, rows.size());
        JsonNode fishAttempt = find(rows, "fish");
        assertEquals("DEVICE", fishAttempt.path("source").asText());
        assertEquals(ErrorDiagnosis.CONFUSED, fishAttempt.path("errorCause").asText());
        assertEquals("知识点混淆", fishAttempt.path("errorCauseLabel").asText());
        assertEquals(1, fishAttempt.path("repeatCount").asInt());
        assertEquals(sessionId, fishAttempt.path("sessionId").asText());

        HttpResult report = get("/api/practice/report", auth());
        assertEquals(200, report.status(), report.body().toString());
        JsonNode data = report.body().path("data");
        assertEquals(3, data.path("answered").asInt());
        assertEquals(1, data.path("correct").asInt());
        assertTrue(data.path("totalRepeats").asInt() >= 3);
        assertTrue(count(data, ErrorDiagnosis.CONFUSED) >= 1);
        assertTrue(count(data, ErrorDiagnosis.UNSTABLE) >= 1);
        JsonNode fishMistake = mistake(data, "sh", "fish");
        assertEquals("fich", fishMistake.path("answer").asText());
        assertEquals(ErrorDiagnosis.CONFUSED, fishMistake.path("errorCause").asText());

        HttpResult units = get("/api/vocabulary/units", auth());
        assertFalse(units.body().path("data").toString().contains("设备听写"));

        HttpResult history = get("/api/practice/sessions?status=COMPLETED&page=1&pageSize=12", auth());
        assertEquals(sessionId, history.body().path("data").path("sessions").get(0).path("sessionId").asText());
        assertEquals("设备听写", history.body().path("data").path("sessions").get(0).path("unitName").asText());
        assertFalse(fishAttempt.path("remedial").asBoolean());
    }

    @Test
    void blankDigitAnswersAndRemedialRoundStaySeparate() throws Exception {
        HttpResult opened = post("/api/device/dictation/sessions",
                "{\"clientSessionId\":\"blank1\",\"deviceId\":\"sync-test\"}",
                Map.of("X-Device-Token", TOKEN));
        assertEquals(200, opened.status(), opened.body().toString());
        String sessionId = opened.body().path("data").path("sessionId").asText();

        JsonNode blank = answer(sessionId, "make", "制作", "", "嗯", 0, 900);
        assertFalse(blank.path("item").path("correct").asBoolean());
        assertEquals(ErrorDiagnosis.CANNOT_READ, blank.path("item").path("errorCause").asText());
        assertEquals("blank", blank.path("item").path("errorRule").asText());
        assertEquals("silent_e", blank.path("item").path("knowledgeCode").asText());

        JsonNode digits = answer(sessionId, "make", "制作", "12", "十二", 0, 900);
        assertFalse(digits.path("item").path("correct").asBoolean());
        assertEquals(ErrorDiagnosis.CANNOT_READ, digits.path("item").path("errorCause").asText());
        assertEquals("not_a_word", digits.path("item").path("errorRule").asText());
        assertEquals("12", digits.path("item").path("submittedAnswer").asText());

        JsonNode slip = answer(sessionId, "make", "制作", "mak3", "mak3", 0, 900);
        assertFalse(slip.path("item").path("correct").asBoolean());
        assertEquals(ErrorDiagnosis.UNSTABLE, slip.path("item").path("errorCause").asText());
        assertEquals("silent_e_missing_e", slip.path("item").path("errorRule").asText());

        HttpResult plan = post("/api/device/dictation/remedial-words", """
                {"knowledgeCode":"sh","cause":"CONFUSED","rule":"sh_as_ch","word":"fish","zh":"鱼","hint":"这个词里是 sh，不是 ch。"}
                """, Map.of("X-Device-Token", TOKEN));
        assertEquals(200, plan.status(), plan.body().toString());
        assertEquals("chair", plan.body().path("data").path("word").asText());
        assertEquals("contrast", plan.body().path("data").path("strategy").asText());
        assertTrue(plan.body().path("data").path("prompt").asText().contains("对比一下，听：椅子"));

        HttpResult remedial = post("/api/device/dictation/sessions",
                "{\"clientSessionId\":\"blank1-r\",\"deviceId\":\"sync-test\",\"remedial\":true,\"sourceSessionId\":\""
                        + sessionId + "\"}",
                Map.of("X-Device-Token", TOKEN));
        assertEquals(200, remedial.status(), remedial.body().toString());
        assertEquals("设备补练", remedial.body().path("data").path("unitName").asText());
        String remedialId = remedial.body().path("data").path("sessionId").asText();
        JsonNode practiced = answer(remedialId, "chair", "椅子", "chair", "chair", 0, 400);
        assertTrue(practiced.path("item").path("correct").asBoolean());

        HttpResult attempts = get("/api/practice/attempts", auth());
        JsonNode chair = find(attempts.body().path("data"), "chair");
        assertTrue(chair.path("remedial").asBoolean());
        assertEquals("设备补练", chair.path("unitName").asText());
        assertEquals(remedialId, chair.path("sessionId").asText());

        HttpResult page = get("/api/practice/remediation", auth());
        assertEquals(200, page.status(), page.body().toString());
        assertTrue(page.body().path("data").path("suggestions").size() >= 1);
        assertTrue(page.body().path("data").path("note").asText().contains("还不会自动安排多天的课"));
    }

    private JsonNode answer(String sessionId, String word, String zh, String spelling, String asr,
                             int repeats, long responseMs) throws Exception {
        HttpResult result = answerRaw(sessionId, word, zh, spelling, asr, repeats, responseMs);
        assertEquals(200, result.status(), result.body().toString());
        return result.body().path("data");
    }

    private HttpResult answerRaw(String sessionId, String word, String zh, String spelling, String asr,
                                  int repeats, long responseMs) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("word", word);
        payload.put("zh", zh);
        payload.put("answer", spelling);
        payload.put("asrText", asr);
        payload.put("repeatCount", repeats);
        payload.put("responseMs", responseMs);
        String body = json.writeValueAsString(payload);
        return post("/api/device/dictation/sessions/" + sessionId + "/answers", body,
                Map.of("X-Device-Token", TOKEN));
    }

    private static JsonNode find(JsonNode rows, String spelling) {
        for (JsonNode row : rows) {
            if (spelling.equals(row.path("spelling").asText())) {
                return row;
            }
        }
        throw new AssertionError("没有找到 " + spelling);
    }

    private static int count(JsonNode report, String cause) {
        for (JsonNode item : report.path("causes")) {
            if (cause.equals(item.path("code").asText())) {
                return item.path("count").asInt();
            }
        }
        return 0;
    }

    private static JsonNode mistake(JsonNode report, String code, String spelling) {
        for (JsonNode concept : report.path("concepts")) {
            if (!code.equals(concept.path("code").asText())) {
                continue;
            }
            for (JsonNode mistake : concept.path("mistakes")) {
                if (spelling.equals(mistake.path("spelling").asText())) {
                    return mistake;
                }
            }
        }
        throw new AssertionError("报告里没有 " + spelling);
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