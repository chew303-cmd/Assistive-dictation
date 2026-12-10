"""用识别文本走一轮三类错因，并核对补练播报和网页记录。

不打开 dictation.enabled。后端地址和设备令牌用环境变量。

    ASSISTIVE_DEVICE_TOKEN=... ASSISTIVE_DEVICE_USER_PASSWORD=... python scripts/remedial_round.py

后端没开时，听写仍能结束，并且不进入补练：

    python scripts/remedial_round.py --offline
"""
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


def play(log_dir, offline):
    if not (SERVER / "data" / ".config.yaml").is_file():
        print("缺少 server/data/.config.yaml。请从 data/.config.example.yaml 复制一份，不要提交。")
        return None
    os.environ["ASSISTIVE_BACKEND_URL"] = BACKEND
    os.environ["ASSISTIVE_DEVICE_TOKEN"] = TOKEN
    from core.dictation import HOLD_TEXT
    from core.dictation_gate import apply_dictation_asr

    words = Path(log_dir) / "words.json"
    words.write_text(json.dumps({"words": [
        {"word": "make", "zh": "制作"},
        {"word": "fish", "zh": "鱼"},
        {"word": "tree", "zh": "树"},
    ]}, ensure_ascii=False), encoding="utf-8")

    class Conn:
        def __init__(self):
            self.config = {
                "dictation": {
                    "word_list_path": str(words),
                    "log_dir": log_dir,
                    "max_attempts": 2,
                    "word_list_source": "local",
                }
            }
            self.device_id = "remedial-script"
            self.headers = {}
            self._dictation_session = None
            self.dialogue = None

    conn = Conn()
    spoken = []

    def say(text, expected):
        handled, speech = apply_dictation_asr(conn, text)
        spoken.append({"text": text, "handled": handled, "speech": speech})
        print(f"孩子: {text}")
        print(f"播报: {speech}")
        if not handled or expected not in (speech or ""):
            print(f"播报不符合预期，应包含: {expected}")
            return False
        return True

    steps = [
        ("开始听写", "第 1 个单词：制作"),
        ("嗯", HOLD_TEXT),
        ("mak", "不对哦，再听一遍：制作"),
        ("mak", "正确答案是 make"),
        ("fich", "不对哦，再听一遍：鱼"),
        ("fich", "正确答案是 fish"),
        ("12", "不对哦，再听一遍：树"),
        ("zzzz", "正确答案是 tree"),
    ]
    for text, expected in steps:
        if not say(text, expected):
            return None
    end = spoken[-1]["speech"] or ""
    if offline:
        if "答对 0 个，共 3 个" not in end or "要再来一轮吗" not in end or "补练" in end:
            print("后端不可达时不应进入补练", end)
            return None
        return spoken
    if "下面补练 3 个。" not in end or "同一个规则，再听一个：蛋糕" not in end:
        print("结束后没有按掌握不扎实进入补练", end)
        return None
    if not say("cake", "对比一下，听：椅子"):
        return None
    if not say("chair", "这个词慢一点。中间是两个 e。再听一遍：树"):
        return None
    if not say("tree", "补练结束"):
        return None
    if conn._dictation_session is not None:
        print("补练结束后会话还在")
        return None
    return spoken


def check_saved(log_dir, offline):
    rows = []
    for path in sorted(Path(log_dir).glob("*.jsonl")):
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip():
                rows.append(json.loads(line))
    kinds = [row["event"] for row in rows]
    if "word_played" not in kinds or "answer" not in kinds:
        print("JSONL 缺少报词或作答", kinds)
        return False
    if offline:
        if "remedial_start" in kinds:
            print("后端不可达时不应写补练事件", kinds)
            return False
        print("JSONL 事件:", " ".join(kinds))
        return True
    remedial = [row for row in rows if row.get("phase") == "remedial" and row["event"] == "answer"]
    if [row["answer"] for row in remedial] != ["cake", "chair", "tree"]:
        print("补练 JSONL 不符合预期", remedial)
        return False
    if not all(row["correct"] for row in remedial):
        print("补练答案应判对", remedial)
        return False
    print("JSONL 事件:", " ".join(kinds))
    return True


