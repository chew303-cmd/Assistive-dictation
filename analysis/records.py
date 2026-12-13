"""错因分析用的一条错题。标签是规则错因，不是模型自己判的。"""

from __future__ import annotations

from dataclasses import dataclass

CAUSES = ("CANNOT_READ", "UNSTABLE", "CONFUSED")

CAUSE_LABELS = {
    "CANNOT_READ": "不会读",
    "UNSTABLE": "掌握不扎实",
    "CONFUSED": "知识点混淆",
}

KNOWLEDGE_LABELS = {
    "silent_e": "词尾不发音的 e",
    "sh": "sh 字母组合",
    "ch": "ch 字母组合",
    "double_consonant": "双写辅音",
    "ee": "ee 元音组合",
    "oa": "oa 元音组合",
}


@dataclass(frozen=True)
class Sample:
    knowledge: str
    expected: str
    answer: str
    repeat_count: int | None
    pause_ms: int | None
    response_ms: int | None
    elapsed_ms: int | None
    asr_text: str | None
    source: str
    error_cause: str
    error_rule: str | None
    synthetic: bool
