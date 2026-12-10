package com.assistive.backend.practice;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorDiagnosisTest {
    @Test
    void eachKnowledgePointHasATypicalMissAndCorrectAnswersHaveNoCause() {
        record Sample(String knowledge, String expected, String answer, String cause, String rule) {
        }
        List<Sample> samples = List.of(
                new Sample("silent_e", "make", "mak", ErrorDiagnosis.UNSTABLE, "silent_e_missing_e"),
                new Sample("sh", "ship", "sip", ErrorDiagnosis.UNSTABLE, "sh_missing_h"),
                new Sample("ch", "chair", "cair", ErrorDiagnosis.UNSTABLE, "ch_missing_h"),
                new Sample("double_consonant", "rabbit", "rabit", ErrorDiagnosis.UNSTABLE, "double_missing_one"),
                new Sample("ee", "sleep", "slep", ErrorDiagnosis.UNSTABLE, "ee_missing_one"),
                new Sample("oa", "coat", "cot", ErrorDiagnosis.UNSTABLE, "oa_missing_letter"));
        for (Sample sample : samples) {
            ErrorDiagnosis.Result result = ErrorDiagnosis.diagnose(sample.knowledge, sample.expected, sample.answer,
                    null, null, null);
            assertEquals(sample.cause, result.cause(), sample.expected);
            assertEquals(sample.rule, result.rule(), sample.expected);
            assertEquals(ErrorDiagnosis.label(sample.cause), result.causeLabel());
            assertTrue(result.hint() != null && !result.hint().isBlank(), sample.expected);
        }
        ErrorDiagnosis.Result missingE = ErrorDiagnosis.diagnose("silent_e", "make", "mak", null, null, null);
        assertEquals("检查词尾是否漏写 e。词尾的 e 通常不发音，但仍要写出来。", missingE.hint());

        ErrorDiagnosis.Result correct = ErrorDiagnosis.diagnose("oa", "boat", " Boat ", 4, 9000L, 30000L);
        assertNull(correct.cause());
        assertNull(correct.causeLabel());
        assertNull(correct.rule());
        assertNull(correct.hint());
        assertEquals(1, correct.nearMiss());
    }

    @Test
    void threeCausesStayExplainableWhenSignalsAreMissingOrPresent() {
        ErrorDiagnosis.Result unrelated = ErrorDiagnosis.diagnose("silent_e", "make", "dog", null, null, null);
        assertEquals(ErrorDiagnosis.CANNOT_READ, unrelated.cause());
        assertEquals("unrelated", unrelated.rule());
        assertEquals(0, unrelated.nearMiss());

        ErrorDiagnosis.Result blank = ErrorDiagnosis.diagnose("sh", "ship", "  ", null, null, null);
        assertEquals(ErrorDiagnosis.CANNOT_READ, blank.cause());
        assertEquals("blank", blank.rule());

        ErrorDiagnosis.Result unstable = ErrorDiagnosis.diagnose("ee", "green", "grann", 0, null, null);
        assertEquals(ErrorDiagnosis.UNSTABLE, unstable.cause());
        assertEquals("edit_distance", unstable.rule());

        ErrorDiagnosis.Result repeated = ErrorDiagnosis.diagnose("ee", "green", "grann", 2, 500L, 4000L);
        assertEquals(ErrorDiagnosis.CANNOT_READ, repeated.cause());
        assertEquals("repeated_still_wrong", repeated.rule());

        ErrorDiagnosis.Result confused = ErrorDiagnosis.diagnose("sh", "ship", "chip", 5, 12000L, 400L);
        assertEquals(ErrorDiagnosis.CONFUSED, confused.cause());
        assertEquals("sh_as_ch", confused.rule());
        assertTrue(confused.hint().contains("sh"));
        assertEquals(0.75, confused.nearMiss());

        ErrorDiagnosis.Result stillSlip = ErrorDiagnosis.diagnose("silent_e", "make", "mak", 5, null, null);
        assertEquals(ErrorDiagnosis.UNSTABLE, stillSlip.cause());
        assertEquals("silent_e_missing_e", stillSlip.rule());
    }

    @Test
    void crossKnowledgePatternsCoverAllSixCodes() {
        record Sample(String knowledge, String expected, String answer, String rule) {
        }
        List<Sample> samples = List.of(
                new Sample("silent_e", "make", "meek", "silent_e_as_ee"),
                new Sample("silent_e", "home", "homm", "silent_e_as_double"),
                new Sample("sh", "fish", "fich", "sh_as_ch"),
                new Sample("ch", "lunch", "lunsh", "ch_as_sh"),
                new Sample("double_consonant", "bell", "bele", "double_as_silent_e"),
                new Sample("double_consonant", "hill", "heel", "double_as_ee"),
                new Sample("ee", "green", "groan", "ee_as_oa"),
                new Sample("ee", "feet", "fete", "ee_as_silent_e"),
                new Sample("oa", "boat", "beet", "oa_as_ee"),
                new Sample("oa", "boat", "bote", "oa_as_silent_e"));
        for (Sample sample : samples) {
            ErrorDiagnosis.Result result = ErrorDiagnosis.diagnose(sample.knowledge, sample.expected, sample.answer,
                    null, null, null);
            assertEquals(ErrorDiagnosis.CONFUSED, result.cause(), sample.expected + "→" + sample.answer);
            assertEquals(sample.rule, result.rule(), sample.expected + "→" + sample.answer);
            assertEquals("知识点混淆", result.causeLabel());
        }
    }

    @Test
    void pauseAndResponseTimeOnlyMoveAmbiguousAnswers() {
        ErrorDiagnosis.Result rushed = ErrorDiagnosis.diagnose("ch", "cheese", "chouse", 0, null, 400L);
        assertEquals(ErrorDiagnosis.CANNOT_READ, rushed.cause());
        assertEquals("rushed", rushed.rule());

        ErrorDiagnosis.Result hesitant = ErrorDiagnosis.diagnose("ch", "cheese", "chouse", 0, 6000L, 400L);
        assertEquals(ErrorDiagnosis.UNSTABLE, hesitant.cause());
        assertEquals("hesitant_near", hesitant.rule());

        ErrorDiagnosis.Result slow = ErrorDiagnosis.diagnose("silent_e", "make", "dog", 0, null, 25000L);
        assertEquals(ErrorDiagnosis.CANNOT_READ, slow.cause());
        assertEquals("slow_and_far", slow.rule());

        ErrorDiagnosis.Result swapped = ErrorDiagnosis.diagnose("silent_e", "make", "maek", 4, null, 200L);
        assertEquals(ErrorDiagnosis.UNSTABLE, swapped.cause());
        assertEquals("transposed", swapped.rule());

        ErrorDiagnosis.Result ow = ErrorDiagnosis.diagnose("oa", "boat", "bowt", null, null, null);
        assertEquals(ErrorDiagnosis.UNSTABLE, ow.cause());
        assertEquals("oa_as_ow", ow.rule());
        assertTrue(ow.hint().contains("ow"));
    }

    @Test
    void emptyOrDigitAnswersAreCannotRead() {
        ErrorDiagnosis.Result blank = ErrorDiagnosis.diagnose("silent_e", "make", "", null, null, null);
        assertEquals(ErrorDiagnosis.CANNOT_READ, blank.cause());
        assertEquals("blank", blank.rule());

        ErrorDiagnosis.Result digits = ErrorDiagnosis.diagnose("silent_e", "make", "12", null, null, null);
        assertEquals(ErrorDiagnosis.CANNOT_READ, digits.cause());
        assertEquals("not_a_word", digits.rule());

        ErrorDiagnosis.Result noisy = ErrorDiagnosis.diagnose("silent_e", "make", "make2", null, null, null);
        assertEquals(ErrorDiagnosis.CANNOT_READ, noisy.cause());
        assertEquals("not_a_word", noisy.rule());

        ErrorDiagnosis.Result slip = ErrorDiagnosis.diagnose("silent_e", "make", "mak3", null, null, null);
        assertEquals(ErrorDiagnosis.UNSTABLE, slip.cause());
        assertEquals("silent_e_missing_e", slip.rule());
    }
}
