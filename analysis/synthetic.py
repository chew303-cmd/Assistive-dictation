"""按词表生成模拟错题。标签只来自规则副本，过程信号故意不全跟着错因走。"""

from __future__ import annotations

import re

import numpy as np

from diagnosis import diagnose
from records import CAUSES, Sample

# 与 backend data.sql 里的 37 个词一致，方便和真实听写对照。
WORDS = (
    ("silent_e", "make"),
    ("silent_e", "cake"),
    ("silent_e", "game"),
    ("silent_e", "take"),
    ("silent_e", "name"),
    ("silent_e", "lake"),
    ("silent_e", "home"),
    ("sh", "ship"),
    ("sh", "fish"),
    ("sh", "shop"),
    ("sh", "shell"),
    ("sh", "shoe"),
    ("sh", "brush"),
    ("ch", "chair"),
    ("ch", "chick"),
    ("ch", "lunch"),
    ("ch", "peach"),
    ("ch", "bench"),
    ("ch", "cheese"),
    ("double_consonant", "bell"),
    ("double_consonant", "hill"),
    ("double_consonant", "class"),
    ("double_consonant", "dress"),
    ("double_consonant", "rabbit"),
    ("double_consonant", "summer"),
    ("ee", "tree"),
    ("ee", "green"),
    ("ee", "feet"),
    ("ee", "seed"),
    ("ee", "sleep"),
    ("ee", "sweet"),
    ("oa", "boat"),
    ("oa", "coat"),
    ("oa", "road"),
    ("oa", "goat"),
    ("oa", "soap"),
    ("oa", "toast"),
)

_FAR = ("dog", "cat", "bird", "sun", "zzzz", "qqqq", "apple", "book")
_LETTERS = "aeioustxyz"


def generate(rng: np.random.Generator, per_class: int = 200) -> list[Sample]:
    buckets: dict[str, list[Sample]] = {cause: [] for cause in CAUSES}
    seen: set[tuple] = set()
    for knowledge, expected in WORDS:
        for answer in _candidates(knowledge, expected, rng):
            for _draw in range(3):
                repeat, pause, response = _signals(rng)
                result = diagnose(knowledge, expected, answer, repeat, pause, response)
                if result.cause not in buckets:
                    continue
                key = (knowledge, expected, answer, repeat, pause, response, result.cause)
                if key in seen:
                    continue
                seen.add(key)
                buckets[result.cause].append(
                    Sample(
                        knowledge=knowledge,
                        expected=expected,
                        answer=answer,
                        repeat_count=repeat,
                        pause_ms=pause,
                        response_ms=response,
                        elapsed_ms=_elapsed(rng),
                        asr_text=_asr(rng, answer),
                        source="DEVICE" if rng.random() < 0.5 else "WEB",
                        error_cause=result.cause,
                        error_rule=result.rule,
                        synthetic=True,
                    )
                )
    selected: list[Sample] = []
    for cause in CAUSES:
        rows = buckets[cause]
        if len(rows) < per_class:
            raise SystemExit(f"模拟数据里「{cause}」只有 {len(rows)} 条，不足 {per_class} 条")
        picked = rng.choice(len(rows), size=per_class, replace=False)
        selected.extend(rows[int(index)] for index in picked)
    order = rng.permutation(len(selected))
    return [selected[int(index)] for index in order]


def _candidates(knowledge: str, expected: str, rng: np.random.Generator) -> list[str]:
    found = ["", "  ", "12", "3", expected + "2", expected + "e"]
    if expected.endswith("e"):
        found.append(expected[:-1])
    found.extend(_FAR)
    found.extend(_pattern_answers(knowledge, expected))
    for index in range(len(expected) - 1):
        if expected[index] != expected[index + 1]:
            found.append(expected[:index] + expected[index + 1] + expected[index] + expected[index + 2 :])
    for index, ch in enumerate(expected):
        for replacement in _LETTERS:
            if replacement != ch:
                found.append(expected[:index] + replacement + expected[index + 1 :])
    chars = list(expected)
    for _ in range(6):
        if len(chars) < 2:
            break
        first, second = (int(v) for v in rng.choice(len(chars), size=2, replace=False))
        mutated = chars[:]
        mutated[first] = _LETTERS[int(rng.integers(0, len(_LETTERS)))]
        mutated[second] = _LETTERS[int(rng.integers(0, len(_LETTERS)))]
        found.append("".join(mutated))
    unique = []
    seen = set()
    for answer in found:
        if answer not in seen:
            seen.add(answer)
            unique.append(answer)
    return unique


