package com.assistive.backend.practice;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 错因只由这里的规则决定，不调用模型。
 * 顺序：答对 → 知识点混淆 → 没写出字母 → 该知识点的典型近失或相邻对调 → 差一个字母 →
 * 其余接近的答案再看重听、停顿和用时 → 差得远。
 * 重听、停顿、用时缺失时按「没有这项信号」处理，仍然会给出错因。
 */
public final class ErrorDiagnosis {
    public static final String CANNOT_READ = "CANNOT_READ";
    public static final String UNSTABLE = "UNSTABLE";
    public static final String CONFUSED = "CONFUSED";

    private static final Pattern SILENT_E = Pattern.compile("^([^aeiou]*)([aeiou])([^aeiou])e$");
    private static final Pattern EE_THEN_CONSONANT = Pattern.compile("ee([^aeiou])");
    private static final Pattern DOUBLED = Pattern.compile("([^aeiou])\\1");

    private static final String HINT_SILENT_E_MISSING = "检查词尾是否漏写 e。词尾的 e 通常不发音，但仍要写出来。";
    private static final String HINT_SILENT_E_EXTRA = "词尾只需要一个不发音的 e，不要多写。";
    private static final String HINT_SILENT_E_AS_EE = "这个词靠词尾不发音的 e，不是两个 e。";
    private static final String HINT_SILENT_E_AS_OA = "这个词靠词尾不发音的 e，不是 oa。";
    private static final String HINT_SILENT_E_AS_DOUBLE = "这个词靠词尾不发音的 e，不是把辅音写两遍。";
    private static final String HINT_SH_AS_CH = "这个词里是 sh，不是 ch。两个读音很近，写的时候要分开。";
    private static final String HINT_SH_MISSING_H = "sh 要两个字母一起写，这里漏掉了 h。";
    private static final String HINT_CH_AS_SH = "这个词里是 ch，不是 sh。两个读音很近，写的时候要分开。";
    private static final String HINT_CH_MISSING_H = "ch 要两个字母一起写，这里漏掉了 h。";
    private static final String HINT_DOUBLE_MISSING = "这个词有两个相同的辅音连在一起，少写了一个。";
    private static final String HINT_DOUBLE_EXTRA = "双写是两个相同的辅音，不要写成三个。";
    private static final String HINT_DOUBLE_AS_SILENT_E = "这个词是双写辅音，不是在词尾加 e。";
    private static final String HINT_DOUBLE_AS_EE = "这个词是双写辅音，不是 ee。";
    private static final String HINT_DOUBLE_AS_OA = "这个词是双写辅音，不是 oa。";
    private static final String HINT_EE_AS_OA = "这个词的元音是 ee，不是 oa。";
    private static final String HINT_EE_AS_SILENT_E = "这个词是两个 e，不是词尾加一个不发音的 e。";
    private static final String HINT_EE_MISSING = "ee 要写两个 e，这里只写了一个。";
    private static final String HINT_EE_EXTRA = "ee 是两个 e，不要多写。";
    private static final String HINT_OA_AS_EE = "这个词的元音是 oa，不是 ee。";
    private static final String HINT_OA_AS_SILENT_E = "这个词是 oa，不是词尾加一个不发音的 e。";
    private static final String HINT_OA_MISSING = "oa 要 o 和 a 都写上，这里漏了一个。";
    private static final String HINT_OA_AS_OW = "这个词是 oa，不是 ow。";
    private static final String HINT_BLANK = "这次没有写出字母。可以再听一遍，然后按听到的音一个字母一个字母写。";
    private static final String HINT_NOT_LETTERS = "这次没有说出完整的英文字母。可以再听一遍，然后一个字母一个字母说。";
    private static final String HINT_UNRELATED = "写出的词和目标差得比较远。先确认读音，再整词重写。";
    private static final String HINT_REPEATED = "重听了好几次，写出的词仍然和目标差得比较远，更像是还不会读。";
    private static final String HINT_RUSHED = "几乎没停顿就写出了不太像的词，更像是还不会读。";
    private static final String HINT_SLOW = "想了很久，写出的词仍然和目标差得比较远，更像是还不会读。";
    private static final String HINT_HESITANT = "停顿比较久，拼写接近但不对，属于掌握还不扎实。";

    private ErrorDiagnosis() {
    }

