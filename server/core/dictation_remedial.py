"""补练规则。错因只用后端已经返回的结果，这里不重新诊断。

优先用后端 POST /api/device/dictation/remedial-words 挑词和话术。
那次请求失败时，用同一套规则和下面的本地词表。本地也挑不到就重听原词。
一轮最多补 3 个，按本轮出错的顺序。最后答对的词不再补。
"""

CAUSES = ("CANNOT_READ", "UNSTABLE", "CONFUSED")
MAX_ITEMS = 3

SYLLABLE = {
    "silent_e": "先读前面的音，最后有一个不发音的 e",
    "sh": "这个音是 s、h，两个字母",
    "ch": "这个音是 c、h，两个字母",
    "double_consonant": "这里有两个一样的辅音连在一起",
    "ee": "中间是两个 e",
    "oa": "中间是 o、a",
}
CONTRAST = {
    "sh_as_ch": "ch",
    "ch_as_sh": "sh",
    "silent_e_as_ee": "ee",
    "ee_as_silent_e": "silent_e",
    "silent_e_as_oa": "oa",
    "oa_as_silent_e": "silent_e",
    "silent_e_as_double": "double_consonant",
    "double_as_silent_e": "silent_e",
    "ee_as_oa": "oa",
    "oa_as_ee": "ee",
    "double_as_ee": "ee",
    "double_as_oa": "oa",
    "oa_as_ow": "oa",
}

# 与 backend data.sql 里启用的词一致，只给后端词表接口失败时用。
CATALOG = (
    ("make", "制作；使得", "silent_e"),
    ("cake", "蛋糕", "silent_e"),
    ("game", "游戏；比赛", "silent_e"),
    ("take", "拿取；带走", "silent_e"),
    ("name", "名字", "silent_e"),
    ("lake", "湖", "silent_e"),
    ("home", "家", "silent_e"),
    ("ship", "船", "sh"),
    ("fish", "鱼", "sh"),
    ("shop", "商店", "sh"),
    ("shell", "贝壳", "sh"),
    ("shoe", "鞋", "sh"),
    ("brush", "刷子", "sh"),
    ("chair", "椅子", "ch"),
    ("chick", "小鸡", "ch"),
    ("lunch", "午餐", "ch"),
    ("peach", "桃子", "ch"),
    ("bench", "长凳", "ch"),
    ("cheese", "奶酪", "ch"),
    ("bell", "铃", "double_consonant"),
    ("hill", "小山", "double_consonant"),
    ("class", "班级；课", "double_consonant"),
    ("dress", "连衣裙", "double_consonant"),
    ("rabbit", "兔子", "double_consonant"),
    ("summer", "夏天", "double_consonant"),
    ("tree", "树", "ee"),
    ("green", "绿色的", "ee"),
    ("feet", "脚（复数）", "ee"),
    ("seed", "种子", "ee"),
    ("sleep", "睡觉", "ee"),
    ("sweet", "甜的", "ee"),
    ("boat", "小船", "oa"),
    ("coat", "外套", "oa"),
    ("road", "道路", "oa"),
    ("goat", "山羊", "oa"),
    ("soap", "肥皂", "oa"),
    ("toast", "烤面包片", "oa"),
)


def _sentence(hint):
    text = (hint or "").strip()
    if not text:
        return "注意这两个规则不一样。"
    if not text.endswith("。") and not text.endswith("！"):
        text += "。"
    return text


def _syllable(knowledge):
    return SYLLABLE.get(knowledge or "", "一个字母一个字母听")


def _other(knowledge, avoid):
    if not knowledge or knowledge == "unclassified":
        return None
    for word, zh, code in CATALOG:
        if code == knowledge and word.lower() != (avoid or "").lower():
            return word, zh, code
    return None


def _plan(strategy, cause, word, zh, knowledge, replay_original, hint, syllable=""):
    if strategy == "slow_replay":
        prompt = f"这个词慢一点。{syllable}。再听一遍：{zh}"
    elif strategy == "same_rule":
        prompt = f"同一个规则，再听一个：{zh}"
    elif strategy == "replay":
        prompt = f"这个词再听一遍：{zh}"
    elif strategy == "contrast":
        prompt = _sentence(hint) + ("再听一遍：" if replay_original else "对比一下，听：") + zh
    else:
        prompt = f"再听一遍：{zh}"
    return {
        "strategy": strategy,
        "cause": cause,
        "word": word,
        "zh": zh,
        "knowledgeCode": knowledge or "",
        "replayOriginal": replay_original,
        "prompt": prompt,
    }


def local_plan(mistake):
    """后端词表接口不可用时的同一套规则。"""
    cause = (mistake or {}).get("errorCause") or (mistake or {}).get("cause") or ""
    if cause not in CAUSES:
        return None
    word = ((mistake or {}).get("word") or "").strip()
    zh = ((mistake or {}).get("zh") or "").strip() or word
    knowledge = (mistake or {}).get("knowledgeCode") or ""
    hint = (mistake or {}).get("errorHint") or (mistake or {}).get("hint") or ""
    rule = (mistake or {}).get("errorRule") or (mistake or {}).get("rule") or ""
    if cause == "CANNOT_READ":
        return _plan("slow_replay", cause, word, zh, knowledge, True, hint, _syllable(knowledge))
    if cause == "UNSTABLE":
        other = _other(knowledge, word)
        if other:
            return _plan("same_rule", cause, other[0], other[1], other[2], False, hint)
        return _plan("replay", cause, word, zh, knowledge, True, hint)
    contrast = CONTRAST.get(rule, knowledge)
    other = _other(contrast, word)
    if other:
        return _plan("contrast", cause, other[0], other[1], other[2], False, hint)
    return _plan("contrast", cause, word, zh, knowledge, True, hint)


def plan_from_payload(data):
    if not isinstance(data, dict):
        return None
    word = (data.get("word") or "").strip()
    prompt = (data.get("prompt") or "").strip()
    if not word or not prompt:
        return None
    return {
        "strategy": data.get("strategy") or "",
        "cause": data.get("cause") or "",
        "word": word,
        "zh": (data.get("zh") or "").strip() or word,
        "knowledgeCode": data.get("knowledgeCode") or "",
        "replayOriginal": bool(data.get("replayOriginal")),
        "prompt": prompt,
    }


def build_plans(mistakes, fetch=None, limit=MAX_ITEMS):
    """按出错顺序挑补练。fetch 抛错时改用本地词表。"""
    plans = []
    for mistake in mistakes or []:
        cause = (mistake or {}).get("errorCause") or (mistake or {}).get("cause") or ""
        if cause not in CAUSES:
            continue
        plan = None
        if fetch is not None:
            try:
                plan = plan_from_payload(fetch(mistake))
            except Exception:
                plan = None
        if plan is None:
            plan = local_plan(mistake)
        if plan:
            plans.append(plan)
        if len(plans) >= limit:
            break
    return plans