def check_backend():
    status, login = http_json("POST", BACKEND + "/auth/login",
                              {"username": USERNAME, "password": PASSWORD})
    token = ((login.get("data") or {}).get("token")) if isinstance(login, dict) else None
    if status != 200 or not token:
        print("演示账号登录失败", status, login)
        return False
    auth = {"Authorization": "Bearer " + token}
    status, attempts = http_json("GET", BACKEND + "/api/practice/attempts", headers=auth)
    rows = (attempts.get("data") or []) if isinstance(attempts, dict) else []
    if status != 200:
        print("作答记录读取失败", status, attempts)
        return False
    by_answer = {}
    for row in rows:
        by_answer.setdefault(row.get("answer"), row)
    digits = by_answer.get("12")
    mak = by_answer.get("mak")
    fich = by_answer.get("fich")
    problems = []
    if mak:
        same_round = [row for row in rows if row.get("sessionId") == mak.get("sessionId")]
        if any(not (row.get("answer") or "").strip() for row in same_round):
            problems.append("「嗯」这种 hold 不应写入这轮作答")
    if not digits or digits.get("correct") or digits.get("errorCause") != "CANNOT_READ":
        problems.append("带数字的答案应记成不会读")
    if not mak or mak.get("errorCause") != "UNSTABLE":
        problems.append("mak 应是掌握不扎实")
    if not fich or fich.get("errorCause") != "CONFUSED":
        problems.append("fich 应是知识点混淆")
    remedial = [row for row in rows if row.get("remedial")]
    words = {row.get("spelling") for row in remedial}
    if not {"cake", "chair", "tree"} <= words:
        problems.append("补练记录里应能看到 cake、chair、tree")
    if any(row.get("unitName") != "设备补练" for row in remedial):
        problems.append("补练单元名应为设备补练")
    if problems:
        print("作答记录不符合预期:", "；".join(problems))
        print(json.dumps(rows[:12], ensure_ascii=False, indent=2))
        return False
    status, report = http_json("GET", BACKEND + "/api/practice/report", headers=auth)
    causes = ((report.get("data") or {}).get("causes") or []) if isinstance(report, dict) else []
    present = {item.get("code") for item in causes if item.get("count", 0) > 0}
    if status != 200 or not {"CANNOT_READ", "UNSTABLE", "CONFUSED"} <= present:
        print("学习报告没有三类错因", status, causes)
        return False
    status, page = http_json("GET", BACKEND + "/api/practice/remediation", headers=auth)
    suggestions = ((page.get("data") or {}).get("suggestions") or []) if isinstance(page, dict) else []
    note = ((page.get("data") or {}).get("note") or "") if isinstance(page, dict) else ""
    if status != 200 or not suggestions or "还不会自动安排多天的课" not in note:
        print("补救推荐不符合预期", status, page)
        return False
    print("补练记录:", ", ".join(f"{row.get('spelling')} {row.get('answer')}" for row in remedial))
    print("报告错因:", json.dumps(causes, ensure_ascii=False))
    print("补救推荐:", json.dumps([{
        "cause": item.get("causeLabel"),
        "from": item.get("spelling"),
        "next": item.get("practiceWord"),
        "prompt": item.get("prompt"),
    } for item in suggestions], ensure_ascii=False, indent=2))
    return True


def main():
    offline = "--offline" in sys.argv
    global BACKEND, TOKEN
    if offline:
        BACKEND = "http://127.0.0.1:9"
        TOKEN = TOKEN or "offline-token"
    elif not TOKEN or TOKEN.startswith("<") or "你" in TOKEN:
        print("请设置 ASSISTIVE_DEVICE_TOKEN，不要把真实令牌写进仓库。")
        return 1
    with tempfile.TemporaryDirectory() as log_dir:
        spoken = play(log_dir, offline)
        if spoken is None or not check_saved(log_dir, offline):
            return 1
        if offline:
            print("后端不可达时，听写结束，没有进入补练。")
            return 0
    if not check_backend():
        return 1
    print("补练已写入网页后端。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
