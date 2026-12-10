package com.assistive.backend.practice;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemedialPlannerTest {
    private static final List<RemedialPlanner.Word> CATALOG = List.of(
            new RemedialPlanner.Word("make", "制作；使得", "silent_e"),
            new RemedialPlanner.Word("cake", "蛋糕", "silent_e"),
            new RemedialPlanner.Word("fish", "鱼", "sh"),
            new RemedialPlanner.Word("ship", "船", "sh"),
            new RemedialPlanner.Word("chair", "椅子", "ch"),
            new RemedialPlanner.Word("tree", "树", "ee"),
            new RemedialPlanner.Word("green", "绿色的", "ee"));

    @Test
    void threeCausesPickDifferentPractice() {
        RemedialPlanner.Plan unstable = RemedialPlanner.plan(ErrorDiagnosis.UNSTABLE, "silent_e_missing_e",
                "silent_e", "make", "制作", "检查词尾是否漏写 e。", CATALOG);
        assertEquals(RemedialPlanner.SAME_RULE, unstable.strategy());
        assertEquals("cake", unstable.word());
        assertEquals("同一个规则，再听一个：蛋糕", unstable.prompt());
        assertFalse(unstable.replayOriginal());

        RemedialPlanner.Plan confused = RemedialPlanner.plan(ErrorDiagnosis.CONFUSED, "sh_as_ch",
                "sh", "fish", "鱼", "这个词里是 sh，不是 ch。", CATALOG);
        assertEquals(RemedialPlanner.CONTRAST, confused.strategy());
        assertEquals("chair", confused.word());
        assertEquals("ch", confused.knowledgeCode());
        assertEquals("这个词里是 sh，不是 ch。对比一下，听：椅子", confused.prompt());

        RemedialPlanner.Plan unread = RemedialPlanner.plan(ErrorDiagnosis.CANNOT_READ, "unrelated",
                "ee", "tree", "树", "写出的词和目标差得比较远。", CATALOG);
        assertEquals(RemedialPlanner.SLOW_REPLAY, unread.strategy());
        assertEquals("tree", unread.word());
        assertTrue(unread.replayOriginal());
        assertEquals("这个词慢一点。中间是两个 e。再听一遍：树", unread.prompt());
    }

    @Test
    void missingPeerReplaysTheOriginalWord() {
        RemedialPlanner.Plan alone = RemedialPlanner.plan(ErrorDiagnosis.UNSTABLE, "near_miss",
                "unclassified", "apple", "苹果", "拼写已经接近。", List.of());
        assertEquals(RemedialPlanner.REPLAY, alone.strategy());
        assertEquals("apple", alone.word());
        assertEquals("这个词再听一遍：苹果", alone.prompt());
        assertNull(RemedialPlanner.plan("OTHER", null, "sh", "fish", "鱼", null, CATALOG));
    }
}
