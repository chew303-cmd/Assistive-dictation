package com.assistive.backend.practice;

import java.util.ArrayList;
import java.util.List;

/**
 * 对照标准答案给识别出的写法打分。模型只负责看见图上写了什么。
 */
public final class HandwritingScore {
    private HandwritingScore() {
    }

    public record Mark(boolean correct, String detail) {
    }

    public static Mark compare(String expected, String recognized) {
        String exp = tidy(expected);
        String got = tidy(recognized);
        if (exp.isEmpty()) {
            return new Mark(false, "这题没有标准答案");
        }
        if (got.isEmpty()) {
            return new Mark(false, "图上没有认出这一词");
        }
        if (hasHan(exp)) {
            return compareHan(exp, got);
        }
        return compareLetters(exp, got);
    }

    public static double score(int correct, int total) {
        if (total <= 0) {
            return 0;
        }
        return Math.round(1000.0 * correct / total) / 10.0;
    }

    public static String comment(int correct, int total) {
        if (total <= 0) {
            return "这一课没有词语。";
        }
        if (correct == total) {
            return "全部写对了，写得很认真。";
        }
        if (correct == 0) {
            return "这页还没对上，可以再看一遍词语，重新写。";
        }
        return "写对了 " + correct + " 个，还有 " + (total - correct) + " 个要再练一练。";
    }

    private static Mark compareHan(String expected, String recognized) {
        if (expected.equals(recognized)) {
            return new Mark(true, "");
        }
        List<String> notes = new ArrayList<>();
        int length = Math.max(expected.length(), recognized.length());
        for (int i = 0; i < length; i++) {
            String exp = i < expected.length() ? expected.substring(i, i + 1) : "";
            String got = i < recognized.length() ? recognized.substring(i, i + 1) : "";
            if (exp.equals(got)) {
                continue;
            }
            int place = i + 1;
            if (exp.isEmpty()) {
                notes.add("多写了「" + got + "」");
            } else if (got.isEmpty()) {
                notes.add("第" + place + "个字漏了，应是「" + exp + "」");
            } else {
                notes.add("第" + place + "个字写成「" + got + "」，应是「" + exp + "」");
            }
        }
        return new Mark(false, String.join("；", notes));
    }

    private static Mark compareLetters(String expected, String recognized) {
        String exp = letters(expected);
        String got = letters(recognized);
        if (!exp.isEmpty() && exp.equals(got)) {
            return new Mark(true, "");
        }
        List<String> notes = new ArrayList<>();
        int length = Math.max(exp.length(), got.length());
        for (int i = 0; i < length; i++) {
            char expChar = i < exp.length() ? exp.charAt(i) : 0;
            char gotChar = i < got.length() ? got.charAt(i) : 0;
            if (expChar == gotChar) {
                continue;
            }
            int place = i + 1;
            if (expChar == 0) {
                notes.add("多写了字母 " + gotChar);
            } else if (gotChar == 0) {
                notes.add("第" + place + "个字母漏了，应是 " + expChar);
            } else {
                notes.add("第" + place + "个字母写成 " + gotChar + "，应是 " + expChar);
            }
        }
        if (notes.isEmpty()) {
            notes.add("和标准答案不一样");
        }
        return new Mark(false, String.join("；", notes));
    }

    private static boolean hasHan(String text) {
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    private static String letters(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toLowerCase(text.charAt(i));
            if (c >= 'a' && c <= 'z') {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String tidy(String value) {
        return value == null ? "" : value.strip().replace(" ", "");
    }
}
