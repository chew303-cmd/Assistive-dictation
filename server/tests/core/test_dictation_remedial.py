"""补练话术：三类错因的本地兜底，和后端 RemedialPlanner 用同一句话。"""
from core.dictation_remedial import build_plans, local_plan


def test_three_causes_use_the_same_sentences_as_the_backend():
    unstable = local_plan({
        "errorCause": "UNSTABLE",
        "errorRule": "silent_e_missing_e",
        "knowledgeCode": "silent_e",
        "word": "make",
        "zh": "制作",
        "errorHint": "检查词尾是否漏写 e。",
    })
    assert unstable["strategy"] == "same_rule"
    assert unstable["word"] == "cake"
    assert unstable["prompt"] == "同一个规则，再听一个：蛋糕"

    confused = local_plan({
        "errorCause": "CONFUSED",
        "errorRule": "sh_as_ch",
        "knowledgeCode": "sh",
        "word": "fish",
        "zh": "鱼",
        "errorHint": "这个词里是 sh，不是 ch。",
    })
    assert confused["word"] == "chair"
    assert confused["prompt"] == "这个词里是 sh，不是 ch。对比一下，听：椅子"

    unread = local_plan({
        "errorCause": "CANNOT_READ",
        "errorRule": "unrelated",
        "knowledgeCode": "ee",
        "word": "tree",
        "zh": "树",
        "errorHint": "写出的词和目标差得比较远。",
    })
    assert unread["strategy"] == "slow_replay"
    assert unread["replayOriginal"] is True
    assert unread["prompt"] == "这个词慢一点。中间是两个 e。再听一遍：树"


def test_backend_plan_wins_and_unknown_cause_is_skipped():
    def fetch(mistake):
        if mistake["word"] == "make":
            return {
                "strategy": "same_rule",
                "cause": "UNSTABLE",
                "word": "game",
                "zh": "游戏",
                "knowledgeCode": "silent_e",
                "replayOriginal": False,
                "prompt": "同一个规则，再听一个：游戏",
            }
        raise RuntimeError("后端没有这个词")

    plans = build_plans([
        {"word": "make", "zh": "制作", "errorCause": "UNSTABLE", "knowledgeCode": "silent_e"},
        {"word": "tree", "zh": "树", "errorCause": "CANNOT_READ", "knowledgeCode": "ee"},
        {"word": "apple", "zh": "苹果", "errorCause": "", "correct": False},
    ], fetch)
    assert [item["word"] for item in plans] == ["game", "tree"]
    assert plans[1]["prompt"].endswith("再听一遍：树")


def test_unclassified_replays_the_original_word():
    plan = local_plan({
        "errorCause": "UNSTABLE",
        "knowledgeCode": "unclassified",
        "word": "apple",
        "zh": "苹果",
    })
    assert plan["strategy"] == "replay"
    assert plan["prompt"] == "这个词再听一遍：苹果"