    public static String label(String cause) {
        if (cause == null) {
            return null;
        }
        return switch (cause) {
            case CANNOT_READ -> "不会读";
            case UNSTABLE -> "掌握不扎实";
            case CONFUSED -> "知识点混淆";
            default -> cause;
        };
    }

    public static Result diagnose(String knowledge, String expectedRaw, String answerRaw,
                                  Integer repeatCount, Long pauseMs, Long responseMs) {
        String expected = letters(expectedRaw);
        String answer = letters(answerRaw);
        String raw = answerRaw == null ? "" : answerRaw.strip().toLowerCase(Locale.ROOT);
        boolean spellable = raw.matches("[a-z]{1,64}");
        if (!expected.isEmpty() && expected.equals(answer) && spellable) {
            return new Result(null, null, null, null, 1);
        }
        double near = nearMiss(expected, answer);
        String code = knowledge == null ? "" : knowledge.strip().toLowerCase(Locale.ROOT);
        int repeats = repeatCount == null ? 0 : Math.max(0, repeatCount);
        Long pause = pauseMs == null || pauseMs < 0 ? null : pauseMs;
        Long response = responseMs == null || responseMs < 0 ? null : responseMs;

        Hit confused = confusion(code, expected, answer);
        if (confused != null) {
            return finish(CONFUSED, confused, near);
        }
        if (!spellable && !answer.isEmpty() && answer.equals(expected)) {
            return finish(CANNOT_READ, new Hit("not_a_word", HINT_NOT_LETTERS), near);
        }
        if (answer.isEmpty()) {
            boolean digits = raw.chars().anyMatch(ch -> ch >= '0' && ch <= '9');
            if (digits) {
                return finish(CANNOT_READ, new Hit("not_a_word", HINT_NOT_LETTERS), 0);
            }
            return finish(CANNOT_READ, new Hit("blank", HINT_BLANK), 0);
        }
        Hit slip = slip(code, expected, answer);
        if (slip != null) {
            return finish(UNSTABLE, slip, near);
        }
        if (adjacentSwap(expected, answer)) {
            return finish(UNSTABLE, new Hit("transposed", hintNear(code)), near);
        }
        int distance = levenshtein(expected, answer);
        if (distance <= 1) {
            return finish(UNSTABLE, new Hit("near_miss", hintNear(code)), near);
        }
        boolean middle = distance == 2 || (near >= 0.5 && distance <= 3);
        if (middle) {
            if (repeats >= 2) {
                return finish(CANNOT_READ, new Hit("repeated_still_wrong", HINT_REPEATED), near);
            }
            if (response != null && response < 800 && (pause == null || pause < 6000)) {
                return finish(CANNOT_READ, new Hit("rushed", HINT_RUSHED), near);
            }
            if (pause != null && pause >= 6000) {
                return finish(UNSTABLE, new Hit("hesitant_near", HINT_HESITANT), near);
            }
            return finish(UNSTABLE, new Hit("edit_distance", hintNear(code)), near);
        }
        if (repeats >= 2) {
            return finish(CANNOT_READ, new Hit("repeated_still_wrong", HINT_REPEATED), near);
        }
        if (response != null && response >= 20000) {
            return finish(CANNOT_READ, new Hit("slow_and_far", HINT_SLOW), near);
        }
        return finish(CANNOT_READ, new Hit("unrelated", HINT_UNRELATED), near);
    }

    private static Result finish(String cause, Hit hit, double near) {
        return new Result(cause, label(cause), hit.rule(), hit.hint(), near);
    }

    private static Hit confusion(String code, String expected, String answer) {
        return switch (code) {
            case "silent_e" -> silentEConfusion(expected, answer);
            case "sh" -> replaced(expected, answer, "sh", "ch", "sh_as_ch", HINT_SH_AS_CH);
            case "ch" -> replaced(expected, answer, "ch", "sh", "ch_as_sh", HINT_CH_AS_SH);
            case "double_consonant" -> doubleConfusion(expected, answer);
            case "ee" -> eeConfusion(expected, answer);
            case "oa" -> oaConfusion(expected, answer);
            default -> null;
        };
    }

