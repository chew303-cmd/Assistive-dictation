"""backend ErrorDiagnosis 的对照副本，只给离线分析用。

线上听写、补练和错因仍由 Java 的 ErrorDiagnosis 判定。这里不参与判分。
模拟样本的标签由这份副本给出，并用后端测试里的样例自检。
真实作答的标签用库里已经写好的 error_cause，不在这里改写。
若改了 ErrorDiagnosis.java，要同步本文件，并运行 python analysis/diagnosis.py。
"""

from __future__ import annotations

import math
import re
from dataclasses import dataclass

CANNOT_READ = "CANNOT_READ"
UNSTABLE = "UNSTABLE"
CONFUSED = "CONFUSED"

_SILENT_E = re.compile(r"^([^aeiou]*)([aeiou])([^aeiou])e$")
_EE_THEN_CONSONANT = re.compile(r"ee([^aeiou])")
_DOUBLED = re.compile(r"([^aeiou])\1")
_SPELLABLE = re.compile(r"[a-z]{1,64}")

_HINT_SILENT_E_MISSING = "检查词尾是否漏写 e。词尾的 e 通常不发音，但仍要写出来。"
_HINT_SILENT_E_EXTRA = "词尾只需要一个不发音的 e，不要多写。"
_HINT_SILENT_E_AS_EE = "这个词靠词尾不发音的 e，不是两个 e。"
_HINT_SILENT_E_AS_OA = "这个词靠词尾不发音的 e，不是 oa。"
_HINT_SILENT_E_AS_DOUBLE = "这个词靠词尾不发音的 e，不是把辅音写两遍。"
_HINT_SH_AS_CH = "这个词里是 sh，不是 ch。两个读音很近，写的时候要分开。"
_HINT_SH_MISSING_H = "sh 要两个字母一起写，这里漏掉了 h。"
_HINT_CH_AS_SH = "这个词里是 ch，不是 sh。两个读音很近，写的时候要分开。"
_HINT_CH_MISSING_H = "ch 要两个字母一起写，这里漏掉了 h。"
_HINT_DOUBLE_MISSING = "这个词有两个相同的辅音连在一起，少写了一个。"
_HINT_DOUBLE_EXTRA = "双写是两个相同的辅音，不要写成三个。"
_HINT_DOUBLE_AS_SILENT_E = "这个词是双写辅音，不是在词尾加 e。"
_HINT_DOUBLE_AS_EE = "这个词是双写辅音，不是 ee。"
_HINT_DOUBLE_AS_OA = "这个词是双写辅音，不是 oa。"
_HINT_EE_AS_OA = "这个词的元音是 ee，不是 oa。"
_HINT_EE_AS_SILENT_E = "这个词是两个 e，不是词尾加一个不发音的 e。"
_HINT_EE_MISSING = "ee 要写两个 e，这里只写了一个。"
_HINT_EE_EXTRA = "ee 是两个 e，不要多写。"
_HINT_OA_AS_EE = "这个词的元音是 oa，不是 ee。"
_HINT_OA_AS_SILENT_E = "这个词是 oa，不是词尾加一个不发音的 e。"
_HINT_OA_MISSING = "oa 要 o 和 a 都写上，这里漏了一个。"
_HINT_OA_AS_OW = "这个词是 oa，不是 ow。"
_HINT_BLANK = "这次没有写出字母。可以再听一遍，然后按听到的音一个字母一个字母写。"
_HINT_NOT_LETTERS = "这次没有说出完整的英文字母。可以再听一遍，然后一个字母一个字母说。"
_HINT_UNRELATED = "写出的词和目标差得比较远。先确认读音，再整词重写。"
_HINT_REPEATED = "重听了好几次，写出的词仍然和目标差得比较远，更像是还不会读。"
_HINT_RUSHED = "几乎没停顿就写出了不太像的词，更像是还不会读。"
_HINT_SLOW = "想了很久，写出的词仍然和目标差得比较远，更像是还不会读。"
_HINT_HESITANT = "停顿比较久，拼写接近但不对，属于掌握还不扎实。"


