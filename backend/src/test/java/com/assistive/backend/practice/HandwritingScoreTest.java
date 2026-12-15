package com.assistive.backend.practice;

import com.assistive.backend.config.VisionProperties;
import com.assistive.backend.practice.HandwritingRecognizer.ImageBytes;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HandwritingScoreTest {
    @Test
    void chineseMarksTheWrongCharacter() {
        HandwritingScore.Mark mark = HandwritingScore.compare("线条", "线糸");
        assertFalse(mark.correct());
        assertTrue(mark.detail().contains("糸"));
        assertTrue(mark.detail().contains("条"));
        assertTrue(HandwritingScore.compare("绿毯", "绿毯").correct());
    }

    @Test
    void englishMarksTheWrongLetter() {
        HandwritingScore.Mark mark = HandwritingScore.compare("museum", "musem");
        assertFalse(mark.correct());
        assertTrue(mark.detail().contains("字母"));
        assertTrue(HandwritingScore.compare("post office", "PostOffice").correct());
        assertEquals(50.0, HandwritingScore.score(1, 2));
    }

    @Test
    void illegalVisionJsonIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> VisionJson.writings("我看不清", 2));
        assertEquals(List.of("绿毯", "线"), VisionJson.writings("结果：{\"writings\":[\"绿毯\",\"线\"]}。", 2));
    }

    @Test
    void visionJsonAcceptsThinkingWrappersAndSingleQuotes() {
        assertEquals(List.of("线糸", "柔美"), VisionJson.writings(
                "<|begin_of_box|>{\"writings\":[\"线糸\",\"柔美\"]}<|end_of_box|>", 2));
        assertEquals(List.of("science"), VisionJson.writings(
                "```json\n{\"writings\":[\"science\"]}\n```", 1));
        assertEquals(List.of("science", "musem", "hospital"), VisionJson.writings(
                "{\"writings\": ['science', 'musem', 'hospital']}", 3));
        assertEquals(List.of("线糸"), VisionJson.writings(
                "<think>词表上是线条，我先对齐 {\"writings\":[\"线条\"]}</think>\n{\"writings\":[\"线糸\"]}", 1));
        String prompt = OpenAiVisionRecognizer.prompt(3);
        assertTrue(prompt.contains("不要纠正"));
        assertTrue(prompt.contains("从上到下"));
        assertTrue(prompt.contains("3"));
        assertFalse(prompt.contains("绿毯"));
        assertFalse(prompt.contains("线条"));
    }

    @Test
    void missingKeyTellsTheUserWhatToSet() {
        VisionProperties properties = new VisionProperties();
        properties.setApiKey("");
        IllegalStateException error = assertThrows(IllegalStateException.class, () ->
                new OpenAiVisionRecognizer(properties).recognize(
                        List.of(new ImageBytes(new byte[]{1}, "image/png")), List.of("猫")));
        assertTrue(error.getMessage().contains("ASSISTIVE_VISION_API_KEY"));
    }
}