    private static Hit silentEConfusion(String expected, String answer) {
        Matcher matcher = SILENT_E.matcher(expected);
        if (!matcher.matches()) {
            return null;
        }
        String head = matcher.group(1);
        String vowel = matcher.group(2);
        String consonant = matcher.group(3);
        if ((head + "ee" + consonant).equals(answer)) {
            return new Hit("silent_e_as_ee", HINT_SILENT_E_AS_EE);
        }
        if ((head + "oa" + consonant).equals(answer)) {
            return new Hit("silent_e_as_oa", HINT_SILENT_E_AS_OA);
        }
        if ((head + vowel + consonant + consonant).equals(answer)) {
            return new Hit("silent_e_as_double", HINT_SILENT_E_AS_DOUBLE);
        }
        return null;
    }

    private static Hit eeConfusion(String expected, String answer) {
        Hit asOa = replaced(expected, answer, "ee", "oa", "ee_as_oa", HINT_EE_AS_OA);
        if (asOa != null) {
            return asOa;
        }
        Matcher matcher = EE_THEN_CONSONANT.matcher(expected);
        if (!matcher.find()) {
            return null;
        }
        String silent = expected.substring(0, matcher.start()) + "e" + matcher.group(1) + "e"
                + expected.substring(matcher.end());
        if (!silent.equals(expected) && silent.equals(answer)) {
            return new Hit("ee_as_silent_e", HINT_EE_AS_SILENT_E);
        }
        return null;
    }

    private static Hit oaConfusion(String expected, String answer) {
        Hit asEe = replaced(expected, answer, "oa", "ee", "oa_as_ee", HINT_OA_AS_EE);
        if (asEe != null) {
            return asEe;
        }
        if (!expected.contains("oa")) {
            return null;
        }
        String silent = expected.replace("oa", "o") + "e";
        if (!silent.equals(expected) && silent.equals(answer)) {
            return new Hit("oa_as_silent_e", HINT_OA_AS_SILENT_E);
        }
        return null;
    }

    private static Hit doubleConfusion(String expected, String answer) {
        Matcher matcher = DOUBLED.matcher(expected);
        if (!matcher.find()) {
            return null;
        }
        String prefix = expected.substring(0, matcher.start());
        String letter = matcher.group(1);
        String suffix = expected.substring(matcher.end());
        String reduced = prefix + letter + suffix;
        if (!reduced.endsWith("e") && (reduced + "e").equals(answer)) {
            return new Hit("double_as_silent_e", HINT_DOUBLE_AS_SILENT_E);
        }
        if (prefix.isEmpty() || !isVowel(prefix.charAt(prefix.length() - 1))) {
            return null;
        }
        String stem = prefix.substring(0, prefix.length() - 1);
        if ((stem + "ee" + letter + suffix).equals(answer)) {
            return new Hit("double_as_ee", HINT_DOUBLE_AS_EE);
        }
        if ((stem + "oa" + letter + suffix).equals(answer)) {
            return new Hit("double_as_oa", HINT_DOUBLE_AS_OA);
        }
        return null;
    }

    private static Hit slip(String code, String expected, String answer) {
        return switch (code) {
            case "silent_e" -> silentESlip(expected, answer);
            case "sh" -> replaced(expected, answer, "sh", "s", "sh_missing_h", HINT_SH_MISSING_H);
            case "ch" -> replaced(expected, answer, "ch", "c", "ch_missing_h", HINT_CH_MISSING_H);
            case "double_consonant" -> doubleSlip(expected, answer);
            case "ee" -> eeSlip(expected, answer);
            case "oa" -> oaSlip(expected, answer);
            default -> null;
        };
    }

    private static Hit silentESlip(String expected, String answer) {
        if ((answer + "e").equals(expected)) {
            return new Hit("silent_e_missing_e", HINT_SILENT_E_MISSING);
        }
        if (answer.equals(expected + "e")) {
            return new Hit("silent_e_extra_e", HINT_SILENT_E_EXTRA);
        }
        return null;
    }

    private static Hit doubleSlip(String expected, String answer) {
        Matcher matcher = DOUBLED.matcher(expected);
        if (!matcher.find()) {
            return null;
        }
        String prefix = expected.substring(0, matcher.start());
        String letter = matcher.group(1);
        String suffix = expected.substring(matcher.end());
        if ((prefix + letter + suffix).equals(answer)) {
            return new Hit("double_missing_one", HINT_DOUBLE_MISSING);
        }
        if ((prefix + letter + letter + letter + suffix).equals(answer)) {
            return new Hit("double_extra_one", HINT_DOUBLE_EXTRA);
        }
        return null;
    }

