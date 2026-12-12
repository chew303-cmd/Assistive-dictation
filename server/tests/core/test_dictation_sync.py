"""现行听写同步客户端：占位符不发请求，作答、事件和结束会打到后端。"""
import json
import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from core.dictation_sync import DictationSync, credentials


class BackendStub(ThreadingHTTPServer):
    def __init__(self, token="test-device-token", status_code=200, answer_item=None, plan=None):
        self.calls = []
        self.token = token
        self.status_code = status_code
        self.answer_item = answer_item
        self.plan = plan
        self._next_session = 42
        super().__init__(("127.0.0.1", 0), _Handler)
        self.thread = threading.Thread(target=self.serve_forever, daemon=True)
        self.thread.start()

    @property
    def url(self):
        host, port = self.server_address[:2]
        return f"http://{host}:{port}"

    def stop(self):
        self.shutdown()
        self.server_close()


class _Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b"{}"
        try:
            body = json.loads(raw.decode("utf-8"))
        except json.JSONDecodeError:
            body = {}
        token = self.headers.get("X-Device-Token")
        self.server.calls.append((self.path, token, body))
        if self.server.status_code == 401 or token != self.server.token:
            self._send(401, {"code": 401, "message": "设备令牌无效", "data": None})
            return
        if self.path.endswith("/remedial-words") and self.server.plan:
            self._send(200, {"code": 200, "data": self.server.plan(body)})
            return
        if self.path.endswith("/answers"):
            if self.server.answer_item:
                item = self.server.answer_item(body)
            else:
                correct = (body.get("answer") or "") == (body.get("word") or "")
                item = {"correct": correct, "source": "DEVICE"}
            self._send(200, {"code": 200, "message": "success", "data": {
                "item": item,
                "status": "IN_PROGRESS",
            }})
            return
        if self.path.endswith("/finish"):
            self._send(200, {"code": 200, "data": {"sessionId": "42", "status": "COMPLETED"}})
            return
        if self.path.endswith("/events"):
            self._send(200, {"code": 200, "data": {"saved": len(body.get("events") or [])}})
            return
        if self.path == "/api/device/dictation/sessions":
            session_id = str(self.server._next_session)
            self.server._next_session += 1
            unit = "设备补练" if body.get("remedial") else "设备听写"
            self._send(200, {"code": 200, "data": {
                "sessionId": session_id, "unitName": unit, "status": "IN_PROGRESS",
            }})
            return
        self._send(404, {"code": 404, "message": "没有这个接口", "data": None})

    def _send(self, status, payload):
        raw = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def log_message(self, fmt, *args):
        return


def test_placeholders_and_missing_token_do_not_sync(monkeypatch):
    monkeypatch.delenv("ASSISTIVE_BACKEND_URL", raising=False)
    monkeypatch.delenv("ASSISTIVE_DEVICE_TOKEN", raising=False)
    assert credentials({"backend_url": "<网页后端地址>", "device_token": "<你的设备服务令牌>"}) is None
    assert credentials({"backend_url": "http://127.0.0.1:8081"}) is None
    monkeypatch.setenv("ASSISTIVE_BACKEND_URL", "http://127.0.0.1:8081/")
    monkeypatch.setenv("ASSISTIVE_DEVICE_TOKEN", "test-device-token")
    assert credentials({}) == ("http://127.0.0.1:8081", "test-device-token")


def test_publish_opens_session_answers_and_stops_after_unauthorized(monkeypatch):
    stub = BackendStub()
    monkeypatch.setenv("ASSISTIVE_BACKEND_URL", stub.url)
    monkeypatch.setenv("ASSISTIVE_DEVICE_TOKEN", "test-device-token")
    try:
        sync = DictationSync({}, "device-1", "abcd1234")
        sync.publish({
            "ts": "2026-12-10T00:00:00.000",
            "session": "abcd1234",
            "device": "device-1",
            "event": "word_played",
            "word_index": 0,
            "word": "apple",
            "zh": "苹果",
        })
        sync.publish({
            "ts": "2026-12-10T00:00:01.000",
            "session": "abcd1234",
            "event": "answer",
            "word": "apple",
            "zh": "苹果",
            "answer": "apple",
            "asr": "Apple!",
            "correct": True,
            "latency": 1.25,
            "near_miss": 1.0,
        })
        sync.publish({
            "ts": "2026-12-10T00:00:02.000",
            "session": "abcd1234",
            "event": "repeat",
            "word": "cat",
            "zh": "猫",
        })
        sync.publish({
            "ts": "2026-12-10T00:00:03.000",
            "session": "abcd1234",
            "event": "answer",
            "word": "cat",
            "zh": "猫",
            "answer": "kat",
            "asr": "kat",
            "correct": False,
            "latency": 2.5,
            "near_miss": 0.67,
        })
        sync.publish({"event": "stop", "session": "abcd1234", "total": 12, "correct": 1, "wrong": 1})
        paths = [call[0] for call in stub.calls]
        assert paths[0] == "/api/device/dictation/sessions"
        assert stub.calls[0][2]["deviceId"] == "device-1"
        assert any(path.endswith("/answers") for path in paths)
        assert paths[-1].endswith("/finish")
        assert stub.calls[-1][2]["deviceId"] == "device-1"
        answers = [call[2] for call in stub.calls if call[0].endswith("/answers")]
        assert answers[0]["deviceId"] == "device-1"
        assert answers[0]["answer"] == "apple" and answers[0]["responseMs"] == 1250
        assert answers[0]["repeatCount"] == 0 and answers[0]["asrText"] == "Apple!"
        assert answers[1]["answer"] == "kat" and answers[1]["repeatCount"] == 1
        events = []
        for call in stub.calls:
            if call[0].endswith("/events"):
                events.extend(call[2]["events"])
        assert [event["type"] for event in events] == ["word_played", "answer", "repeat", "answer", "stop"]
        assert events[0]["deviceId"] == "device-1"
        assert events[1]["near_miss"] == 1.0
        assert events[1]["sessionId"] == "42"
        assert events[1]["clientSession"] == "abcd1234"
        assert all(call[1] == "test-device-token" for call in stub.calls)

        denied = BackendStub(status_code=401)
        monkeypatch.setenv("ASSISTIVE_BACKEND_URL", denied.url)
        try:
            blocked = DictationSync({}, "device-1", "abcd1234")
            blocked.publish({"event": "word_played", "word": "apple", "zh": "苹果"})
            blocked.publish({"event": "answer", "word": "cat", "answer": "kat", "correct": False})
            assert len(denied.calls) == 1
        finally:
            denied.stop()
    finally:
        stub.stop()
