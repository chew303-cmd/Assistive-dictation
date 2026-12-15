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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DeviceBindingTests {
    private static final String TOKEN = "test-device-token";
    private static final String CHILD = "bind-test-child";
    private static final String OTHER = "bind-test-other";
    private static final String PASS = "bind-test-pass";
    private static final String DEVICE = "aa:bb:cc:dd:ee:01";
    private static final String OTHER_DEVICE = "aa:bb:cc:dd:ee:02";
    private static final String UNBOUND = "bind-test-unbound";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        clean();
    }

    @AfterEach
    void cleanup() {
        clean();
    }

    @Test
    void boundDeviceRecordsAnswersEventsAndRemedialOnTheChild() throws Exception {
        String child = login(CHILD);
        String demo = loginDemo();
        HttpResult bound = put("/api/account/device", "{\"deviceId\":\"AA:BB:CC:DD:EE:01\"}", auth(child));
        assertEquals(200, bound.status(), bound.body().toString());
        assertEquals(DEVICE, bound.body().path("data").path("deviceId").asText());

        HttpResult missingToken = post("/api/device/dictation/sessions",
                "{\"deviceId\":\"" + DEVICE + "\"}", Map.of());
        assertEquals(401, missingToken.status());

        String sessionId = openRound(DEVICE, false, null);
        assertEquals(CHILD, ownerOfSession(sessionId));
        JsonNode fish = answer(sessionId, DEVICE, "fish", "鱼", "fich", "fich", 1, 1800);
        assertFalse(fish.path("item").path("correct").asBoolean());
        assertEquals(ErrorDiagnosis.CONFUSED, fish.path("item").path("errorCause").asText());

        HttpResult event = post("/api/device/events", json.writeValueAsString(Map.of("events", List.of(Map.of(
                "type", "word_played",
                "sessionId", sessionId,
                "deviceId", "AA:BB:CC:DD:EE:01",
                "word", "fish")))), Map.of("X-Device-Token", TOKEN));
        assertEquals(200, event.status(), event.body().toString());
        assertEquals(CHILD, ownerOfEvent(sessionId));

        HttpResult finished = post("/api/device/dictation/sessions/" + sessionId + "/finish",
                "{\"deviceId\":\"" + DEVICE + "\"}", Map.of("X-Device-Token", TOKEN));
        assertEquals(200, finished.status(), finished.body().toString());

        String remedialId = openRound(DEVICE, true, sessionId);
        assertEquals(CHILD, ownerOfSession(remedialId));
        assertEquals("设备补练", jdbc.sql("SELECT unit_name FROM practice_session WHERE id = :id")
                .param("id", Long.parseLong(remedialId)).query(String.class).single());
        JsonNode chair = answer(remedialId, DEVICE, "chair", "椅子", "chair", "chair", 0, 400);
        assertTrue(chair.path("item").path("correct").asBoolean());
        HttpResult remedialView = post("/api/device/dictation/sessions/" + remedialId + "/finish",
                "{\"deviceId\":\"" + DEVICE + "\"}", Map.of("X-Device-Token", TOKEN));
        assertEquals(200, remedialView.status(), remedialView.body().toString());
        assertEquals("设备补练", remedialView.body().path("data").path("unitName").asText());

        HttpResult attempts = get("/api/practice/attempts", auth(child));
        assertEquals(200, attempts.status(), attempts.body().toString());
        JsonNode fishAttempt = find(attempts.body().path("data"), "fish");
        JsonNode chairAttempt = find(attempts.body().path("data"), "chair");
        assertEquals(sessionId, fishAttempt.path("sessionId").asText());
        assertEquals("DEVICE", fishAttempt.path("source").asText());
        assertEquals(ErrorDiagnosis.CONFUSED, fishAttempt.path("errorCause").asText());
        assertEquals(remedialId, chairAttempt.path("sessionId").asText());
        assertTrue(chairAttempt.path("remedial").asBoolean());

        HttpResult report = get("/api/practice/report", auth(child));
        assertEquals(200, report.status(), report.body().toString());
        assertTrue(report.body().path("data").path("answered").asInt() >= 2);
        assertTrue(report.body().toString().contains("fish"));
        assertTrue(report.body().toString().contains(ErrorDiagnosis.CONFUSED));

        HttpResult remediation = get("/api/practice/remediation", auth(child));
        assertEquals(200, remediation.status(), remediation.body().toString());
        assertTrue(remediation.body().path("data").path("suggestions").size() >= 1);
        assertTrue(remediation.body().toString().contains("fish"));

        HttpResult childEvents = get("/api/practice/events?sessionKey=" + sessionId, auth(child));
        assertEquals(1, childEvents.body().path("data").size());
        assertEquals("word_played", childEvents.body().path("data").get(0).path("eventType").asText());

        HttpResult demoAttempts = get("/api/practice/attempts", auth(demo));
        assertFalse(listsSession(demoAttempts.body(), sessionId));
        assertFalse(listsSession(demoAttempts.body(), remedialId));
        HttpResult demoEvents = get("/api/practice/events?sessionKey=" + sessionId, auth(demo));
        assertEquals(0, demoEvents.body().path("data").size());
    }

    @Test
    void unboundDeviceStaysOnDemo() throws Exception {
        String child = login(CHILD);
        String demo = loginDemo();
        String sessionId = openRound(UNBOUND, false, null);
        assertEquals("device-demo", ownerOfSession(sessionId));
        JsonNode apple = answer(sessionId, UNBOUND, "apple", "苹果", "apple", "apple", 0, 500);
        assertTrue(apple.path("item").path("correct").asBoolean());
        post("/api/device/events", json.writeValueAsString(Map.of("events", List.of(Map.of(
                "type", "word_played", "sessionId", sessionId, "device", UNBOUND)))),
                Map.of("X-Device-Token", TOKEN));
        assertEquals("device-demo", ownerOfEvent(sessionId));

        String huge = "h".repeat(300);
        String ignored = openRound(huge, false, null);
        assertEquals("device-demo", ownerOfSession(ignored));

        HttpResult childAttempts = get("/api/practice/attempts", auth(child));
        assertFalse(listsSession(childAttempts.body(), sessionId));
        HttpResult demoAttempts = get("/api/practice/attempts", auth(demo));
        assertEquals(sessionId, find(demoAttempts.body().path("data"), "apple").path("sessionId").asText());
    }

    @Test
    void unbindReturnsLaterRoundsToDemo() throws Exception {
        String child = login(CHILD);
        String demo = loginDemo();
        HttpResult bound = put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth(child));
        assertEquals(200, bound.status(), bound.body().toString());

        String first = openRound(DEVICE, false, null);
        answer(first, DEVICE, "apple", "苹果", "apple", "apple", 0, 400);
        assertEquals(CHILD, ownerOfSession(first));

        HttpResult unbound = delete("/api/account/device", auth(child));
        assertEquals(200, unbound.status(), unbound.body().toString());
        assertFalse(unbound.body().path("data").path("bound").asBoolean());

        String second = openRound(DEVICE, false, null);
        answer(second, DEVICE, "cat", "猫", "kat", "kat", 0, 700);
        assertEquals("device-demo", ownerOfSession(second));

        HttpResult childAttempts = get("/api/practice/attempts", auth(child));
        assertEquals(first, find(childAttempts.body().path("data"), "apple").path("sessionId").asText());
        assertFalse(listsSession(childAttempts.body(), second));
        HttpResult demoAttempts = get("/api/practice/attempts", auth(demo));
        assertEquals(second, find(demoAttempts.body().path("data"), "cat").path("sessionId").asText());
        assertFalse(listsSession(demoAttempts.body(), first));
    }

    @Test
    void webBindUnbindAndDuplicateBinding() throws Exception {
        String child = login(CHILD);
        String other = login(OTHER);

        HttpResult anon = get("/api/account/device", Map.of());
        assertEquals(401, anon.status());
        HttpResult byToken = put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}",
                Map.of("X-Device-Token", TOKEN));
        assertEquals(401, byToken.status());

        HttpResult empty = get("/api/account/device", auth(child));
        assertEquals(200, empty.status(), empty.body().toString());
        assertFalse(empty.body().path("data").path("bound").asBoolean());

        HttpResult blank = put("/api/account/device", "{\"deviceId\":\"   \"}", auth(child));
        assertEquals(400, blank.status());
        assertTrue(blank.body().path("message").asText().contains("请填写设备 ID"));
        HttpResult unknown = put("/api/account/device", "{\"deviceId\":\"unknown-device\"}", auth(child));
        assertEquals(400, unknown.status());
        HttpResult tooLong = put("/api/account/device",
                "{\"deviceId\":\"" + "d".repeat(129) + "\"}", auth(child));
        assertEquals(400, tooLong.status());

        HttpResult first = put("/api/account/device", "{\"deviceId\":\"AA:BB:CC:DD:EE:01\"}", auth(child));
        assertEquals(200, first.status(), first.body().toString());
        assertTrue(first.body().path("data").path("bound").asBoolean());
        assertEquals(DEVICE, first.body().path("data").path("deviceId").asText());
        assertFalse(first.body().path("data").path("boundAt").asText().isBlank());

        HttpResult again = put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth(child));
        assertEquals(200, again.status(), again.body().toString());
        assertEquals(first.body().path("data").path("boundAt").asText(),
                again.body().path("data").path("boundAt").asText());
        assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM device_binding WHERE device_id = :id")
                .param("id", DEVICE).query(Long.class).single());

        HttpResult secondDevice = put("/api/account/device", "{\"deviceId\":\"" + OTHER_DEVICE + "\"}", auth(child));
        assertEquals(409, secondDevice.status(), secondDevice.body().toString());
        assertTrue(secondDevice.body().path("message").asText().contains("请先解绑"));

        HttpResult stolen = put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth(other));
        assertEquals(409, stolen.status(), stolen.body().toString());
        assertTrue(stolen.body().path("message").asText().contains("别的账号"));
        HttpResult stillMine = get("/api/account/device", auth(child));
        assertEquals(DEVICE, stillMine.body().path("data").path("deviceId").asText());

        HttpResult removed = delete("/api/account/device", auth(child));
        assertEquals(200, removed.status(), removed.body().toString());
        assertFalse(removed.body().path("data").path("bound").asBoolean());
        HttpResult removedAgain = delete("/api/account/device", auth(child));
        assertEquals(200, removedAgain.status(), removedAgain.body().toString());
        assertFalse(get("/api/account/device", auth(child)).body().path("data").path("bound").asBoolean());

        HttpResult taken = put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth(other));
        assertEquals(200, taken.status(), taken.body().toString());
        assertEquals(DEVICE, taken.body().path("data").path("deviceId").asText());
        HttpResult blocked = put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth(child));
        assertEquals(409, blocked.status());
    }

    private String openRound(String deviceId, boolean remedial, String sourceSessionId) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("clientSessionId", "bind-test");
        payload.put("deviceId", deviceId);
        if (remedial) {
            payload.put("remedial", true);
            payload.put("sourceSessionId", sourceSessionId);
        }
        HttpResult opened = post("/api/device/dictation/sessions", json.writeValueAsString(payload),
                Map.of("X-Device-Token", TOKEN));
        assertEquals(200, opened.status(), opened.body().toString());
        return opened.body().path("data").path("sessionId").asText();
    }

    private JsonNode answer(String sessionId, String deviceId, String word, String zh, String spelling, String asr,
                             int repeats, long responseMs) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("word", word);
        payload.put("zh", zh);
        payload.put("answer", spelling);
        payload.put("asrText", asr);
        payload.put("repeatCount", repeats);
        payload.put("responseMs", responseMs);
        payload.put("deviceId", deviceId);
        HttpResult result = post("/api/device/dictation/sessions/" + sessionId + "/answers",
                json.writeValueAsString(payload), Map.of("X-Device-Token", TOKEN));
        assertEquals(200, result.status(), result.body().toString());
        return result.body().path("data");
    }

    private String login(String username) throws Exception {
        ensureUser(username);
        HttpResult login = post("/auth/login",
                json.writeValueAsString(Map.of("username", username, "password", PASS)), Map.of());
        assertEquals(200, login.body().path("code").asInt(), login.body().toString());
        return login.body().path("data").path("token").asText();
    }

    private String loginDemo() throws Exception {
        HttpResult login = post("/auth/login",
                "{\"username\":\"device-demo\",\"password\":\"test-device-pass\"}", Map.of());
        assertEquals(200, login.body().path("code").asInt(), login.body().toString());
        return login.body().path("data").path("token").asText();
    }

    private void ensureUser(String username) throws Exception {
        String phone = CHILD.equals(username) ? "13800001001" : "13800001002";
        HttpResult registered = post("/auth/register", json.writeValueAsString(Map.of(
                "username", username,
                "password", PASS,
                "nickname", username,
                "phone", phone,
                "email", username + "@example.com")), Map.of());
        int code = registered.body().path("code").asInt();
        if (code == 200) {
            return;
        }
        assertTrue(registered.body().path("message").asText().contains("已存在"), registered.body().toString());
    }

    private String ownerOfSession(String sessionId) {
        return jdbc.sql("""
                SELECT u.username FROM practice_session s
                JOIN sys_user u ON u.id = s.user_id
                WHERE s.id = :id
                """).param("id", Long.parseLong(sessionId)).query(String.class).single();
    }

    private String ownerOfEvent(String sessionKey) {
        return jdbc.sql("""
                SELECT u.username FROM practice_event e
                JOIN sys_user u ON u.id = e.user_id
                WHERE e.session_key = :key
                ORDER BY e.id DESC
                LIMIT 1
                """).param("key", sessionKey).query(String.class).single();
    }

    private void clean() {
        for (String deviceId : List.of(DEVICE, OTHER_DEVICE, UNBOUND)) {
            jdbc.sql("DELETE FROM device_binding WHERE device_id = :id").param("id", deviceId).update();
        }
        for (String username : List.of(CHILD, OTHER)) {
            clearUser(username, true);
        }
        clearUser("device-demo", false);
    }

    private void clearUser(String username, boolean dropBinding) {
        Long userId = jdbc.sql("SELECT id FROM sys_user WHERE username = :username")
                .param("username", username).query(Long.class).optional().orElse(null);
        if (userId == null) {
            return;
        }
        jdbc.sql("""
                DELETE p FROM grading_photo p
                INNER JOIN grading_sheet s ON s.id = p.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("""
                DELETE w FROM grading_word w
                INNER JOIN grading_sheet s ON s.id = w.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM grading_sheet WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM lesson_task WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_event WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("""
                DELETE i FROM practice_item i
                INNER JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId AND source_session_id IS NOT NULL")
                .param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId").param("userId", userId).update();
        if (dropBinding) {
            jdbc.sql("DELETE FROM device_binding WHERE user_id = :userId").param("userId", userId).update();
        }
    }

    /** 按会话号精确比对。整段 JSON 里含有 "code":200，会话号一旦是 20、200 就会被子串误判。 */
    private static boolean listsSession(JsonNode body, String sessionId) {
        JsonNode rows = body.path("data");
        if (!rows.isArray()) {
            return false;
        }
        for (JsonNode row : rows) {
            if (sessionId.equals(row.path("sessionId").asText())) {
                return true;
            }
        }
        return false;
    }

    private static JsonNode find(JsonNode rows, String spelling) {
        for (JsonNode row : rows) {
            if (spelling.equals(row.path("spelling").asText())) {
                return row;
            }
        }
        throw new AssertionError("没有找到 " + spelling);
    }

    private Map<String, String> auth(String jwt) {
        return Map.of("Authorization", "Bearer " + jwt);
    }

    private HttpResult post(String path, String body, Map<String, String> headers) throws Exception {
        return send("POST", path, body, headers);
    }

    private HttpResult put(String path, String body, Map<String, String> headers) throws Exception {
        return send("PUT", path, body, headers);
    }

    private HttpResult delete(String path, Map<String, String> headers) throws Exception {
        return send("DELETE", path, null, headers);
    }

    private HttpResult get(String path, Map<String, String> headers) throws Exception {
        return send("GET", path, null, headers);
    }

    private HttpResult send(String method, String path, String body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        switch (method) {
            case "POST" -> builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
            case "PUT" -> builder.PUT(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
            case "DELETE" -> builder.DELETE();
            default -> builder.GET();
        }
        headers.forEach(builder::header);
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new HttpResult(response.statusCode(), json.readTree(response.body()));
    }

    private record HttpResult(int status, JsonNode body) {
    }
}
