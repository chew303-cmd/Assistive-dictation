package com.assistive.backend.practice;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * 从模型回复里取出 writings 数组。对错不在这里判断。
 */
public final class VisionJson {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private VisionJson() {
    }

    public static List<String> writings(String content, int expectedCount) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("识别没有返回文字");
        }
        String object = extractObject(content);
        JsonNode root;
        try {
            root = JSON.readTree(object);
        } catch (Exception ex) {
            throw new IllegalArgumentException("识别结果不是规定的 JSON");
        }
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

    static String extractObject(String content) {
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("识别结果不是规定的 JSON");
        }
        return content.substring(start, end + 1);
    }
}
