"""用现行听写状态机走一轮，并核对网页后端里的作答和错因。

不打开 dictation.enabled。没有麦克风时，用识别文本代替孩子说话。
后端地址和设备令牌用环境变量，不要写进这个脚本。

在线（后端已启动）：

    ASSISTIVE_DEVICE_TOKEN=... ASSISTIVE_DEVICE_USER_PASSWORD=... python scripts/sync_dictation_round.py

核对某个已绑定的孩子账号时，把设备 ID 和该账号传进来：

    python scripts/sync_dictation_round.py --device-id aa:bb:cc:dd:ee:ff --username 孩子账号 --password 密码

后端没开时，确认播报和 JSONL 仍在：

    python scripts/sync_dictation_round.py --offline
"""
import argparse
import json
import os
import sys
import tempfile
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SERVER = ROOT / "server"
sys.path.insert(0, str(SERVER))

BACKEND = os.environ.get("ASSISTIVE_BACKEND_URL", "http://127.0.0.1:8081").rstrip("/")
TOKEN = os.environ.get("ASSISTIVE_DEVICE_TOKEN", "test-device-token")
USERNAME = os.environ.get("ASSISTIVE_DEVICE_USERNAME", "device-demo")
PASSWORD = os.environ.get("ASSISTIVE_DEVICE_USER_PASSWORD", "test-device-pass")

STEPS = (
    ("开始听写", "第 1 个单词：苹果"),
    ("Apple!", "答对啦"),
    ("dog", "不对哦，再听一遍：猫"),
    ("再听一遍", "再听一遍：猫"),
    ("kat", "正确答案是 cat"),
    ("结束", "答对 1 个，共 12 个"),
)


def http_json(method, url, body=None, headers=None, timeout=10):
    data = None if body is None else json.dumps(body).encode("utf-8")
    request = urllib.request.Request(url, data=data, method=method, headers={
        "Content-Type": "application/json",
        **(headers or {}),
    })
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8")
        try:
            payload = json.loads(raw)
        except json.JSONDecodeError:
            payload = {"raw": raw}
        return exc.code, payload
    except urllib.error.URLError as exc:
        return 0, {"message": f"连不上后端: {exc.reason}"}


def play(log_dir, device_id):
    if not (SERVER / "data" / ".config.yaml").is_file():
        print("缺少 server/data/.config.yaml。请从 data/.config.example.yaml 复制一份，不要提交。")
        return None
    os.environ["ASSISTIVE_BACKEND_URL"] = BACKEND
    os.environ["ASSISTIVE_DEVICE_TOKEN"] = TOKEN
    from core.dictation_gate import apply_dictation_asr

    class Conn:
        def __init__(self):
            self.config = {
                "dictation": {
                    "word_list_path": "data/wordlist.json",
                    "log_dir": log_dir,
                    "max_attempts": 2,
                    "word_list_source": "local",
                }
            }
            self.device_id = device_id
            self.headers = {}
            self._dictation_session = None
            self.dialogue = None

    conn = Conn()
    spoken = []
    for text, expected in STEPS:
        handled, speech = apply_dictation_asr(conn, text)
        spoken.append({"text": text, "handled": handled, "speech": speech})
        print(f"孩子: {text}")
        print(f"播报: {speech}")
        if not handled or expected not in (speech or ""):
            print(f"播报不符合预期，应包含: {expected}")
            return None
    return spoken


def read_jsonl(log_dir):
    rows = []
    for path in sorted(Path(log_dir).glob("*.jsonl")):
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip():
                rows.append(json.loads(line))
    return rows


def check_saved(rows, device_id):
    kinds = [row["event"] for row in rows]
    if any(row.get("device") != device_id for row in rows):
        print("JSONL 里的 device 应是", device_id)
        return False
    needed = ["word_played", "answer", "repeat", "stop"]
    missing = [kind for kind in needed if kind not in kinds]
    if missing:
        print("JSONL 缺少事件", missing)
        return False
    answers = [row for row in rows if row["event"] == "answer"]
    if [row["answer"] for row in answers] != ["apple", "dog", "kat"]:
        print("JSONL 作答不符合预期", answers)
        return False
    if not answers[0]["correct"] or answers[1]["correct"] or answers[2]["correct"]:
        print("JSONL 对错不符合本地判定", answers)
        return False
    if "near_miss" not in answers[1] or "asr" not in answers[1]:
        print("JSONL 作答缺少 near_miss 或 asr")
        return False
    print("JSONL 事件:", " ".join(kinds))
    return True


