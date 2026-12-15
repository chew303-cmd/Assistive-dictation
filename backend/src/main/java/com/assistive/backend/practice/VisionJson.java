package com.assistive.backend.practice;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从模型回复里取出 writings 数组。对错不在这里判断。
 * thinking 模型会把 JSON 包在思考段、代码围栏或盒子标记里，英语回复有时用单引号。
 */
public final class VisionJson {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern THINK = Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern SINGLE_QUOTED = Pattern.compile("'([^'\\\\]*)'");

    private VisionJson() {
    }

    public static List<String> writings(String content, int expectedCount) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("识别没有返回文字");
        }
        String object = extractObject(stripWrappers(content));
        JsonNode root = read(object);
        JsonNode array = root.get("writings");
        if (array == null || !array.isArray()) {
            throw new IllegalArgumentException("识别结果里没有 writings");
        }
        List<String> found = new ArrayList<>();
        for (JsonNode item : array) {
            found.add(item == null || item.isNull() ? "" : item.asString("").strip());
        }
        while (found.size() < expectedCount) {
            found.add("");
        }
        if (found.size() > expectedCount) {
            return List.copyOf(found.subList(0, expectedCount));
        }
        return List.copyOf(found);
    }

    static String stripWrappers(String content) {
        String text = THINK.matcher(content).replaceAll("");
        text = text.replace("<|begin_of_box|>", "").replace("<|end_of_box|>", "");
        text = text.replace("```json", "").replace("```JSON", "").replace("```", "");
        return text;
    }

    static String extractObject(String content) {
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("识别结果不是规定的 JSON");
        }
        return content.substring(start, end + 1);
    }

    private static JsonNode read(String object) {
        try {
            return JSON.readTree(object);
        } catch (Exception ignored) {
            try {
                return JSON.readTree(loosenQuotes(object));
            } catch (Exception ex) {
                throw new IllegalArgumentException("识别结果不是规定的 JSON");
            }
        }
    }

    static String loosenQuotes(String object) {
        Matcher matcher = SINGLE_QUOTED.matcher(object);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(out, Matcher.quoteReplacement("\"" + matcher.group(1) + "\""));
        }
        matcher.appendTail(out);
        return out.toString();
    }
}
