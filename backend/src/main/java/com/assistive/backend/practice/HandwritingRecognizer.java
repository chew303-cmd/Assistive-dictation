package com.assistive.backend.practice;

import java.util.List;

/**
 * 只返回图上看到的写法，顺序和词表一致。不判断对错。
 */
public interface HandwritingRecognizer {
    List<String> recognize(List<ImageBytes> images, List<String> words);

    record ImageBytes(byte[] bytes, String contentType) {
    }
}