def check_backend(username, password):
    status, login = http_json("POST", BACKEND + "/auth/login",
                               {"username": username, "password": password})
    token = ((login.get("data") or {}).get("token")) if isinstance(login, dict) else None
    if status != 200 or not token:
        print("演示账号登录失败", status, login)
        return False
    auth = {"Authorization": "Bearer " + token}
    status, attempts = http_json("GET", BACKEND + "/api/practice/attempts", headers=auth)
    rows = (attempts.get("data") or []) if isinstance(attempts, dict) else []
    if status != 200 or len(rows) < 3:
        print("作答记录没有这轮设备答案", status, attempts)
        return False
    by_answer = {}
    for row in rows:
        by_answer.setdefault(row.get("answer"), row)
    apple = by_answer.get("apple")
    dog = by_answer.get("dog")
    kat = by_answer.get("kat")
    if not apple or not dog or not kat:
        print("作答记录里缺 apple/dog/kat", [row.get("answer") for row in rows])
        return False
    problems = []
    if apple.get("source") != "DEVICE" or not apple.get("correct"):
        problems.append("apple 应是设备答对")
    if dog.get("source") != "DEVICE" or dog.get("correct") or not dog.get("errorCause"):
        problems.append("dog 应是设备答错且有错因")
    if kat.get("source") != "DEVICE" or kat.get("repeatCount") != 1 or kat.get("errorCause") != "UNSTABLE":
        problems.append("kat 应是重听后的掌握不扎实")
    if apple.get("sessionId") != dog.get("sessionId") or apple.get("sessionId") != kat.get("sessionId"):
        problems.append("这三题不在同一轮")
    if apple.get("asrText") != "Apple!":
        problems.append("识别原文没有保留")
    if apple.get("responseMs") is None or kat.get("responseMs") is None:
        problems.append("作答时延没有写入")
    if problems:
        print("作答记录不符合预期:", "；".join(problems))
        print(json.dumps({"apple": apple, "dog": dog, "kat": kat}, ensure_ascii=False, indent=2))
        return False
    status, report = http_json("GET", BACKEND + "/api/practice/report", headers=auth)
    data = report.get("data") if isinstance(report, dict) else None
    causes = (data or {}).get("causes") or []
    diagnosed = [item for item in causes if item.get("count", 0) > 0]
    if status != 200 or not diagnosed:
        print("学习报告没有错因", status, report)
        return False
    session_id = kat.get("sessionId")
    status, events = http_json(
        "GET", BACKEND + "/api/practice/events?sessionKey=" + str(session_id), headers=auth)
    event_rows = events.get("data") if isinstance(events, dict) else []
    event_types = [row.get("eventType") for row in event_rows or []]
    if "repeat" not in event_types or "word_played" not in event_types:
        print("过程事件没有报词或重听", event_types)
        return False
    payloads = " ".join(row.get("payload") or "" for row in event_rows)
    if "near_miss" not in payloads:
        print("过程事件没有 near_miss")
        return False
    print("作答:", json.dumps({
        "apple": {"correct": apple["correct"], "source": apple["source"], "asr": apple.get("asrText"),
                  "responseMs": apple.get("responseMs")},
        "dog": {"answer": dog["answer"], "cause": dog.get("errorCause"), "label": dog.get("errorCauseLabel")},
        "kat": {"cause": kat.get("errorCause"), "label": kat.get("errorCauseLabel"),
                "rule": kat.get("rule"), "repeatCount": kat.get("repeatCount"),
                "nearMiss": kat.get("nearMiss")},
    }, ensure_ascii=False))
    print("报告错因:", json.dumps(diagnosed, ensure_ascii=False))
    print("过程事件:", " ".join(event_types))
    return True


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--offline", action="store_true", help="后端不可达时，只检查播报和 JSONL")
    parser.add_argument("--device-id", default=os.environ.get("ASSISTIVE_DEVICE_ID", "sync-script"),
                        help="模拟设备的 device-id，默认 sync-script")
    parser.add_argument("--username", default=USERNAME, help="核对作答记录时登录的账号，默认 device-demo")
    parser.add_argument("--password", default=PASSWORD, help="上面这个账号的密码")
    args = parser.parse_args()
    global BACKEND, TOKEN
    if args.offline:
        BACKEND = "http://127.0.0.1:9"
        TOKEN = TOKEN or "offline-token"
    elif not TOKEN or TOKEN.startswith("<") or "你" in TOKEN:
        print("请设置 ASSISTIVE_DEVICE_TOKEN，不要把真实令牌写进仓库。")
        return 1
    print(f"设备 ID: {args.device_id}，核对账号: {args.username}")
    with tempfile.TemporaryDirectory() as log_dir:
        spoken = play(log_dir, args.device_id)
        rows = read_jsonl(log_dir)
        if spoken is None or not check_saved(rows, args.device_id):
            return 1
        if args.offline:
            print("后端不可达时，播报和 JSONL 仍正常。")
            return 0
    if not check_backend(args.username, args.password):
        return 1
    print("现行听写已同步到网页后端。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
