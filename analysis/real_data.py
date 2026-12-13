"""从后端已经落库的错题读取特征和标签。读不到时返回空列表和原因，不抛给训练脚本。"""

from __future__ import annotations

import os
from dataclasses import dataclass
from urllib.parse import urlparse

from records import CAUSES, Sample

_QUERY = """
SELECT knowledge_code, expected_spelling, submitted_answer, elapsed_ms, asr_text,
       source, repeat_count, pause_ms, response_ms, error_cause, error_rule
FROM practice_item
WHERE correct = 0
  AND error_cause IN ('CANNOT_READ', 'UNSTABLE', 'CONFUSED')
"""


@dataclass(frozen=True)
class RealLoad:
    samples: list[Sample]
    error: str | None


def load_real() -> RealLoad:
    try:
        import pymysql
    except ImportError:
        return RealLoad([], "未安装 pymysql，没有读取作答库。")
    try:
        host, port, database = _jdbc_target(os.environ.get("ASSISTIVE_DB_URL", ""))
        connection = pymysql.connect(
            host=host,
            port=port,
            user=os.environ.get("ASSISTIVE_DB_USER", "root"),
            password=os.environ.get("ASSISTIVE_DB_PASSWORD", ""),
            database=database,
            charset="utf8mb4",
            cursorclass=pymysql.cursors.DictCursor,
            connect_timeout=3,
            read_timeout=5,
        )
    except Exception as exc:
        return RealLoad([], f"没有连上作答库：{_safe_error(exc)}")
    try:
        with connection.cursor() as cursor:
            cursor.execute(_QUERY)
            rows = cursor.fetchall()
    except Exception as exc:
        return RealLoad([], f"读取 practice_item 失败：{_safe_error(exc)}")
    finally:
        connection.close()
    samples = []
    for row in rows:
        cause = row.get("error_cause")
        if cause not in CAUSES:
            continue
        samples.append(
            Sample(
                knowledge=row.get("knowledge_code") or "",
                expected=row.get("expected_spelling") or "",
                answer="" if row.get("submitted_answer") is None else str(row.get("submitted_answer")),
                repeat_count=row.get("repeat_count"),
                pause_ms=row.get("pause_ms"),
                response_ms=row.get("response_ms"),
                elapsed_ms=row.get("elapsed_ms"),
                asr_text=row.get("asr_text"),
                source=row.get("source") or "WEB",
                error_cause=cause,
                error_rule=row.get("error_rule"),
                synthetic=False,
            )
        )
    return RealLoad(samples, None)


def _safe_error(exc: Exception) -> str:
    text = str(exc).split("\n", 1)[0].strip()
    if not text:
        text = exc.__class__.__name__
    return text[:180]


def _jdbc_target(url: str) -> tuple[str, int, str]:
    raw = url.strip() or "jdbc:mysql://127.0.0.1:3306/mindlink"
    if raw.startswith("jdbc:"):
        raw = raw[len("jdbc:") :]
    parsed = urlparse(raw)
    host = parsed.hostname or "127.0.0.1"
    port = parsed.port or 3306
    database = parsed.path.lstrip("/") or "mindlink"
    return host, port, database
