package com.assistive.backend.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ErrorModelEndpointTests {
    @LocalServerPort
    int port;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private String jwt;

    @BeforeEach
    void login() throws Exception {
        HttpResult result = post("/auth/login",
                "{\"username\":\"device-demo\",\"password\":\"test-device-pass\"}");
        assertEquals(200, result.status(), result.body().toString());
        jwt = result.body().path("data").path("token").asText();
    }

    @Test
    void errorModelRequiresLoginAndReturnsTheOfflineAnalysis() throws Exception {
        HttpResult denied = get("/api/practice/error-model", Map.of());
        assertEquals(401, denied.status());

        HttpResult ok = get("/api/practice/error-model", Map.of("Authorization", "Bearer " + jwt));
        assertEquals(200, ok.status(), ok.body().toString());
        JsonNode data = ok.body().path("data");
        assertTrue(data.path("available").asBoolean());
        assertTrue(data.path("sampleCount").asInt() > 0);
        assertTrue(data.path("shap").isArray());
        assertFalse(data.path("shap").isEmpty());
        assertEquals("LightGBM", data.path("model").asText());
        assertTrue(data.path("explainer").asText().contains("SHAP"));
        String disclaimer = data.path("disclaimer").asText();
        assertTrue(disclaimer.contains("不参与听写判分"));
        assertFalse(disclaimer.contains("达标"));
        assertTrue(data.path("metrics").path("accuracy").isNumber());
        assertTrue(data.path("metrics").path("macroF1").isNumber());
    }

    private HttpResult post(String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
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
