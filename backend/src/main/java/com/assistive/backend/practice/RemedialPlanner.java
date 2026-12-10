package com.assistive.backend.practice;

import java.util.List;
import java.util.Map;

/**
 * 一轮里的错因怎么补练。只看已经判定好的错因，不再重新诊断。
 * 不会读：慢速、分音节后重听原词。
 * 掌握不扎实：换同知识点的另一个词；词表里没有就再听原词。
 * 知识点混淆：用错因提示区分，再练规则对上的对比词；没有对比词就带着提示重听原词。
 */
public final class RemedialPlanner {
    public static final String SLOW_REPLAY = "slow_replay";
    public static final String SAME_RULE = "same_rule";
    public static final String REPLAY = "replay";
    public static final String CONTRAST = "contrast";

    private static final Map<String, String> SYLLABLE = Map.of(
            "silent_e", "先读前面的音，最后有一个不发音的 e",
            "sh", "这个音是 s、h，两个字母",
            "ch", "这个音是 c、h，两个字母",
            "double_consonant", "这里有两个一样的辅音连在一起",
            "ee", "中间是两个 e",
            "oa", "中间是 o、a");
    private static final Map<String, String> CONTRAST_CODE = Map.ofEntries(
            Map.entry("sh_as_ch", "ch"),
            Map.entry("ch_as_sh", "sh"),
            Map.entry("silent_e_as_ee", "ee"),
            Map.entry("ee_as_silent_e", "silent_e"),
            Map.entry("silent_e_as_oa", "oa"),
            Map.entry("oa_as_silent_e", "silent_e"),
            Map.entry("silent_e_as_double", "double_consonant"),
            Map.entry("double_as_silent_e", "silent_e"),
            Map.entry("ee_as_oa", "oa"),
            Map.entry("oa_as_ee", "ee"),
            Map.entry("double_as_ee", "ee"),
            Map.entry("double_as_oa", "oa"),
            Map.entry("oa_as_ow", "oa"));

    private RemedialPlanner() {
    }

    public static String strategyLabel(String strategy) {
        return switch (strategy == null ? "" : strategy) {
            case SLOW_REPLAY -> "不会读：先慢速、分音节，再重听原词";
            case SAME_RULE -> "掌握不扎实：再练同知识点的另一个词";
            case REPLAY -> "掌握不扎实：再听原词";
            case CONTRAST -> "知识点混淆：先听区分，再练对比词";
            default -> strategy;
        };
    }

    public static Plan plan(String cause, String rule, String knowledge, String word, String zh, String hint,
                            List<Word> catalog) {
        if (!ErrorDiagnosis.CANNOT_READ.equals(cause) && !ErrorDiagnosis.UNSTABLE.equals(cause)
                && !ErrorDiagnosis.CONFUSED.equals(cause)) {
            return null;
        }
        String spelling = word == null ? "" : word.strip().toLowerCase();
        String spoken = zh == null || zh.isBlank() ? spelling : zh.strip();
        String code = knowledge == null ? "" : knowledge.strip();
        if (ErrorDiagnosis.CANNOT_READ.equals(cause)) {
            return build(SLOW_REPLAY, cause, spelling, spoken, code, true, hint, syllable(code));
        }
        if (ErrorDiagnosis.UNSTABLE.equals(cause)) {
            Word other = other(catalog, code, spelling);
            if (other != null) {
                return build(SAME_RULE, cause, other.spelling(), other.meaning(), other.knowledgeCode(), false, hint, "");
            }
            return build(REPLAY, cause, spelling, spoken, code, true, hint, "");
        }
        String contrastCode = CONTRAST_CODE.getOrDefault(rule == null ? "" : rule, code);
        Word other = other(catalog, contrastCode, spelling);
        if (other != null) {
            return build(CONTRAST, cause, other.spelling(), other.meaning(), other.knowledgeCode(), false, hint, "");
        }
        return build(CONTRAST, cause, spelling, spoken, code, true, hint, "");
    }

    private static Plan build(String strategy, String cause, String word, String zh, String knowledge,
                              boolean replayOriginal, String hint, String syllable) {
        return new Plan(strategy, strategyLabel(strategy), cause, word, zh, knowledge, replayOriginal,
                prompt(strategy, hint, syllable, zh, replayOriginal));
    }

    static String prompt(String strategy, String hint, String syllable, String zh, boolean replayOriginal) {
        return switch (strategy) {
            case SLOW_REPLAY -> "这个词慢一点。" + syllable + "。再听一遍：" + zh;
            case SAME_RULE -> "同一个规则，再听一个：" + zh;
            case REPLAY -> "这个词再听一遍：" + zh;
            case CONTRAST -> sentence(hint) + (replayOriginal ? "再听一遍：" : "对比一下，听：") + zh;
            default -> "再听一遍：" + zh;
        };
    }

    private static String syllable(String knowledge) {
        return SYLLABLE.getOrDefault(knowledge, "一个字母一个字母听");
    }

    private static String sentence(String hint) {
        String text = hint == null ? "" : hint.strip();
        if (text.isEmpty()) {
            return "注意这两个规则不一样。";
        }
        if (!text.endsWith("。") && !text.endsWith("！")) {
            text = text + "。";
        }
        return text;
    }

    private static Word other(List<Word> catalog, String knowledge, String avoid) {
        if (catalog == null || knowledge == null || knowledge.isBlank() || "unclassified".equals(knowledge)) {
            return null;
        }
        for (Word word : catalog) {
            if (word == null || word.spelling() == null || word.knowledgeCode() == null) {
                continue;
            }
            if (knowledge.equals(word.knowledgeCode()) && !word.spelling().equalsIgnoreCase(avoid)) {
                return word;
            }
        }
        return null;
    }

    public record Word(String spelling, String meaning, String knowledgeCode) {
    }

    public record Plan(String strategy, String strategyLabel, String cause, String word, String zh,
                       String knowledgeCode, boolean replayOriginal, String prompt) {
    }
}