    private static Hit eeSlip(String expected, String answer) {
        int at = expected.indexOf("ee");
        if (at < 0) {
            return null;
        }
        String missing = expected.substring(0, at) + "e" + expected.substring(at + 2);
        if (missing.equals(answer)) {
            return new Hit("ee_missing_one", HINT_EE_MISSING);
        }
        String extra = expected.substring(0, at) + "eee" + expected.substring(at + 2);
        if (extra.equals(answer)) {
            return new Hit("ee_extra_one", HINT_EE_EXTRA);
        }
        return null;
    }

    private static Hit oaSlip(String expected, String answer) {
        int at = expected.indexOf("oa");
        if (at < 0) {
            return null;
        }
        String missingA = expected.substring(0, at) + "o" + expected.substring(at + 2);
        String missingO = expected.substring(0, at) + "a" + expected.substring(at + 2);
        if (missingA.equals(answer) || missingO.equals(answer)) {
            return new Hit("oa_missing_letter", HINT_OA_MISSING);
        }
        String asOw = expected.substring(0, at) + "ow" + expected.substring(at + 2);
        if (asOw.equals(answer)) {
            return new Hit("oa_as_ow", HINT_OA_AS_OW);
        }
        return null;
    }

    private static Hit replaced(String expected, String answer, String from, String to, String rule, String hint) {
        String candidate = expected.replace(from, to);
        if (!candidate.equals(expected) && candidate.equals(answer)) {
            return new Hit(rule, hint);
        }
        return null;
    }

    private static String hintNear(String code) {
        return switch (code) {
            case "silent_e" -> "拼写已经接近，请再检查词尾的 e 和字母顺序。";
            case "sh" -> "拼写已经接近，请再检查 sh 有没有写全。";
            case "ch" -> "拼写已经接近，请再检查 ch 有没有写全。";
            case "double_consonant" -> "拼写已经接近，请再检查有没有少写或多写一个相同的辅音。";
            case "ee" -> "拼写已经接近，请再检查是不是写全了两个 e。";
            case "oa" -> "拼写已经接近，请再检查 oa 有没有写全。";
            default -> "拼写已经接近，漏字母、多字母或顺序有一点错，属于掌握还不扎实。";
        };
    }

    static String letters(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = Character.toLowerCase(value.charAt(i));
            if (c >= 'a' && c <= 'z') {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean isVowel(char c) {
        return c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u';
    }

    private static boolean adjacentSwap(String expected, String answer) {
        if (expected.length() != answer.length() || expected.length() < 2) {
            return false;
        }
        int index = 0;
        while (index < expected.length() && expected.charAt(index) == answer.charAt(index)) {
            index++;
        }
        if (index >= expected.length() - 1) {
            return false;
        }
        if (expected.charAt(index) != answer.charAt(index + 1) || expected.charAt(index + 1) != answer.charAt(index)) {
            return false;
        }
        for (int cursor = index + 2; cursor < expected.length(); cursor++) {
            if (expected.charAt(cursor) != answer.charAt(cursor)) {
                return false;
            }
        }
        return true;
    }

    private static double nearMiss(String expected, String answer) {
        int denom = Math.max(expected.length(), answer.length());
        if (denom == 0) {
            return 0;
        }
        double raw = 1.0 - (double) levenshtein(expected, answer) / denom;
        double rounded = Math.round(Math.max(0, raw) * 1000.0) / 1000.0;
        return Math.min(1, rounded);
    }

    private static int levenshtein(String left, String right) {
        int[] row = new int[right.length() + 1];
        for (int column = 0; column <= right.length(); column++) {
            row[column] = column;
        }
        for (int i = 1; i <= left.length(); i++) {
            int previous = row[0];
            row[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int old = row[j];
                int cost = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                row[j] = Math.min(Math.min(row[j] + 1, row[j - 1] + 1), previous + cost);
                previous = old;
            }
        }
        return row[right.length()];
    }

    private record Hit(String rule, String hint) {
    }

    public record Result(String cause, String causeLabel, String rule, String hint, double nearMiss) {
    }
}
