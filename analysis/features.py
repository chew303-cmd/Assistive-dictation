"""从一条错题构造特征。不用 error_cause、error_rule，避免把标签再喂回去。"""

from __future__ import annotations

import re

from diagnosis import letters, levenshtein, near_miss
from records import Sample

FEATURE_LABELS = {
    "repeat_count": "重听次数",
    "pause_sec": "停顿（秒）",
    "pause_missing": "停顿缺失",
    "response_sec": "作答用时（秒）",
    "response_missing": "作答用时缺失",
    "elapsed_sec": "题目耗时（秒）",
    "elapsed_missing": "题目耗时缺失",
    "near_miss": "拼写接近程度",
    "edit_distance": "编辑距离",
    "length_delta": "答案与目标的长度差",
    "answer_blank": "没有写出字母",
    "answer_has_digit": "答案里有数字",
    "source_device": "来自设备",
    "asr_present": "有识别原文",
    "asr_same_as_answer": "识别原文和答案一致",
    "expected_len": "目标词长度",
    "answer_len": "答案长度",
    "kp_silent_e": "知识点：词尾不发音 e",
    "kp_sh": "知识点：sh",
    "kp_ch": "知识点：ch",
    "kp_double_consonant": "知识点：双写辅音",
    "kp_ee": "知识点：ee",
    "kp_oa": "知识点：oa",
    "delta_sh": "sh 出现次数差",
    "delta_ch": "ch 出现次数差",
    "delta_ee": "ee 出现次数差",
    "delta_oa": "oa 出现次数差",
    "delta_double": "双写辅音次数差",
    "delta_tail_e": "词尾 e 有无之差",
}

FEATURE_NAMES = list(FEATURE_LABELS)
_DOUBLED = re.compile(r"([^aeiou])\1")


def vectorize(sample: Sample) -> list[float]:
    expected = letters(sample.expected)
    answer = letters(sample.answer)
    raw = "" if sample.answer is None else sample.answer.strip().lower()
    asr = letters(sample.asr_text)
    pause_missing = _missing(sample.pause_ms)
    response_missing = _missing(sample.response_ms)
    elapsed_missing = _missing(sample.elapsed_ms)
    values = {
        "repeat_count": float(0 if sample.repeat_count is None else max(0, int(sample.repeat_count))),
        "pause_sec": 0.0 if pause_missing else int(sample.pause_ms) / 1000.0,
        "pause_missing": 1.0 if pause_missing else 0.0,
        "response_sec": 0.0 if response_missing else int(sample.response_ms) / 1000.0,
        "response_missing": 1.0 if response_missing else 0.0,
        "elapsed_sec": 0.0 if elapsed_missing else int(sample.elapsed_ms) / 1000.0,
        "elapsed_missing": 1.0 if elapsed_missing else 0.0,
        "near_miss": near_miss(expected, answer),
        "edit_distance": float(levenshtein(expected, answer)),
        "length_delta": float(len(answer) - len(expected)),
        "answer_blank": 1.0 if not answer else 0.0,
        "answer_has_digit": 1.0 if any("0" <= ch <= "9" for ch in raw) else 0.0,
        "source_device": 1.0 if sample.source == "DEVICE" else 0.0,
        "asr_present": 1.0 if sample.asr_text and sample.asr_text.strip() else 0.0,
        "asr_same_as_answer": 1.0 if answer and asr == answer else 0.0,
        "expected_len": float(len(expected)),
        "answer_len": float(len(answer)),
        "kp_silent_e": 1.0 if sample.knowledge == "silent_e" else 0.0,
        "kp_sh": 1.0 if sample.knowledge == "sh" else 0.0,
        "kp_ch": 1.0 if sample.knowledge == "ch" else 0.0,
        "kp_double_consonant": 1.0 if sample.knowledge == "double_consonant" else 0.0,
        "kp_ee": 1.0 if sample.knowledge == "ee" else 0.0,
        "kp_oa": 1.0 if sample.knowledge == "oa" else 0.0,
        "delta_sh": _count(answer, "sh") - _count(expected, "sh"),
        "delta_ch": _count(answer, "ch") - _count(expected, "ch"),
        "delta_ee": _count(answer, "ee") - _count(expected, "ee"),
        "delta_oa": _count(answer, "oa") - _count(expected, "oa"),
        "delta_double": float(len(_DOUBLED.findall(answer)) - len(_DOUBLED.findall(expected))),
        "delta_tail_e": _ends_e(answer) - _ends_e(expected),
    }
    return [float(values[name]) for name in FEATURE_NAMES]


def _missing(value) -> bool:
    return value is None or int(value) < 0


def _count(text: str, piece: str) -> float:
    found = 0
    start = 0
    while True:
        index = text.find(piece, start)
        if index < 0:
            return float(found)
        found += 1
        start = index + len(piece)


def _ends_e(text: str) -> float:
    return 1.0 if text.endswith("e") else 0.0