@dataclass(frozen=True)
class Result:
    cause: str | None
    cause_label: str | None
    rule: str | None
    hint: str | None
    near_miss: float


def label(cause: str | None) -> str | None:
    if cause is None:
        return None
    return {
        CANNOT_READ: "不会读",
        UNSTABLE: "掌握不扎实",
        CONFUSED: "知识点混淆",
    }.get(cause, cause)


def letters(value: str | None) -> str:
    if value is None:
        return ""
    return "".join(ch for ch in value.lower() if "a" <= ch <= "z")


def diagnose(knowledge, expected_raw, answer_raw, repeat_count, pause_ms, response_ms) -> Result:
    expected = letters(expected_raw)
    answer = letters(answer_raw)
    raw = "" if answer_raw is None else answer_raw.strip().lower()
    spellable = _SPELLABLE.fullmatch(raw) is not None
    if expected and expected == answer and spellable:
        return Result(None, None, None, None, 1.0)
    near = near_miss(expected, answer)
    code = "" if knowledge is None else str(knowledge).strip().lower()
    repeats = 0 if repeat_count is None else max(0, int(repeat_count))
    pause = _clean_ms(pause_ms)
    response = _clean_ms(response_ms)

    confused = _confusion(code, expected, answer)
    if confused is not None:
        return _finish(CONFUSED, confused, near)
    if not spellable and answer and answer == expected:
        return _finish(CANNOT_READ, ("not_a_word", _HINT_NOT_LETTERS), near)
    if not answer:
        if any("0" <= ch <= "9" for ch in raw):
            return _finish(CANNOT_READ, ("not_a_word", _HINT_NOT_LETTERS), 0.0)
        return _finish(CANNOT_READ, ("blank", _HINT_BLANK), 0.0)
    slip = _slip(code, expected, answer)
    if slip is not None:
        return _finish(UNSTABLE, slip, near)
    if _adjacent_swap(expected, answer):
        return _finish(UNSTABLE, ("transposed", _hint_near(code)), near)
    distance = levenshtein(expected, answer)
    if distance <= 1:
        return _finish(UNSTABLE, ("near_miss", _hint_near(code)), near)
    middle = distance == 2 or (near >= 0.5 and distance <= 3)
    if middle:
        if repeats >= 2:
            return _finish(CANNOT_READ, ("repeated_still_wrong", _HINT_REPEATED), near)
        if response is not None and response < 800 and (pause is None or pause < 6000):
            return _finish(CANNOT_READ, ("rushed", _HINT_RUSHED), near)
        if pause is not None and pause >= 6000:
            return _finish(UNSTABLE, ("hesitant_near", _HINT_HESITANT), near)
        return _finish(UNSTABLE, ("edit_distance", _hint_near(code)), near)
    if repeats >= 2:
        return _finish(CANNOT_READ, ("repeated_still_wrong", _HINT_REPEATED), near)
    if response is not None and response >= 20000:
        return _finish(CANNOT_READ, ("slow_and_far", _HINT_SLOW), near)
    return _finish(CANNOT_READ, ("unrelated", _HINT_UNRELATED), near)


def near_miss(expected: str, answer: str) -> float:
    denom = max(len(expected), len(answer))
    if denom == 0:
        return 0.0
    raw = 1.0 - levenshtein(expected, answer) / denom
    scaled = max(0.0, raw) * 1000.0
    rounded = math.floor(scaled + 0.5) / 1000.0
    return min(1.0, rounded)


def levenshtein(left: str, right: str) -> int:
    row = list(range(len(right) + 1))
    for i in range(1, len(left) + 1):
        previous = row[0]
        row[0] = i
        for j in range(1, len(right) + 1):
            old = row[j]
            cost = 0 if left[i - 1] == right[j - 1] else 1
            row[j] = min(row[j] + 1, row[j - 1] + 1, previous + cost)
            previous = old
    return row[len(right)]


def _clean_ms(value) -> int | None:
    if value is None:
        return None
    number = int(value)
    if number < 0:
        return None
    return number


