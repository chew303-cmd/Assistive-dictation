package com.assistive.backend.practice;

import com.assistive.backend.config.VisionProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

/**
 * OpenAI 兼容的 chat/completions 图片输入。地址、模型和密钥都来自配置。
 */
@Component
public class OpenAiVisionRecognizer implements HandwritingRecognizer {
    private final VisionProperties vision;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().build();

    public OpenAiVisionRecognizer(VisionProperties vision) {
        this.vision = vision;
    }

    @Override
    public List<String> recognize(List<ImageBytes> images, List<String> words) {
        String key = vision.getApiKey() == null ? "" : vision.getApiKey().strip();
        if (key.isEmpty() || key.startsWith("<")) {
            throw new IllegalStateException("还没有配置识别接口。请设置 ASSISTIVE_VISION_API_KEY，或在结果页手动批改。");
        }
        if (images == null || images.isEmpty()) {
            throw new IllegalArgumentException("请先选择照片");
        }
        try {
            return VisionJson.writings(call(images, words.size(), key), words.size());
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            String message = ex.getMessage() == null ? "识别失败" : ex.getMessage();
            throw new IllegalStateException(message);
        }
    }

    private String call(List<ImageBytes> images, int wordCount, String key) throws Exception {
        ObjectNode body = json.createObjectNode();
        body.put("model", vision.getModel());
        body.put("temperature", 0);
        ArrayNode messages = body.putArray("messages");
        ObjectNode user = messages.addObject();
        user.put("role", "user");
        ArrayNode content = user.putArray("content");
        for (ImageBytes image : images) {
            ObjectNode part = content.addObject();
            part.put("type", "image_url");
            String type = image.contentType() == null || image.contentType().isBlank() ? "image/jpeg" : image.contentType();
            part.putObject("image_url").put("url", "data:" + type + ";base64," + Base64.getEncoder().encodeToString(image.bytes()));
        }
        content.addObject().put("type", "text").put("text", prompt(wordCount));
        int timeout = Math.max(5, vision.getTimeoutSeconds());
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint()))
                .timeout(Duration.ofSeconds(timeout))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (java.net.http.HttpTimeoutException ex) {
            throw new IllegalStateException("识别超时，请重试或手动批改");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("识别接口返回 " + response.statusCode());
        }
        JsonNode root = json.readTree(response.body());
        // 只读 content。thinking 模型的 reasoning 里常有它自己的纠正，不能拿来批改。
        JsonNode message = root.path("choices").path(0).path("message").path("content");
        if (message.isMissingNode() || message.isNull()) {
            throw new IllegalStateException("识别接口没有返回内容");
        }
        return message.isTextual() ? message.asString() : message.toString();
    }

    private String endpoint() {
        String base = vision.getBaseUrl() == null ? "" : vision.getBaseUrl().strip();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith("/chat/completions")) {
            return base;
        }
        return base + "/chat/completions";
    }

    static String prompt(int wordCount) {
        return """
                这些照片是同一份听写作业。请逐字照抄孩子写在纸上的内容，错字和拼错的字母也要原样留下，不要纠正，不要换成你觉得对的词。
                按纸上从上到下、从左到右的顺序列出，不要按任何词表重排。
                一共 %d 处。看不清或空着的地方用空字符串。
                只输出 JSON，不要其他文字：
                {"writings":["第1处","第2处"]}
                """.formatted(wordCount);
    }
}
