package com.assistive.backend.practice;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 读取离线训练写好的错因分析结果。不判分，也不改规则诊断。
 * 没有结果文件时返回空状态，页面据此显示说明。
 */
@Component
public class ErrorModelAnalysis {
    private final JsonMapper json = JsonMapper.builder().build();

    public Map<String, Object> load() {
        String override = System.getenv("ASSISTIVE_ANALYSIS_FILE");
        if (override != null && !override.isBlank()) {
            return readFile(Path.of(override.strip()));
        }
        for (Path candidate : List.of(
                Path.of("analysis", "error-cause-model.json"),
                Path.of("..", "analysis", "error-cause-model.json"))) {
            if (Files.isRegularFile(candidate)) {
                return readFile(candidate);
            }
        }
        return empty("还没有训练结果。在仓库根目录运行 python analysis/train_error_cause.py，然后刷新本页。");
    }

    Map<String, Object> readFile(Path path) {
        if (!Files.isRegularFile(path)) {
            return empty("还没有训练结果。分析结果文件不存在：" + path.getFileName());
        }
        try {
            JsonNode node = json.readTree(Files.readString(path));
            if (!usable(node)) {
                return empty("分析结果文件不完整，请重新运行 python analysis/train_error_cause.py。");
            }
            return toMap(node);
        } catch (IOException | RuntimeException ex) {
            return empty("分析结果文件无法读取，请重新运行 python analysis/train_error_cause.py。");
        }
    }

    private Map<String, Object> toMap(JsonNode node) {
        @SuppressWarnings("unchecked")
        Map<String, Object> mapped = json.convertValue(node, LinkedHashMap.class);
        return mapped;
    }

    private static boolean usable(JsonNode node) {
        if (node == null || !node.isObject() || !node.path("available").asBoolean(false)) {
            return false;
        }
        if (node.path("sampleCount").asInt(0) <= 0) {
            return false;
        }
        JsonNode shap = node.get("shap");
        if (shap == null || !shap.isArray() || shap.isEmpty()) {
            return false;
        }
        return !node.path("disclaimer").asText("").isBlank();
    }

    private static Map<String, Object> empty(String disclaimer) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("available", false);
        body.put("dataSource", null);
        body.put("dataSourceLabel", null);
        body.put("sampleCount", 0);
        body.put("realSampleCount", 0);
        body.put("realDataSufficient", false);
        body.put("minRealSamples", 60);
        body.put("minPerClass", 12);
        body.put("trainCount", null);
        body.put("testCount", null);
        body.put("trainedAt", null);
        body.put("model", null);
        body.put("explainer", null);
        body.put("labelSource", "规则诊断给出的错因（只用答错记录）");
        body.put("disclaimer", disclaimer);
        body.put("note", null);
        body.put("classes", List.of());
        body.put("knowledge", List.of());
        body.put("metrics", null);
        body.put("shap", List.of());
        return body;
    }
}