def _finish(cause: str, hit: tuple[str, str], near: float) -> Result:
    rule, hint = hit
    return Result(cause, label(cause), rule, hint, near)


def _confusion(code: str, expected: str, answer: str):
    if code == "silent_e":
        return _silent_e_confusion(expected, answer)
    if code == "sh":
        return _replaced(expected, answer, "sh", "ch", "sh_as_ch", _HINT_SH_AS_CH)
    if code == "ch":
        return _replaced(expected, answer, "ch", "sh", "ch_as_sh", _HINT_CH_AS_SH)
    if code == "double_consonant":
        return _double_confusion(expected, answer)
    if code == "ee":
        return _ee_confusion(expected, answer)
    if code == "oa":
        return _oa_confusion(expected, answer)
    return None


def _silent_e_confusion(expected: str, answer: str):
    matcher = _SILENT_E.fullmatch(expected)
    if matcher is None:
        return None
    head, vowel, consonant = matcher.group(1), matcher.group(2), matcher.group(3)
    if head + "ee" + consonant == answer:
        return ("silent_e_as_ee", _HINT_SILENT_E_AS_EE)
    if head + "oa" + consonant == answer:
        return ("silent_e_as_oa", _HINT_SILENT_E_AS_OA)
    if head + vowel + consonant + consonant == answer:
        return ("silent_e_as_double", _HINT_SILENT_E_AS_DOUBLE)
    return None


def _ee_confusion(expected: str, answer: str):
    as_oa = _replaced(expected, answer, "ee", "oa", "ee_as_oa", _HINT_EE_AS_OA)
    if as_oa is not None:
        return as_oa
    matcher = _EE_THEN_CONSONANT.search(expected)
    if matcher is None:
        return None
    silent = expected[: matcher.start()] + "e" + matcher.group(1) + "e" + expected[matcher.end() :]
    if silent != expected and silent == answer:
        return ("ee_as_silent_e", _HINT_EE_AS_SILENT_E)
    return None


def _oa_confusion(expected: str, answer: str):
    as_ee = _replaced(expected, answer, "oa", "ee", "oa_as_ee", _HINT_OA_AS_EE)
    if as_ee is not None:
        return as_ee
    if "oa" not in expected:
        return None
    silent = expected.replace("oa", "o") + "e"
    if silent != expected and silent == answer:
        return ("oa_as_silent_e", _HINT_OA_AS_SILENT_E)
    return None


def _double_confusion(expected: str, answer: str):
    matcher = _DOUBLED.search(expected)
    if matcher is None:
        return None
    prefix = expected[: matcher.start()]
    letter = matcher.group(1)
    suffix = expected[matcher.end() :]
    reduced = prefix + letter + suffix
    if not reduced.endswith("e") and reduced + "e" == answer:
        return ("double_as_silent_e", _HINT_DOUBLE_AS_SILENT_E)
    if not prefix or not _is_vowel(prefix[-1]):
        return None
    stem = prefix[:-1]
    if stem + "ee" + letter + suffix == answer:
        return ("double_as_ee", _HINT_DOUBLE_AS_EE)
    if stem + "oa" + letter + suffix == answer:
        return ("double_as_oa", _HINT_DOUBLE_AS_OA)
    return None


def _slip(code: str, expected: str, answer: str):
    if code == "silent_e":
        return _silent_e_slip(expected, answer)
    if code == "sh":
        return _replaced(expected, answer, "sh", "s", "sh_missing_h", _HINT_SH_MISSING_H)
    if code == "ch":
        return _replaced(expected, answer, "ch", "c", "ch_missing_h", _HINT_CH_MISSING_H)
    if code == "double_consonant":
        return _double_slip(expected, answer)
    if code == "ee":
        return _ee_slip(expected, answer)
    if code == "oa":
        return _oa_slip(expected, answer)
    return None


def _silent_e_slip(expected: str, answer: str):
    if answer + "e" == expected:
        return ("silent_e_missing_e", _HINT_SILENT_E_MISSING)
    if answer == expected + "e":
        return ("silent_e_extra_e", _HINT_SILENT_E_EXTRA)
    return None


