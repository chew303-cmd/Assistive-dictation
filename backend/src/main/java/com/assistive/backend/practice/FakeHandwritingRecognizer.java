package com.assistive.backend.practice;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 测试用。不看图片，按词表给出稳定的对错，方便不配密钥也能走通上传和改判。
 */
@Component
public class FakeHandwritingRecognizer implements HandwritingRecognizer {
    @Override
    public List<String> recognize(List<ImageBytes> images, List<String> words) {
        List<String> writings = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i) == null ? "" : words.get(i);
            writings.add(i % 2 == 1 ? miss(word) : word);
        }
        return writings;
    }

    static String miss(String word) {
        if (word.isBlank()) {
            return "";
        }
        if (word.length() == 1) {
            return word + "一";
        }
        return word.substring(0, word.length() - 1);
    }
}
