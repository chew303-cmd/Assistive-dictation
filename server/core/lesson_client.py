"""设备向后端领取按课听写。令牌和地址与现行听写同步相同。"""
import json
import urllib.error
import urllib.request

from core.dictation_sync import credentials

CONNECT_HINT = "按课听写暂时连不上后端"


class LessonClientError(Exception):
    pass


class LessonClient:
    def __init__(self, base_url, token, device_id, timeout=2.5):
        self.base_url = (base_url or "").rstrip("/")
        self.token = token or ""
        self.device_id = device_id or ""
        self.timeout = timeout

    @classmethod
    def from_conn(cls, conn):
        cfg = (getattr(conn, "config", None) or {}).get("dictation", {}) or {}
        found = credentials(cfg)
        if not found:
            return None
        from core.dictation import get_device_id

        return cls(found[0], found[1], get_device_id(conn))

    def next_task(self):
        data = self._request("GET", f"/api/device/lesson-tasks/next?deviceId={urllib.request.quote(self.device_id)}")
        if not data:
            return None
        return data

    def claim(self, task_id):
        return self._request("POST", f"/api/device/lesson-tasks/{task_id}/claim", {"deviceId": self.device_id})

    def progress(self, task_id, event, index):
        return self._request(
            "POST",
            f"/api/device/lesson-tasks/{task_id}/progress",
            {"deviceId": self.device_id, "event": event, "index": index},
        )

    def submit_answer(self, task_id, answer, asr_text=None, repeat_count=0, response_ms=None):
        body = {
            "deviceId": self.device_id,
            "answer": answer,
            "asrText": asr_text if asr_text is not None else answer,
            "repeatCount": repeat_count,
        }
        if response_ms is not None:
            body["responseMs"] = response_ms
        data = self._request("POST", f"/api/device/lesson-tasks/{task_id}/answers", body)
        item = (data or {}).get("item") or {}
        return item

    def _request(self, method, path, body=None):
        payload = None if body is None else json.dumps(body).encode("utf-8")
        request = urllib.request.Request(
            self.base_url + path,
            data=payload,
            method=method,
            headers={
                "X-Device-Token": self.token,
                "Content-Type": "application/json",
                "Accept": "application/json",
            },
        )
        try:
            with urllib.request.urlopen(request, timeout=self.timeout) as response:
                raw = response.read().decode("utf-8")
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", errors="replace")
            raise LessonClientError(f"{exc.code} {detail}") from exc
        except Exception as exc:
            raise LessonClientError(CONNECT_HINT) from exc
        parsed = json.loads(raw) if raw else {}
        if parsed.get("code") not in (200, None):
            raise LessonClientError(parsed.get("message") or "按课听写被拒绝")
        return parsed.get("data")
