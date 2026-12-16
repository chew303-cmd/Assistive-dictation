package com.assistive.backend.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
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
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "assistive.vision.mode=fake")
class ParentReportTests {
    private static final String CHILD = "parent-report-child";
    private static final String OTHER = "parent-report-other";
    private static final String DEVICE = "parent-report-device";
    private static final byte[] PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private long childId;
    private long otherId;
    private String childJwt;
    private String otherJwt;

    @BeforeEach
    void users() throws Exception {
        childId = ensureUser(CHILD, "报告小孩", "13800001001", "parent-report-child@example.com");
        otherId = ensureUser(OTHER, "另一个孩子", "13800001002", "parent-report-other@example.com");
        clear(childId);
        clear(otherId);
        childJwt = token(CHILD);
        otherJwt = token(OTHER);
    }

    @AfterEach
    void cleanup() {
        if (childJwt != null) {
            try {
                send("DELETE", "/api/account/device", "", auth(childJwt));
            } catch (Exception ignored) {
                // 清理失败时下面的删表仍会卸掉绑定。
            }
        }
        clear(childId);
        clear(otherId);
    }

    @Test
    void reportCountsCausesLessonsAndStaysInsideTheAccount() throws Exception {
        send("PUT", "/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth(childJwt));

        List<JsonNode> early = play(1, answer("mak", null), answer("cake", null), answer("game", null));
        assertEquals("make", early.get(0).path("expectedSpelling").asText());
        backdate(early, earlyWhen());

        List<JsonNode> middle = play(1, answer("dog", 2), answer("name", null), answer("lake", null));
        assertEquals("take", middle.get(0).path("expectedSpelling").asText());
        backdate(middle, LocalDateTime.now(ZoneOffset.UTC).minusDays(10));

        List<JsonNode> old = play(3, answer("shair", null), answer("chick", null), answer("lunch", null));
        assertEquals("chair", old.get(0).path("expectedSpelling").asText());
        backdate(old, LocalDateTime.now(ZoneOffset.UTC).minusDays(40));

        List<JsonNode> recent = play(2, answer("ship", null), answer("fish", null), answer("shop", null));
        assertEquals("ship", recent.get(0).path("expectedSpelling").asText());
        assertTrue(recent.stream().allMatch(item -> item.path("correct").asBoolean()));

        String taskId = finishLesson("yuwen", "草原");
        HttpResult graded = upload("/api/grading/tasks/" + taskId);
        assertEquals(200, graded.status(), graded.body().toString());
        assertEquals("绿毯", graded.body().path("data").path("words").get(0).path("expected").asText());
        assertEquals("线条", graded.body().path("data").path("words").get(1).path("expected").asText());
        HttpResult overridden = send("PUT", "/api/grading/tasks/" + taskId + "/words/1",
                "{\"recognized\":\"绿坦\"}", auth(childJwt));
        assertEquals(200, overridden.status(), overridden.body().toString());
        assertFalse(overridden.body().path("data").path("words").get(0).path("correct").asBoolean());
        assertTrue(overridden.body().path("data").path("words").get(0).path("detail").asText().contains("写成"));

        JsonNode week = report("7d", childJwt);
        assertEquals("7d", week.path("range").asText());
        assertEquals("最近 7 天", week.path("rangeLabel").asText());
        assertFalse(week.path("empty").asBoolean());
        assertEquals(3, week.path("sessionCount").asInt(), week.toString());
        assertEquals(0, week.path("remedialCount").asInt());
        assertEquals(25, week.path("answered").asInt(), week.toString());
        assertEquals(14, week.path("correct").asInt(), week.toString());
        assertEquals(56.0, week.path("accuracy").asDouble(), 0.05);
        assertEquals(0, cause(week, ErrorDiagnosis.CANNOT_READ));
        assertEquals(1, cause(week, ErrorDiagnosis.UNSTABLE));
        assertEquals(0, cause(week, ErrorDiagnosis.CONFUSED));
        assertEquals(9, cause(week, "MISSING_CHAR"));
        assertEquals(0, cause(week, "EXTRA_CHAR"));
        assertEquals(1, cause(week, "WRONG_CHAR"));
        assertTrue(week.path("summary").asText().contains("英语正确率从 66.7% 升到 100%"), week.path("summary").asText());
        assertTrue(week.path("summary").asText().contains("漏字是主要错因"), week.path("summary").asText());
        assertEquals(25, dailyAnswered(week));
        assertTrue(week.path("daily").size() >= 2);

        JsonNode english = subject(week, "english");
        assertEquals("英语", english.path("name").asText());
        assertEquals(2, english.path("sessionCount").asInt());
        assertEquals(6, english.path("answered").asInt());
        assertEquals(5, english.path("correct").asInt());
        assertEquals(83.3, english.path("accuracy").asDouble(), 0.05);
        JsonNode yuwen = subject(week, "yuwen");
        assertEquals("语文", yuwen.path("name").asText());
        assertEquals(1, yuwen.path("sessionCount").asInt());
        assertEquals(19, yuwen.path("answered").asInt());
        assertEquals(9, yuwen.path("correct").asInt());
        assertEquals(47.4, yuwen.path("accuracy").asDouble(), 0.05);

        JsonNode lesson = lesson(week, "草原");
        assertEquals("yuwen", lesson.path("subjectCode").asText());
        assertEquals(19, lesson.path("answered").asInt());
        assertEquals(9, lesson.path("correct").asInt());
        assertEquals(47.4, lesson.path("accuracy").asDouble(), 0.05);
        assertEquals("词尾不发音的 e", lesson(week, "词尾不发音的 e").path("title").asText());
        assertTrue(lesson(week, "词尾不发音的 e").path("label").asText().contains("词表练习"));
        assertTrue(lesson(week, "词尾不发音的 e").path("lessonId").isNull());

        assertEquals(1, week.path("gradingHistory").size());
        JsonNode grade = week.path("gradingHistory").get(0);
        assertEquals(taskId, grade.path("taskId").asText());
        assertEquals("草原", grade.path("title").asText());
        assertEquals(47.4, grade.path("score").asDouble(), 0.05);
        assertEquals(9, grade.path("correct").asInt());
        assertEquals(19, grade.path("total").asInt());
        assertFalse(grade.path("comment").asText().isBlank());

        JsonNode make = word(week, "make");
        assertEquals("mak", make.path("writing").asText());
        assertTrue(make.path("lastWrong").asBoolean());
        assertEquals("WEB", make.path("source").asText());
        assertTrue(make.path("lessonId").isNull());
        JsonNode line = word(week, "线条");
        assertEquals("线", line.path("writing").asText());
        assertEquals("PHOTO", line.path("source").asText());
        assertFalse(line.path("lessonId").isNull());
        JsonNode blanket = word(week, "绿毯");
        assertEquals("绿坦", blanket.path("writing").asText());
        assertFalse(spellings(week.path("unmastered")).contains("take"));
        assertFalse(spellings(week.path("unmastered")).contains("chair"));
        assertFalse(spellings(week.path("unmastered")).contains("ship"));

        assertEquals(1, week.path("lessonActions").size());
        JsonNode action = week.path("lessonActions").get(0);
        assertEquals(lesson.path("lessonId").asText(), action.path("lessonId").asText());
        assertEquals("READ_ONLY", action.path("mode").asText());
        assertTrue(spellings(action.path("words")).contains("线条"));
        assertTrue(spellings(action.path("words")).contains("绿毯"));

        JsonNode month = report("30d", childJwt);
        assertEquals(4, month.path("sessionCount").asInt(), month.toString());
        assertEquals(28, month.path("answered").asInt(), month.toString());
        assertEquals(16, month.path("correct").asInt());
        assertEquals(1, cause(month, ErrorDiagnosis.CANNOT_READ));
        assertEquals(0, cause(month, ErrorDiagnosis.CONFUSED));
        assertTrue(spellings(month.path("unmastered")).contains("take"));
        assertEquals("dog", word(month, "take").path("writing").asText());
        assertFalse(spellings(month.path("unmastered")).contains("chair"));

        JsonNode all = report("all", childJwt);
        assertEquals(5, all.path("sessionCount").asInt(), all.toString());
        assertEquals(31, all.path("answered").asInt());
        assertEquals(18, all.path("correct").asInt());
        assertEquals(1, cause(all, ErrorDiagnosis.CANNOT_READ));
        assertEquals(1, cause(all, ErrorDiagnosis.CONFUSED));
        assertEquals(12, all.path("unmastered").size());
        assertFalse(spellings(all.path("unmastered")).contains("chair"));
        assertTrue(all.path("gradingHistory").size() >= 1);

        JsonNode hidden = report("all", otherJwt);
        assertTrue(hidden.path("empty").asBoolean(), hidden.toString());
        assertEquals(0, hidden.path("answered").asInt());
        assertEquals(0, hidden.path("sessionCount").asInt());
        assertEquals(0, hidden.path("gradingHistory").size());
        assertEquals(0, hidden.path("unmastered").size());
        assertTrue(hidden.path("summary").asText().contains("还没有听写记录"));
        assertFalse(hidden.toString().contains("绿毯"));
        assertFalse(hidden.toString().contains("mak"));
        assertFalse(hidden.toString().contains("shair"));

        HttpResult bad = send("GET", "/api/practice/parent-report?range=year", "", auth(childJwt));
        assertEquals(400, bad.status(), bad.body().toString());
        assertTrue(bad.body().path("message").asText().contains("时间范围"));

        HttpResult anonymous = send("GET", "/api/practice/parent-report", "", Map.of());
        assertEquals(401, anonymous.status(), anonymous.body().toString());
    }

    private JsonNode report(String range, String jwt) throws Exception {
        HttpResult result = send("GET", "/api/practice/parent-report?range=" + range, "", auth(jwt));
        assertEquals(200, result.status(), result.body().toString());
        return result.body().path("data");
    }

    private LocalDateTime earlyWhen() {
        return LocalDate.now(ParentReportService.SHANGHAI).minusDays(6)
                .atStartOfDay(ParentReportService.SHANGHAI).plusHours(2)
                .toInstant().atZone(ZoneOffset.UTC).toLocalDateTime();
    }

    private void backdate(List<JsonNode> items, LocalDateTime when) {
        for (JsonNode item : items) {
            jdbc.sql("UPDATE practice_item SET answered_at = :when WHERE id = :id")
                    .param("when", when).param("id", item.path("itemId").asLong()).update();
        }
    }

    private List<JsonNode> play(int unitId, String... bodies) throws Exception {
        HttpResult started = send("POST", "/api/practice/sessions", "{\"unitId\":" + unitId + "}", auth(childJwt));
        assertEquals(200, started.status(), started.body().toString());
        String sessionId = started.body().path("data").path("sessionId").asText();
        String itemId = started.body().path("data").path("currentItem").path("itemId").asText();
        List<JsonNode> graded = new ArrayList<>();
        for (int index = 0; index < bodies.length; index++) {
            HttpResult result = send("POST", "/api/practice/sessions/" + sessionId + "/items/" + itemId + "/answer",
                    bodies[index], auth(childJwt));
            assertEquals(200, result.status(), result.body().toString());
            graded.add(result.body().path("data").path("item"));
            if (index + 1 < bodies.length) {
                HttpResult session = send("GET", "/api/practice/sessions/" + sessionId, "", auth(childJwt));
                itemId = session.body().path("data").path("currentItem").path("itemId").asText();
            }
        }
        return graded;
    }

    private String finishLesson(String subject, String title) throws Exception {
        long lessonId = lessonId(subject, title);
        HttpResult started = send("POST", "/api/lesson-tasks", "{\"lessonId\":" + lessonId + "}", auth(childJwt));
        assertEquals(200, started.status(), started.body().toString());
        String taskId = started.body().path("data").path("taskId").asText();
        HttpResult finished = send("POST", "/api/lesson-tasks/" + taskId + "/command",
                "{\"action\":\"finish\"}", auth(childJwt));
        assertEquals("FINISHED", finished.body().path("data").path("status").asText());
        return taskId;
    }

    private long lessonId(String subject, String title) throws Exception {
        HttpResult tree = send("GET", "/api/textbooks/tree", "", auth(childJwt));
        for (JsonNode node : tree.body().path("data")) {
            if (!subject.equals(node.path("code").asText())) {
                continue;
            }
            for (JsonNode edition : node.path("editions")) {
                for (JsonNode volume : edition.path("volumes")) {
                    for (JsonNode lesson : volume.path("lessons")) {
                        if (title.equals(lesson.path("title").asText())) {
                            return lesson.path("id").asLong();
                        }
                    }
                }
            }
        }
        throw new AssertionError("没有这一课: " + title);
    }

    private String answer(String spelling, Integer repeats) throws Exception {
        ObjectNode body = json.createObjectNode();
        body.put("answer", spelling);
        if (repeats != null) {
            body.put("repeatCount", repeats);
            body.put("responseMs", repeats >= 2 ? 9000 : 3000);
            if (repeats >= 2) {
                body.put("pauseMs", 400);
            }
        }
        return json.writeValueAsString(body);
    }

    private long ensureUser(String username, String nickname, String phone, String email) throws Exception {
        Long id = jdbc.sql("SELECT id FROM sys_user WHERE username = :name")
                .param("name", username).query(Long.class).optional().orElse(null);
        if (id == null) {
            String body = "{\"username\":\"" + username + "\",\"password\":\"test-device-pass\",\"nickname\":\""
                    + nickname + "\",\"phone\":\"" + phone + "\",\"email\":\"" + email + "\"}";
            HttpResult registered = send("POST", "/auth/register", body, Map.of());
            assertEquals(200, registered.status(), registered.body().toString());
            assertEquals(200, registered.body().path("code").asInt(), registered.body().toString());
            id = jdbc.sql("SELECT id FROM sys_user WHERE username = :name")
                    .param("name", username).query(Long.class).single();
        }
        return id;
    }

    private String token(String username) throws Exception {
        HttpResult login = send("POST", "/auth/login",
                "{\"username\":\"" + username + "\",\"password\":\"test-device-pass\"}", Map.of());
        assertEquals(200, login.status(), login.body().toString());
        return login.body().path("data").path("token").asText();
    }

    private void clear(long userId) {
        jdbc.sql("""
                DELETE p FROM grading_photo p INNER JOIN grading_sheet s ON s.id = p.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("""
                DELETE w FROM grading_word w INNER JOIN grading_sheet s ON s.id = w.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM grading_sheet WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM lesson_task WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_event WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM device_binding WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("""
                DELETE i FROM practice_item i INNER JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId AND source_session_id IS NOT NULL")
                .param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId").param("userId", userId).update();
    }

    private HttpResult upload(String path) throws Exception {
        String boundary = "----MindlinkParent";
        byte[] head = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"images\"; filename=\"page.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[head.length + PNG.length + tail.length];
        System.arraycopy(head, 0, body, 0, head.length);
        System.arraycopy(PNG, 0, body, head.length, PNG.length);
        System.arraycopy(tail, 0, body, head.length + PNG.length, tail.length);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + childJwt)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        return new HttpResult(response.statusCode(), json.readTree(response.body()));
    }

    private Map<String, String> auth(String jwt) {
        return Map.of("Authorization", "Bearer " + jwt);
    }

    private HttpResult send(String method, String path, String body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        headers.forEach(builder::header);
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        String raw = response.body() == null || response.body().isBlank() ? "{}" : response.body();
        return new HttpResult(response.statusCode(), json.readTree(raw));
    }

    private static int cause(JsonNode report, String code) {
        for (JsonNode cause : report.path("causes")) {
            if (code.equals(cause.path("code").asText())) {
                return cause.path("count").asInt();
            }
        }
        throw new AssertionError("没有错因 " + code);
    }

    private static JsonNode subject(JsonNode report, String code) {
        for (JsonNode subject : report.path("subjects")) {
            if (code.equals(subject.path("code").asText())) {
                return subject;
            }
        }
        throw new AssertionError("没有科目 " + code + "：" + report.path("subjects"));
    }

    private static JsonNode lesson(JsonNode report, String title) {
        for (JsonNode lesson : report.path("lessons")) {
            if (title.equals(lesson.path("title").asText())) {
                return lesson;
            }
        }
        throw new AssertionError("没有课 " + title + "：" + report.path("lessons"));
    }

    private static JsonNode word(JsonNode report, String spelling) {
        for (JsonNode word : report.path("unmastered")) {
            if (spelling.equals(word.path("spelling").asText())) {
                return word;
            }
        }
        throw new AssertionError("没有未掌握的词 " + spelling + "：" + report.path("unmastered"));
    }

    private static int dailyAnswered(JsonNode report) {
        int total = 0;
        for (JsonNode day : report.path("daily")) {
            total += day.path("answered").asInt();
        }
        return total;
    }

    private static List<String> spellings(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : array) {
            values.add(node.isTextual() ? node.asText() : node.path("spelling").asText());
        }
        return values;
    }

    private record HttpResult(int status, JsonNode body) {
    }
}