def _double_slip(expected: str, answer: str):
    matcher = _DOUBLED.search(expected)
    if matcher is None:
        return None
    prefix = expected[: matcher.start()]
    letter = matcher.group(1)
    suffix = expected[matcher.end() :]
    if prefix + letter + suffix == answer:
        return ("double_missing_one", _HINT_DOUBLE_MISSING)
    if prefix + letter + letter + letter + suffix == answer:
        return ("double_extra_one", _HINT_DOUBLE_EXTRA)
    return None


def _ee_slip(expected: str, answer: str):
    at = expected.find("ee")
    if at < 0:
        return None
    missing = expected[:at] + "e" + expected[at + 2 :]
    if missing == answer:
        return ("ee_missing_one", _HINT_EE_MISSING)
    extra = expected[:at] + "eee" + expected[at + 2 :]
    if extra == answer:
        return ("ee_extra_one", _HINT_EE_EXTRA)
    return None


def _oa_slip(expected: str, answer: str):
    at = expected.find("oa")
    if at < 0:
        return None
    missing_a = expected[:at] + "o" + expected[at + 2 :]
    missing_o = expected[:at] + "a" + expected[at + 2 :]
    if missing_a == answer or missing_o == answer:
        return ("oa_missing_letter", _HINT_OA_MISSING)
    as_ow = expected[:at] + "ow" + expected[at + 2 :]
    if as_ow == answer:
        return ("oa_as_ow", _HINT_OA_AS_OW)
    return None


def _replaced(expected: str, answer: str, source: str, target: str, rule: str, hint: str):
    candidate = expected.replace(source, target)
    if candidate != expected and candidate == answer:
        return (rule, hint)
    return None


def _hint_near(code: str) -> str:
    return {
        "silent_e": "拼写已经接近，请再检查词尾的 e 和字母顺序。",
        "sh": "拼写已经接近，请再检查 sh 有没有写全。",
        "ch": "拼写已经接近，请再检查 ch 有没有写全。",
        "double_consonant": "拼写已经接近，请再检查有没有少写或多写一个相同的辅音。",
        "ee": "拼写已经接近，请再检查是不是写全了两个 e。",
        "oa": "拼写已经接近，请再检查 oa 有没有写全。",
    }.get(code, "拼写已经接近，漏字母、多字母或顺序有一点错，属于掌握还不扎实。")


def _is_vowel(ch: str) -> bool:
    return ch in "aeiou"


def _adjacent_swap(expected: str, answer: str) -> bool:
    if len(expected) != len(answer) or len(expected) < 2:
        return False
    index = 0
    while index < len(expected) and expected[index] == answer[index]:
        index += 1
    if index >= len(expected) - 1:
        return False
    if expected[index] != answer[index + 1] or expected[index + 1] != answer[index]:
        return False
    for cursor in range(index + 2, len(expected)):
        if expected[cursor] != answer[cursor]:
            return False
    return True


