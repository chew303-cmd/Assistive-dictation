package com.assistive.backend.practice;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorModelAnalysisTest {
    @Test
    void missingFileIsAnEmptyState() {
        Map<String, Object> view = new ErrorModelAnalysis().readFile(Path.of("no-such-error-cause-model.json"));
        assertEquals(false, view.get("available"));
        assertEquals(0, view.get("sampleCount"));
        assertEquals(List.of(), view.get("shap"));
        assertTrue(String.valueOf(view.get("disclaimer")).contains("不存在"));
    }

    @Test
    void committedResultNamesItsSourceAndDoesNotClaimTheGrantTarget() {
        Map<String, Object> view = new ErrorModelAnalysis().load();
        assertEquals(true, view.get("available"));
        assertTrue(((Number) view.get("sampleCount")).intValue() > 0);
        String source = String.valueOf(view.get("dataSource"));
        assertTrue(source.equals("synthetic") || source.equals("real"), source);
        String disclaimer = String.valueOf(view.get("disclaimer"));
        assertTrue(disclaimer.contains("规则"));
        assertTrue(disclaimer.contains("不参与听写判分"));
        assertFalse(disclaimer.contains("达标"));
        if ("synthetic".equals(source)) {
            assertTrue(String.valueOf(view.get("dataSourceLabel")).contains("模拟"));
            assertTrue(disclaimer.contains("模拟"));
        }
        List<?> shap = assertInstanceOf(List.class, view.get("shap"));
        assertFalse(shap.isEmpty());
        Map<?, ?> first = assertInstanceOf(Map.class, shap.get(0));
        assertFalse(String.valueOf(first.get("label")).isBlank());
        assertTrue(((Number) first.get("meanAbsShap")).doubleValue() >= 0);
        assertInstanceOf(Map.class, view.get("metrics"));
    }
}
