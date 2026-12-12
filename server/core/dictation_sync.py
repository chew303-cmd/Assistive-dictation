"""把现行听写的过程记录同步到网页后端。

判分仍由后端 PracticeService 写入 practice_item。这里不改本地播报。
开会话、作答、结束和过程事件都会带上设备 ID（连接上的 device_id，来自请求头 device-id）。
后端用它决定记到哪个账号。令牌仍然是 X-Device-Token。
后端没启动、超时或令牌不对时只记日志，并停下这一轮后续的网络调用。

HTTP 是同步的。听写入口（dictation_gate 和 dictation 工具）会把它放到线程里，
避免堵住语音服务的事件循环。
"""
import os

import httpx
from loguru import logger

from core.dictation_remedial import plan_from_payload

TAG = __name__
CONNECT_TIMEOUT = 0.3
READ_TIMEOUT = 0.6


class SyncStopped(Exception):
    """令牌被拒绝或请求超时。这一轮后面不再访问后端。"""


def _usable(value):
    text = (value or "").strip()
    if not text or text.startswith("<") or "你" in text:
        return ""
    return text


def credentials(cfg):
    """配置和环境变量都能提供地址和令牌。占位符视为没配置。"""
    cfg = cfg or {}
    url = _usable(os.environ.get("ASSISTIVE_BACKEND_URL")) or _usable(cfg.get("backend_url"))
    token = _usable(os.environ.get("ASSISTIVE_DEVICE_TOKEN")) or _usable(cfg.get("device_token"))
    if not url or not token:
        return None
    return url.rstrip("/"), token