def self_check() -> None:
    """对照 backend ErrorDiagnosisTest 的样例。不一致就停止训练。"""
    cases = [
        ("silent_e", "make", "mak", None, None, None, UNSTABLE, "silent_e_missing_e", None),
        ("sh", "ship", "sip", None, None, None, UNSTABLE, "sh_missing_h", None),
        ("ch", "chair", "cair", None, None, None, UNSTABLE, "ch_missing_h", None),
        ("double_consonant", "rabbit", "rabit", None, None, None, UNSTABLE, "double_missing_one", None),
        ("ee", "sleep", "slep", None, None, None, UNSTABLE, "ee_missing_one", None),
        ("oa", "coat", "cot", None, None, None, UNSTABLE, "oa_missing_letter", None),
        ("silent_e", "make", "dog", None, None, None, CANNOT_READ, "unrelated", 0.0),
        ("sh", "ship", "  ", None, None, None, CANNOT_READ, "blank", None),
        ("ee", "green", "grann", 0, None, None, UNSTABLE, "edit_distance", None),
        ("ee", "green", "grann", 2, 500, 4000, CANNOT_READ, "repeated_still_wrong", None),
        ("sh", "ship", "chip", 5, 12000, 400, CONFUSED, "sh_as_ch", 0.75),
        ("silent_e", "make", "mak", 5, None, None, UNSTABLE, "silent_e_missing_e", None),
        ("silent_e", "make", "meek", None, None, None, CONFUSED, "silent_e_as_ee", None),
        ("silent_e", "home", "homm", None, None, None, CONFUSED, "silent_e_as_double", None),
        ("sh", "fish", "fich", None, None, None, CONFUSED, "sh_as_ch", None),
        ("ch", "lunch", "lunsh", None, None, None, CONFUSED, "ch_as_sh", None),
        ("double_consonant", "bell", "bele", None, None, None, CONFUSED, "double_as_silent_e", None),
        ("double_consonant", "hill", "heel", None, None, None, CONFUSED, "double_as_ee", None),
        ("ee", "green", "groan", None, None, None, CONFUSED, "ee_as_oa", None),
        ("ee", "feet", "fete", None, None, None, CONFUSED, "ee_as_silent_e", None),
        ("oa", "boat", "beet", None, None, None, CONFUSED, "oa_as_ee", None),
        ("oa", "boat", "bote", None, None, None, CONFUSED, "oa_as_silent_e", None),
        ("ch", "cheese", "chouse", 0, None, 400, CANNOT_READ, "rushed", None),
        ("ch", "cheese", "chouse", 0, 6000, 400, UNSTABLE, "hesitant_near", None),
        ("silent_e", "make", "dog", 0, None, 25000, CANNOT_READ, "slow_and_far", None),
        ("silent_e", "make", "maek", 4, None, 200, UNSTABLE, "transposed", None),
        ("oa", "boat", "bowt", None, None, None, UNSTABLE, "oa_as_ow", None),
        ("silent_e", "make", "", None, None, None, CANNOT_READ, "blank", None),
        ("silent_e", "make", "12", None, None, None, CANNOT_READ, "not_a_word", None),
        ("silent_e", "make", "make2", None, None, None, CANNOT_READ, "not_a_word", None),
        ("silent_e", "make", "mak3", None, None, None, UNSTABLE, "silent_e_missing_e", None),
    ]
    for knowledge, expected, answer, repeat, pause, response, cause, rule, near in cases:
        result = diagnose(knowledge, expected, answer, repeat, pause, response)
        if result.cause != cause or result.rule != rule:
            raise AssertionError(
                f"{expected}->{answer}: 期望 {cause}/{rule}，得到 {result.cause}/{result.rule}"
            )
        if result.cause_label != label(cause):
            raise AssertionError(f"{expected} 的中文错因不一致")
        if not result.hint:
            raise AssertionError(f"{expected} 缺少提示")
        if near is not None and result.near_miss != near:
            raise AssertionError(f"{expected}->{answer} near_miss={result.near_miss}，期望 {near}")
    missing = diagnose("silent_e", "make", "mak", None, None, None)
    if missing.hint != _HINT_SILENT_E_MISSING:
        raise AssertionError("漏写 e 的提示与后端不一致")
    confused = diagnose("sh", "ship", "chip", 5, 12000, 400)
    if "sh" not in (confused.hint or ""):
        raise AssertionError("sh 混淆提示应提到 sh")
    ow = diagnose("oa", "boat", "bowt", None, None, None)
    if "ow" not in (ow.hint or ""):
        raise AssertionError("oa/ow 提示应提到 ow")
    correct = diagnose("oa", "boat", " Boat ", 4, 9000, 30000)
    if correct.cause is not None or correct.rule is not None or correct.hint is not None:
        raise AssertionError("答对不应有错因")
    if correct.cause_label is not None or correct.near_miss != 1:
        raise AssertionError("答对的接近程度应为 1，且没有错因名称")


if __name__ == "__main__":
    self_check()
    print("规则副本与后端测试样例一致")
