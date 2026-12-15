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
        String model = vision.getModel() == null ? "" : vision.getModel().strip();
        boolean oneImage = "glm-4v-flash".equalsIgnoreCase(model);
        try {
            if (oneImage && images.size() > 1) {
                return merge(images, words, key);
            }
            return VisionJson.writings(call(images, words, key), words.size());
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            String message = ex.getMessage() == null ? "识别失败" : ex.getMessage();
            if (oneImage) {
                message = message + "。glm-4v-flash 一次只收一张图，也不接受本地图片的 base64。"
                        + "要直接传照片，把 ASSISTIVE_VISION_MODEL 换成支持 data URL 的视觉模型。也可以手动批改。";
            }
            throw new IllegalStateException(message);
        }
    }

    private List<String> merge(List<ImageBytes> images, List<String> words, String key) throws Exception {
        List<String> merged = new java.util.ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            merged.add("");
        }
        for (ImageBytes image : images) {
            List<String> part = VisionJson.writings(call(List.of(image), words, key), words.size());
            for (int i = 0; i < part.size(); i++) {
                if (merged.get(i).isBlank() && !part.get(i).isBlank()) {
                    merged.set(i, part.get(i));
                }
            }
        }
        return merged;
    }

    private String call(List<ImageBytes> images, List<String> words, String key) throws Exception {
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
        content.addObject().put("type", "text").put("text", prompt(words));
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

    static String prompt(List<String> words) {
        StringBuilder text = new StringBuilder();
        text.append("这些照片是同一次听写作业。请只报告你在图上看到的孩子原样写法，不要替孩子改正。\n");
        text.append("词语按下面的顺序，看不清或没写的用空字符串。只输出 JSON，不要其他文字。\n");
        text.append("格式：{\"writings\":[\"写法1\",\"写法2\"]}\n词语：\n");
        for (int i = 0; i < words.size(); i++) {
            text.append(i + 1).append(". ").append(words.get(i)).append('\n');
        }
        return text.toString();
    }
}
