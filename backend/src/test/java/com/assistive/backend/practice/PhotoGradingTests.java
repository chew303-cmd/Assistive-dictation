package com.assistive.backend.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "assistive.vision.mode=fake")
class PhotoGradingTests {
    private static final String DEVICE = "photo-grade-test";
    private static final byte[] PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private String jwt;
    private long userId;

    @BeforeEach
    void reset() throws Exception {
        userId = jdbc.sql("SELECT id FROM sys_user WHERE username = 'device-demo'")
                .query(Long.class).optional().orElseThrow();
        clear();
        HttpResult login = send("POST", "/auth/login",
                "{\"username\":\"device-demo\",\"password\":\"test-device-pass\"}", Map.of());
        assertEquals(200, login.status(), login.body().toString());
        jwt = login.body().path("data").path("token").asText();
        send("DELETE", "/api/account/device", "", auth());
        send("PUT", "/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth());
    }

    @AfterEach
    void cleanup() throws Exception {
        clear();
        if (jwt != null) {
            send("DELETE", "/api/account/device", "", auth());
        }
    }

    @Test
    void uploadGradesOverrideAndRecordsPhotoSource() throws Exception {
        String taskId = finishLesson("yuwen", "草原");
        HttpResult graded = upload("/api/grading/tasks/" + taskId);
        assertEquals(200, graded.status(), graded.body().toString());
        JsonNode data = graded.body().path("data");
        assertEquals("GRADED", data.path("status").asText());
        assertTrue(data.path("score").asDouble() > 0);
        assertTrue(data.path("comment").asText().contains("写对了"));
        JsonNode second = data.path("words").get(1);
        assertEquals("线条", second.path("expected").asText());
        assertEquals("线", second.path("recognized").asText());
        assertFalse(second.path("correct").asBoolean());
        assertTrue(second.path("detail").asText().contains("条"));
        assertEquals(1, data.path("photos").size());

        double before = data.path("score").asDouble();
        HttpResult fixed = send("PUT", "/api/grading/tasks/" + taskId + "/words/2",
                "{\"recognized\":\"线条\",\"correct\":true}", auth());
        assertEquals(200, fixed.status(), fixed.body().toString());
        assertTrue(fixed.body().path("data").path("words").get(1).path("correct").asBoolean());
        assertTrue(fixed.body().path("data").path("words").get(1).path("manual").asBoolean());
        assertTrue(fixed.body().path("data").path("score").asDouble() > before);

        HttpResult photo = getRaw(data.path("photos").get(0).path("url").asText());
        assertEquals(200, photo.status());
        assertTrue(photo.body().path("bytes").asInt() > 10);

        HttpResult attempts = send("GET", "/api/practice/attempts", "", auth());
        JsonNode line = find(attempts.body().path("data"), "线条");
        assertEquals("PHOTO", line.path("source").asText());
        assertTrue(line.path("correct").asBoolean());
        JsonNode blanket = find(attempts.body().path("data"), "绿毯");
        assertEquals("PHOTO", blanket.path("source").asText());
        assertTrue(blanket.path("correct").asBoolean());
    }

    @Test
    void englishPhotoMistakeKeepsErrorDiagnosis() throws Exception {
        String taskId = finishLesson("english", "Unit 1 How can I get there?");
        HttpResult graded = upload("/api/grading/tasks/" + taskId);
        assertEquals(200, graded.status(), graded.body().toString());
        JsonNode museum = graded.body().path("data").path("words").get(1);
        assertEquals("museum", museum.path("expected").asText());
        assertEquals("museu", museum.path("recognized").asText());
        assertFalse(museum.path("correct").asBoolean());
        assertTrue(museum.path("detail").asText().contains("字母"));

        HttpResult attempts = send("GET", "/api/practice/attempts", "", auth());
        JsonNode row = find(attempts.body().path("data"), "museum");
        assertEquals("PHOTO", row.path("source").asText());
        assertFalse(row.path("correct").asBoolean());
        assertFalse(row.path("errorCause").asText().isBlank());
    }

    @Test
    void customWrongWordsGradeIntoRecordsAndParentReport() throws Exception {
        long lessonId = lessonId("yuwen", "草原");
        HttpResult started = send("POST", "/api/lesson-tasks",
                "{\"lessonId\":" + lessonId + ",\"title\":\"本次错词重练\",\"words\":[\"绿毯\",\"线条\",\"绿毯\"]}", auth());
        assertEquals(200, started.status(), started.body().toString());
        assertEquals(2, started.body().path("data").path("wordCount").asInt());
        assertEquals("绿毯", started.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("线条", started.body().path("data").path("words").get(1).path("word").asText());
        String taskId = started.body().path("data").path("taskId").asText();
        HttpResult finished = send("POST", "/api/lesson-tasks/" + taskId + "/command", "{\"action\":\"finish\"}", auth());
        assertEquals("FINISHED", finished.body().path("data").path("status").asText());

        HttpResult graded = upload("/api/grading/tasks/" + taskId);
        assertEquals(200, graded.status(), graded.body().toString());
        JsonNode data = graded.body().path("data");
        assertEquals(50.0, data.path("score").asDouble(), 0.05);
        assertEquals(2, data.path("words").size());
        assertEquals("绿毯", data.path("words").get(0).path("expected").asText());
        assertTrue(data.path("words").get(0).path("correct").asBoolean());
        assertEquals("线条", data.path("words").get(1).path("expected").asText());
        assertEquals("线", data.path("words").get(1).path("recognized").asText());
        assertFalse(data.path("words").get(1).path("correct").asBoolean());
        assertTrue(data.path("comment").asText().contains("写对了 1 个"));

        HttpResult attempts = send("GET", "/api/practice/attempts", "", auth());
        JsonNode blanket = find(attempts.body().path("data"), "绿毯");
        assertEquals("PHOTO", blanket.path("source").asText());
        assertTrue(blanket.path("correct").asBoolean());
        JsonNode line = find(attempts.body().path("data"), "线条");
        assertEquals("PHOTO", line.path("source").asText());
        assertFalse(line.path("correct").asBoolean());

        HttpResult report = send("GET", "/api/practice/parent-report?range=all", "", auth());
        assertEquals(200, report.status(), report.body().toString());
        JsonNode point = null;
        for (JsonNode item : report.body().path("data").path("gradingHistory")) {
            if (taskId.equals(item.path("taskId").asText())) {
                point = item;
            }
        }
        assertTrue(point != null, report.body().toString());
        assertEquals(50.0, point.path("score").asDouble(), 0.05);
        assertEquals(1, point.path("correct").asInt());
        assertEquals(2, point.path("total").asInt());
        boolean listed = false;
        for (JsonNode word : report.body().path("data").path("unmastered")) {
            if ("线条".equals(word.path("spelling").asText())) {
                listed = true;
                assertEquals("PHOTO", word.path("source").asText());
            }
        }
        assertTrue(listed, report.body().path("data").path("unmastered").toString());
    }

    @Test
    void emptyLessonSaysTheFamilyCanAddWords() throws Exception {
        long lessonId = lessonId("yuwen", "金色的鱼钩");
        HttpResult detail = send("GET", "/api/textbooks/lessons/" + lessonId, "", auth());
        assertEquals(200, detail.status(), detail.body().toString());
        assertEquals(0, detail.body().path("data").path("words").size());
        HttpResult saved = send("PUT", "/api/textbooks/lessons/" + lessonId,
                "{\"verified\":true,\"words\":[{\"word\":\"鱼钩\",\"meaning\":\"\"}]}", auth());
        assertEquals(200, saved.status(), saved.body().toString());
        assertTrue(saved.body().path("data").path("verified").asBoolean());
        assertEquals("鱼钩", saved.body().path("data").path("words").get(0).path("word").asText());
        send("PUT", "/api/textbooks/lessons/" + lessonId, "{\"verified\":false,\"words\":[]}", auth());
    }

    private String finishLesson(String subject, String title) throws Exception {
        long lessonId = lessonId(subject, title);
        HttpResult started = send("POST", "/api/lesson-tasks", "{\"lessonId\":" + lessonId + "}", auth());
        assertEquals(200, started.status(), started.body().toString());
        String taskId = started.body().path("data").path("taskId").asText();
        HttpResult finished = send("POST", "/api/lesson-tasks/" + taskId + "/command", "{\"action\":\"finish\"}", auth());
        assertEquals("FINISHED", finished.body().path("data").path("status").asText());
        return taskId;
    }

    private long lessonId(String subject, String title) throws Exception {
        HttpResult tree = send("GET", "/api/textbooks/tree", "", auth());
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

    private HttpResult upload(String path) throws Exception {
        String boundary = "----MindlinkGrade";
        byte[] head = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"images\"; filename=\"page.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[head.length + PNG.length + tail.length];
        System.arraycopy(head, 0, body, 0, head.length);
        System.arraycopy(PNG, 0, body, head.length, PNG.length);
        System.arraycopy(tail, 0, body, head.length + PNG.length, tail.length);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + jwt)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        return new HttpResult(response.statusCode(), json.readTree(response.body()));
    }

    private HttpResult getRaw(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + jwt)
                .GET().build();
        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        return new HttpResult(response.statusCode(), json.createObjectNode().put("bytes", response.body().length));
    }

    private static JsonNode find(JsonNode rows, String spelling) {
        for (JsonNode row : rows) {
            if (spelling.equals(row.path("spelling").asText())) {
                return row;
            }
        }
        throw new AssertionError("没有找到 " + spelling);
    }

    private Map<String, String> auth() {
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

    private void clear() {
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
        jdbc.sql("""
                DELETE i FROM practice_item i INNER JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId AND source_session_id IS NOT NULL")
                .param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId").param("userId", userId).update();
    }

    private record HttpResult(int status, JsonNode body) {
    }
}