def _pattern_answers(knowledge: str, expected: str) -> list[str]:
    answers: list[str] = []
    if knowledge == "silent_e":
        matcher = re.fullmatch(r"([^aeiou]*)([aeiou])([^aeiou])e", expected)
        if matcher:
            head, vowel, consonant = matcher.group(1), matcher.group(2), matcher.group(3)
            answers.extend([head + "ee" + consonant, head + "oa" + consonant, head + vowel + consonant + consonant])
    elif knowledge == "sh" and "sh" in expected:
        answers.extend([expected.replace("sh", "ch"), expected.replace("sh", "s")])
    elif knowledge == "ch" and "ch" in expected:
        answers.extend([expected.replace("ch", "sh"), expected.replace("ch", "c")])
    elif knowledge == "double_consonant":
        matcher = re.search(r"([^aeiou])\1", expected)
        if matcher:
            prefix = expected[: matcher.start()]
            letter = matcher.group(1)
            suffix = expected[matcher.end() :]
            reduced = prefix + letter + suffix
            answers.append(reduced)
            answers.append(prefix + letter * 3 + suffix)
            if not reduced.endswith("e"):
                answers.append(reduced + "e")
            if prefix and prefix[-1] in "aeiou":
                stem = prefix[:-1]
                answers.append(stem + "ee" + letter + suffix)
                answers.append(stem + "oa" + letter + suffix)
    elif knowledge == "ee" and "ee" in expected:
        at = expected.find("ee")
        answers.append(expected.replace("ee", "oa"))
        answers.append(expected[:at] + "e" + expected[at + 2 :])
        answers.append(expected[:at] + "eee" + expected[at + 2 :])
        matcher = re.search(r"ee([^aeiou])", expected)
        if matcher:
            answers.append(expected[: matcher.start()] + "e" + matcher.group(1) + "e" + expected[matcher.end() :])
    elif knowledge == "oa" and "oa" in expected:
        at = expected.find("oa")
        answers.append(expected.replace("oa", "ee"))
        answers.append(expected.replace("oa", "o") + "e")
        answers.append(expected[:at] + "o" + expected[at + 2 :])
        answers.append(expected[:at] + "a" + expected[at + 2 :])
        answers.append(expected[:at] + "ow" + expected[at + 2 :])
    return answers


def _signals(rng: np.random.Generator) -> tuple[int, int | None, int | None]:
    kind = int(rng.integers(0, 5))
    if kind == 0:
        repeat = int(rng.integers(2, 6))
        pause = _optional_pause(rng)
        response = _optional_response(rng, 200, 18000)
    elif kind == 1:
        repeat = int(rng.integers(0, 2))
        pause = None if rng.random() < 0.4 else int(rng.integers(0, 5000))
        response = int(rng.integers(200, 750))
    elif kind == 2:
        repeat = int(rng.integers(0, 2))
        pause = int(rng.integers(6000, 14000))
        response = _optional_response(rng, 200, 18000)
    elif kind == 3:
        repeat = int(rng.integers(0, 2))
        pause = _optional_pause(rng)
        response = int(rng.integers(20000, 36000))
    else:
        repeat = int(rng.integers(0, 5))
        pause = _optional_pause(rng)
        response = _optional_response(rng, 200, 18000)
    return repeat, pause, response


def _optional_pause(rng: np.random.Generator) -> int | None:
    if rng.random() < 0.35:
        return None
    return int(rng.integers(0, 15000))


def _optional_response(rng: np.random.Generator, low: int, high: int) -> int | None:
    if rng.random() < 0.25:
        return None
    return int(rng.integers(low, high))


def _elapsed(rng: np.random.Generator) -> int | None:
    if rng.random() < 0.35:
        return None
    return int(rng.integers(800, 25000))


def _asr(rng: np.random.Generator, answer: str) -> str | None:
    roll = float(rng.random())
    if roll < 0.4:
        return None
    if roll < 0.75:
        return answer
    if not answer or float(rng.random()) < 0.5:
        return "嗯"
    return answer + "啊"