class DictationSync:
    def __init__(self, cfg, device_id, client_session_id):
        found = credentials(cfg)
        self.base_url = found[0] if found else ""
        self.token = found[1] if found else ""
        self.device_id = device_id or ""
        self.client_session_id = client_session_id or ""
        self.backend_session_id = None
        self.repeats = 0
        self._stopped = False
        self._remedial = False
        self._outcomes = {}

    def publish(self, record):
        if not self.base_url or self._stopped:
            return
        try:
            self._publish(dict(record or {}))
        except SyncStopped as exc:
            self._stopped = True
            logger.bind(tag=TAG).warning(f"听写同步已停下，后面只保留本地日志: {exc}")
        except Exception as exc:
            logger.bind(tag=TAG).warning(f"听写同步失败，听写继续: {exc}")

    def _publish(self, record):
        event = record.get("event")
        if event == "word_played":
            self.repeats = 0
        elif event == "repeat":
            self.repeats += 1
        if event != "idle_stop":
            self._ensure_session()
        if event == "answer" and self.backend_session_id:
            record["repeatCount"] = self.repeats
            try:
                self._submit_answer(record)
            except SyncStopped:
                raise
            except Exception as exc:
                logger.bind(tag=TAG).warning(f"听写作答没有写入后端: {exc}")
        # hold 和 continue 只上报过程事件。路由里没有「正在作答但没有字母」这一支：
        # 抽不出英文字母或数字的话（「嗯」、含糊的话）都是 hold，不写 practice_item。
        self._submit_event(record)
        if event in {"stop", "summary", "remedial_summary"} and self.backend_session_id:
            self._finish()

    def mistakes(self):
        """本轮最后一次作答仍错、且后端给出了三类错因之一的词。答对的不再补。"""
        found = []
        for entry in self._outcomes.values():
            if entry.get("correct"):
                continue
            if entry.get("errorCause") in {"CANNOT_READ", "UNSTABLE", "CONFUSED"}:
                found.append(entry)
        return found

    def fetch_plan(self, mistake):
        if not self.base_url or self._stopped:
            raise RuntimeError("后端不可用")
        data = self._request("/api/device/dictation/remedial-words", {
            "knowledgeCode": mistake.get("knowledgeCode") or "",
            "cause": mistake.get("errorCause") or "",
            "rule": mistake.get("errorRule") or "",
            "word": mistake.get("word") or "",
            "zh": mistake.get("zh") or "",
            "hint": mistake.get("errorHint") or "",
        })
        plan = plan_from_payload(data if isinstance(data, dict) else None)
        if not plan:
            raise RuntimeError("后端没有返回补练词")
        return plan

    def begin_remedial_round(self):
        """结束原轮次之后另开一轮补练。失败时只保留本地日志。"""
        source = self.backend_session_id
        self.backend_session_id = None
        self.repeats = 0
        self._remedial = True
        if not self.base_url or self._stopped or not source:
            return False
        try:
            data = self._request("/api/device/dictation/sessions", {
                "clientSessionId": (self.client_session_id or "dictation") + "-r",
                "deviceId": self.device_id,
                "remedial": True,
                "sourceSessionId": source,
            })
        except SyncStopped as exc:
            self._stopped = True
            logger.bind(tag=TAG).warning(f"补练会话没有打开: {exc}")
            return False
        except Exception as exc:
            logger.bind(tag=TAG).warning(f"补练会话没有打开，改走本地: {exc}")
            return False
        session_id = ""
        if isinstance(data, dict):
            session_id = str(data.get("sessionId") or "")
        if not session_id:
            return False
        self.backend_session_id = session_id
        return True

    def _ensure_session(self):
        if self.backend_session_id or self._remedial:
            return
        data = self._request("/api/device/dictation/sessions", {
            "clientSessionId": self.client_session_id,
            "deviceId": self.device_id,
        })
        session_id = ""
        if isinstance(data, dict):
            session_id = str(data.get("sessionId") or "")
        if not session_id:
            raise RuntimeError("后端没有返回听写会话")
        self.backend_session_id = session_id

    def _submit_answer(self, record):
        body = {
            "word": record.get("word") or "",
            "zh": record.get("zh") or "",
            "answer": record.get("answer") or "",
            "asrText": record.get("asr") or "",
            "repeatCount": self.repeats,
            "deviceId": self.device_id,
        }
        latency = record.get("latency")
        if isinstance(latency, (int, float)) and not isinstance(latency, bool):
            body["responseMs"] = max(0, int(round(float(latency) * 1000)))
        data = self._request(
            f"/api/device/dictation/sessions/{self.backend_session_id}/answers",
            body,
        )
        remote = None
        if isinstance(data, dict) and isinstance(data.get("item"), dict):
            remote = data["item"].get("correct")
        local = record.get("correct")
        if local is not None and remote is not None and bool(local) != bool(remote):
            logger.bind(tag=TAG).warning(
                f"听写判定和后端不一致: 本地 {local}，后端 {remote}，"
                f"单词 {record.get('word')}，答案 {record.get('answer')}"
            )
        self._remember(record, data.get("item") if isinstance(data, dict) else None)

    def _remember(self, record, item):
        if not isinstance(item, dict):
            return
        word = (record.get("word") or "").strip()
        if not word:
            return
        correct = item.get("correct")
        cause = item.get("errorCause") or ""
        if correct is None and not cause:
            return
        self._outcomes[word.lower()] = {
            "word": item.get("expectedSpelling") or word,
            "zh": record.get("zh") or "",
            "correct": bool(correct),
            "errorCause": cause,
            "errorRule": item.get("errorRule") or "",
            "errorHint": item.get("errorHint") or item.get("suggestion") or "",
            "knowledgeCode": item.get("knowledgeCode") or "",
        }

    def _submit_event(self, record):
        event = dict(record)
        event["type"] = record.get("event") or "unknown"
        event["source"] = "DEVICE"
        device_id = self.device_id or record.get("device") or ""
        if device_id:
            event["deviceId"] = device_id
        if record.get("ts"):
            event["at"] = record["ts"]
        if self.backend_session_id:
            event["sessionId"] = self.backend_session_id
            event["clientSession"] = self.client_session_id
        elif self.client_session_id:
            event["sessionId"] = self.client_session_id
        self._request("/api/device/events", {"events": [event]})

    def _finish(self):
        self._request(
            f"/api/device/dictation/sessions/{self.backend_session_id}/finish",
            {"deviceId": self.device_id},
        )

    def _request(self, path, body):
        timeout = httpx.Timeout(READ_TIMEOUT, connect=CONNECT_TIMEOUT)
        try:
            response = httpx.post(
                self.base_url + path,
                json=body,
                headers={"X-Device-Token": self.token},
                timeout=timeout,
            )
        except httpx.TimeoutException as exc:
            raise SyncStopped("后端超时") from exc
        except httpx.HTTPError as exc:
            raise RuntimeError("连不上后端") from exc
        if response.status_code == 401:
            raise SyncStopped("设备令牌被拒绝")
        try:
            payload = response.json()
        except ValueError as exc:
            raise RuntimeError("后端返回的不是 JSON") from exc
        if not isinstance(payload, dict):
            raise RuntimeError("后端返回的不是 JSON")
        if payload.get("code") == 401:
            raise SyncStopped(payload.get("message") or "设备令牌被拒绝")
        if response.status_code >= 400 or payload.get("code") != 200:
            raise RuntimeError(payload.get("message") or f"后端返回 {response.status_code}")
        return payload.get("data")
