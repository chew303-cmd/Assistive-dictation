"""用假的小智客户端走一遍现行听写，并核对真实后端。

不打开 dictation.enabled，也不走 server/core/device_dictation/。
客户端按小智协议连上语音服务的 WebSocket，用 listen/detect 直接发识别后的文字，
跳过麦克风、语音识别和语音合成云服务。语音服务改用假的 VAD、ASR、TTS、LLM，
再把听写同步到已经跑起来的后端和数据库。

一条命令（仓库根目录，数据库要能连上）：

    python scripts/simulate_device_e2e.py

后端没开时，脚本会自己拉起，并设置 SPRING_PROFILES_ACTIVE=local。
语音服务由脚本拉起；8000 端口上如果已经有别的进程，脚本会停下来，避免连错。
令牌和密码用环境变量。不写进仓库。默认值和后端测试用的是同一套，只适合本机空库。
"""
import asyncio
import json
import os
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SERVER = ROOT / "server"
BACKEND_DIR = ROOT / "backend"
VOICE_LOG = SERVER / "tmp" / "e2e-voice.log"
BACKEND_LOG = SERVER / "tmp" / "e2e-backend.log"
LLM_LOG = SERVER / "tmp" / "fake-llm.log"
WORD_LIST = SERVER / "tmp" / "e2e-words.json"
DICTATION_LOG = SERVER / "tmp" / "e2e-dictation-logs"
CONFIG_PATH = SERVER / "data" / ".config.yaml"

BACKEND = os.environ.get("ASSISTIVE_BACKEND_URL", "http://127.0.0.1:8081").rstrip("/")
TOKEN = os.environ.get("ASSISTIVE_DEVICE_TOKEN", "test-device-token")
DEMO_USER = os.environ.get("ASSISTIVE_DEVICE_USERNAME", "device-demo")
DEMO_PASSWORD = os.environ.get("ASSISTIVE_DEVICE_USER_PASSWORD", "test-device-pass")
DB_USER = os.environ.get("ASSISTIVE_DB_USER", "mindlink")
DB_PASSWORD = os.environ.get("ASSISTIVE_DB_PASSWORD", "mindlink")
DB_URL = os.environ.get(
    "ASSISTIVE_DB_URL",
    "jdbc:mysql://127.0.0.1:3306/mindlink?connectionTimeZone=UTC",
)
JWT_SECRET = os.environ.get(
    "ASSISTIVE_JWT_SECRET",
    "test-jwt-secret-for-mindlink-device-practice",
)
DEVICE = os.environ.get("ASSISTIVE_DEVICE_ID", "sim-e2e-01")
CHILD_USER = os.environ.get("ASSISTIVE_E2E_CHILD_USERNAME", "sim-e2e-child")
CHILD_PASSWORD = os.environ.get("ASSISTIVE_E2E_CHILD_PASSWORD", "sim-e2e-pass")
VOICE_PORT = int(os.environ.get("ASSISTIVE_E2E_VOICE_PORT", "8000"))
LLM_MARKER = "模拟大模型收到闲聊"

WORDS = {
    "words": [
        {"word": "make", "zh": "制作"},
        {"word": "fish", "zh": "鱼"},
        {"word": "tree", "zh": "树"},
    ]
}


def http_json(method, url, body=None, headers=None, timeout=20):
    data = None if body is None else json.dumps(body).encode("utf-8")
    request = urllib.request.Request(url, data=data, method=method, headers={
        "Content-Type": "application/json",
        **(headers or {}),
    })
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw = response.read().decode("utf-8")
            return response.status, json.loads(raw) if raw else {}
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8")
        try:
            payload = json.loads(raw) if raw else {}
        except json.JSONDecodeError:
            payload = {"raw": raw}
        return exc.code, payload
    except urllib.error.URLError as exc:
        return 0, {"message": f"连不上: {exc.reason}"}


def port_open(port):
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=0.4):
            return True
    except OSError:
        return False


def clear_proxies():
    for key in ("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"):
        os.environ.pop(key, None)
    os.environ["NO_PROXY"] = "127.0.0.1,localhost"
    os.environ["no_proxy"] = "127.0.0.1,localhost"


def child_env():
    env = os.environ.copy()
    for key in ("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"):
        env.pop(key, None)
    env["NO_PROXY"] = "127.0.0.1,localhost"
    env["no_proxy"] = "127.0.0.1,localhost"
    env["PYTHONUNBUFFERED"] = "1"
    return env


def login(username, password):
    status, payload = http_json("POST", BACKEND + "/auth/login",
                                 {"username": username, "password": password})
    token = ((payload.get("data") or {}).get("token")) if isinstance(payload, dict) else None
    return status, token, payload


def auth_header(token):
    return {"Authorization": "Bearer " + token}


_SUBTITLE_PUNCT = set("，。！？、,.!?;；:：~～\"'“”‘’（）()[]【】 \t")


def spoken_text(text):
    """字幕按句号、冒号切开后会去掉两端标点，核对时只看字还在不在。"""
    return "".join(ch for ch in (text or "") if ch not in _SUBTITLE_PUNCT)


def llm_calls():
    if not LLM_LOG.is_file():
        return 0
    return sum(1 for line in LLM_LOG.read_text(encoding="utf-8").splitlines() if line.strip())


def tail(path, lines=80):
    if not path.is_file():
        return ""
    content = path.read_text(encoding="utf-8", errors="replace").splitlines()
    return "\n".join(content[-lines:])


def wait_for(predicate, timeout, label):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if predicate():
            return True
        time.sleep(0.4)
    print(f"等待超时: {label}")
    return False


def write_sim_config():
    WORD_LIST.parent.mkdir(parents=True, exist_ok=True)
    DICTATION_LOG.mkdir(parents=True, exist_ok=True)
    WORD_LIST.write_text(json.dumps(WORDS, ensure_ascii=False), encoding="utf-8")
    if LLM_LOG.exists():
        LLM_LOG.unlink()

    def q(value):
        return json.dumps(str(value), ensure_ascii=False)

    text = "\n".join([
        "# 模拟联调临时配置，由 scripts/simulate_device_e2e.py 写入。",
        "# 已被 git 忽略。不要把 dictation.enabled 设为 true。",
        "server:",
        "  ip: 127.0.0.1",
        f"  port: {VOICE_PORT}",
        "  http_port: 8003",
        f"  websocket: {q(f'ws://127.0.0.1:{VOICE_PORT}/xiaozhi/v1/')}",
        "  auth_key: simulate-device-e2e-not-a-secret",
        "selected_module:",
        "  VAD: FakeVAD",
        "  ASR: FakeASR",
        "  LLM: FakeLLM",
        "  TTS: FakeTTS",
        "  Memory: nomem",
        "  Intent: function_call",
        "VAD:",
        "  FakeVAD:",
        "    type: fake",
        "ASR:",
        "  FakeASR:",
        "    type: fake",
        "LLM:",
        "  FakeLLM:",
        "    type: fake",
        "TTS:",
        "  FakeTTS:",
        "    type: fake",
        "    output_dir: tmp",
        "Memory:",
        "  nomem:",
        "    type: nomem",
        "dictation:",
        "  word_list_source: local",
        f"  word_list_path: {q(WORD_LIST)}",
        '  api_url: ""',
        "  max_attempts: 2",
        f"  log_dir: {q(DICTATION_LOG)}",
        f"  backend_url: {q(BACKEND)}",
        f"  device_token: {q(TOKEN)}",
        "",
    ])
    if "enabled: true" in text or "enabled:true" in text:
        raise SystemExit("模拟配置不应打开 dictation.enabled")
    CONFIG_PATH.write_text(text, encoding="utf-8")


def start_logged(command, cwd, log_path, env):
    log_path.parent.mkdir(parents=True, exist_ok=True)
    handle = log_path.open("w", encoding="utf-8")
    proc = subprocess.Popen(
        command,
        cwd=str(cwd),
        env=env,
        stdout=handle,
        stderr=subprocess.STDOUT,
        stdin=subprocess.DEVNULL,
    )
    return proc, handle


def ensure_backend():
    status, token, payload = login(DEMO_USER, DEMO_PASSWORD)
    if status == 200 and token:
        print("后端已在运行，演示账号可以登录。")
        return None, None
    if port_open(8081):
        print("8081 已有进程，但演示账号登录失败。请先停掉它，或让它使用同一套测试令牌。", payload)
        return "busy", None
    mvnw = BACKEND_DIR / ("mvnw.cmd" if os.name == "nt" else "mvnw")
    if not mvnw.is_file():
        print("找不到", mvnw)
        return "missing", None
    env = child_env()
    env.update({
        "SPRING_PROFILES_ACTIVE": "local",
        "ASSISTIVE_DB_URL": DB_URL,
        "ASSISTIVE_DB_USER": DB_USER,
        "ASSISTIVE_DB_PASSWORD": DB_PASSWORD,
        "ASSISTIVE_JWT_SECRET": JWT_SECRET,
        "ASSISTIVE_DEVICE_TOKEN": TOKEN,
        "ASSISTIVE_DEVICE_USER_PASSWORD": DEMO_PASSWORD,
        "ASSISTIVE_DEVICE_USERNAME": DEMO_USER,
    })
    print("正在启动后端（profile=local）……")
    proc, handle = start_logged([str(mvnw), "spring-boot:run", "-Dspring-boot.run.profiles=local"],
                                 BACKEND_DIR, BACKEND_LOG, env)
    ok = wait_for(lambda: login(DEMO_USER, DEMO_PASSWORD)[0] == 200, 180, "后端启动")
    if not ok:
        print(tail(BACKEND_LOG))
        proc.terminate()
        return "failed", handle
    print("后端已启动。")
    return proc, handle


def start_voice():
    if port_open(VOICE_PORT):
        print(f"语音端口 {VOICE_PORT} 已被占用。请先停掉原来的语音服务，再跑这条模拟。")
        return None, None
    env = child_env()
    env["ASSISTIVE_BACKEND_URL"] = BACKEND
    env["ASSISTIVE_DEVICE_TOKEN"] = TOKEN
    env["ASSISTIVE_FAKE_LLM_LOG"] = str(LLM_LOG)
    print("正在启动语音服务（假的识别和合成）……")
    proc, handle = start_logged([sys.executable, "app.py"], SERVER, VOICE_LOG, env)
    ok = wait_for(lambda: "Websocket地址是" in tail(VOICE_LOG, 200), 90, "语音服务启动")
    if not ok or proc.poll() is not None:
        print(tail(VOICE_LOG))
        if proc.poll() is None:
            proc.terminate()
        return None, handle
    print("语音服务已启动。")
    return proc, handle


def stop_proc(proc):
    if proc is None or proc.poll() is not None:
        return
    proc.terminate()
    try:
        proc.wait(timeout=8)
    except subprocess.TimeoutExpired:
        proc.kill()


async def collect_speech(ws, timeout):
    parts = []
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        remain = max(0.1, deadline - time.monotonic())
        raw = await asyncio.wait_for(ws.recv(), remain)
        if isinstance(raw, bytes):
            continue
        try:
            message = json.loads(raw)
        except json.JSONDecodeError:
            continue
        if not isinstance(message, dict) or message.get("type") != "tts":
            continue
        if message.get("state") == "sentence_start" and message.get("text"):
            parts.append(message["text"])
        if message.get("state") == "stop":
            return "".join(parts)
    raise TimeoutError("没有收到这一句的播报结束")


async def say(ws, text, expected, llm, timeout=25):
    before = llm_calls()
    await ws.send(json.dumps({
        "type": "listen",
        "state": "detect",
        "mode": "manual",
        "text": text,
    }, ensure_ascii=False))
    speech = await collect_speech(ws, timeout)
    calls = llm_calls() - before
    print(f"孩子: {text}")
    print(f"播报: {speech}")
    problems = []
    if spoken_text(expected) not in spoken_text(speech):
        problems.append(f"播报里应有「{expected}」")
    if llm and calls < 1:
        problems.append("这句应交给大模型，但假模型没有被调用")
    if llm and LLM_MARKER not in speech:
        problems.append("交给大模型后应听到模拟标记，而不是词表")
    if llm and ("第 2 个单词" in speech or "第 3 个单词" in speech):
        problems.append("大模型把听写进度报走了")
    if not llm and calls != 0:
        problems.append(f"这句不应交给大模型，假模型被调用了 {calls} 次")
    if not llm and LLM_MARKER in speech:
        problems.append("状态机播报里出现了大模型的话")
    if problems:
        raise AssertionError("；".join(problems))
    return speech


def attempts_of(token):
    status, payload = http_json("GET", BACKEND + "/api/practice/attempts", headers=auth_header(token))
    rows = payload.get("data") if isinstance(payload, dict) else None
    if status != 200 or not isinstance(rows, list):
        raise AssertionError(f"作答记录读取失败 {status} {payload}")
    return rows


def find_answer(rows, answer, asr=None):
    found = []
    for row in rows:
        if row.get("answer") != answer:
            continue
        if asr is not None and row.get("asrText") != asr:
            continue
        found.append(row)
    return found


def check_accounts(demo_token, child_token):
    demo = attempts_of(demo_token)
    child = attempts_of(child_token)
    phase_a = find_answer(demo, "make", "phase-a-make")
    if not phase_a or not phase_a[0].get("correct") or phase_a[0].get("source") != "DEVICE":
        raise AssertionError("未绑定时应记在 device-demo，并且答对")
    if find_answer(child, "make", "phase-a-make"):
        raise AssertionError("未绑定的那一题不应记到测试孩子账号")

    def need(rows, answer, cause):
        matched = [row for row in rows if row.get("answer") == answer and row.get("errorCause") == cause]
        if not matched:
            raise AssertionError(f"孩子账号缺少 {answer} / {cause}")
        return matched[0]

    mak = need(child, "mak", "UNSTABLE")
    fich = need(child, "fich", "CONFUSED")
    missed = need(child, "12", "CANNOT_READ")
    far = need(child, "zzzz", "CANNOT_READ")
    if mak.get("source") != "DEVICE" or fich.get("source") != "DEVICE":
        raise AssertionError("错题来源应为设备")
    session_ids = {mak.get("sessionId"), fich.get("sessionId"), missed.get("sessionId"), far.get("sessionId")}
    if len(session_ids) != 1:
        raise AssertionError(f"三类错因应在同一轮: {session_ids}")
    session_id = mak.get("sessionId")
    if any(row.get("sessionId") == session_id for row in demo):
        raise AssertionError("绑定之后这轮不应再记到 device-demo")
    same_round = [row for row in child if row.get("sessionId") == session_id]
    if any(not (row.get("answer") or "").strip() for row in same_round):
        raise AssertionError("「嗯」这种含糊话不应写入作答")
    if mak.get("repeatCount", 0) < 1:
        raise AssertionError("重听后的 mak 应带上 repeatCount")

    remedial = [row for row in child if row.get("remedial")]
    words = {row.get("spelling") for row in remedial}
    if not {"cake", "chair", "tree"} <= words:
        raise AssertionError(f"补练记录应有 cake、chair、tree，实际 {words}")
    if any(row.get("unitName") != "设备补练" for row in remedial):
        raise AssertionError("补练单元名应为设备补练")
    if any(not row.get("correct") for row in remedial if row.get("spelling") in {"cake", "chair", "tree"}
           and row.get("answer") in {"cake", "chair", "tree"}):
        raise AssertionError("补练三题应判对")

    status, report = http_json("GET", BACKEND + "/api/practice/report", headers=auth_header(child_token))
    causes = ((report.get("data") or {}).get("causes") or []) if isinstance(report, dict) else []
    present = {item.get("code") for item in causes if item.get("count", 0) > 0}
    if status != 200 or not {"CANNOT_READ", "UNSTABLE", "CONFUSED"} <= present:
        raise AssertionError(f"诊断报告没有三类错因 {status} {causes}")

    status, events = http_json(
        "GET", BACKEND + "/api/practice/events?sessionKey=" + str(session_id),
        headers=auth_header(child_token))
    event_rows = events.get("data") if isinstance(events, dict) else []
    event_types = [row.get("eventType") for row in event_rows or []]
    if status != 200 or "word_played" not in event_types or "repeat" not in event_types:
        raise AssertionError(f"过程事件缺少报词或重听 {event_types}")

    status, page = http_json("GET", BACKEND + "/api/practice/remediation", headers=auth_header(child_token))
    data = page.get("data") if isinstance(page, dict) else {}
    suggestions = (data or {}).get("suggestions") or []
    note = (data or {}).get("note") or ""
    if status != 200 or not suggestions or "还不会自动安排多天的课" not in note:
        raise AssertionError(f"补救推荐不符合预期 {status} {page}")

    status, model = http_json("GET", BACKEND + "/api/practice/error-model", headers=auth_header(child_token))
    body = model.get("data") if isinstance(model, dict) else {}
    shap = (body or {}).get("shap") or []
    if status != 200 or not body.get("available") or body.get("model") != "LightGBM" or not shap:
        raise AssertionError(f"错因模型接口不符合预期 {status} {body}")
    if not body.get("disclaimer"):
        raise AssertionError("错因模型应带说明，避免把模拟准确率当成线上结果")

    status, activity = http_json("GET", BACKEND + "/api/practice/device-activity",
                                  headers=auth_header(child_token))
    today = ((activity.get("data") or {}).get("deviceAnswersToday")) if isinstance(activity, dict) else None
    if status != 200 or not isinstance(today, int) or today < 1:
        raise AssertionError(f"设备动态没有今天的作答 {status} {activity}")

    print("作答记录、诊断报告、补救推荐、错因模型都对得上。")
    print("错因:", json.dumps(
        [item for item in causes if item.get("count", 0) > 0], ensure_ascii=False))


def check_unbound_again(demo_token, child_token):
    demo = attempts_of(demo_token)
    child = attempts_of(child_token)
    phase_c = find_answer(demo, "make", "phase-c-make")
    if not phase_c or not phase_c[0].get("correct") or phase_c[0].get("source") != "DEVICE":
        raise AssertionError("解绑后的作答应回到 device-demo")
    if find_answer(child, "make", "phase-c-make"):
        raise AssertionError("解绑后的作答应离开测试孩子账号")
    print("解绑后已回到 device-demo。")


def ensure_child(demo_token):
    status, payload = http_json("POST", BACKEND + "/auth/register", {
        "username": CHILD_USER,
        "password": CHILD_PASSWORD,
        "nickname": "模拟孩子",
        "phone": "13800000000",
        "email": "sim-e2e-child@example.com",
    })
    message = ""
    if isinstance(payload, dict):
        message = str(payload.get("message") or payload.get("msg") or "")
    if status != 200 and "已存在" not in message:
        raise AssertionError(f"注册测试孩子失败 {status} {payload}")
    status, token, payload = login(CHILD_USER, CHILD_PASSWORD)
    if status != 200 or not token:
        raise AssertionError(f"测试孩子登录失败 {status} {payload}")
    status, current = http_json("DELETE", BACKEND + "/api/account/device", headers=auth_header(token))
    if status not in (200, 400, 404):
        raise AssertionError(f"测试前解绑失败 {status} {current}")
    status, bound = http_json("GET", BACKEND + "/api/account/device", headers=auth_header(token))
    if status != 200 or (bound.get("data") or {}).get("bound"):
        raise AssertionError(f"测试开始前设备应是未绑定 {status} {bound}")
    if not demo_token:
        raise AssertionError("演示账号没有登录")
    return token


def bind_device(token):
    status, payload = http_json("PUT", BACKEND + "/api/account/device",
                                 {"deviceId": DEVICE}, headers=auth_header(token))
    if status != 200 or not (payload.get("data") or {}).get("bound"):
        raise AssertionError(f"绑定失败 {status} {payload}")
    print(f"已把 {DEVICE} 绑到 {CHILD_USER}。")


def unbind_device(token):
    status, payload = http_json("DELETE", BACKEND + "/api/account/device", headers=auth_header(token))
    if status != 200 or (payload.get("data") or {}).get("bound"):
        raise AssertionError(f"解绑失败 {status} {payload}")
    print("已解绑。")


def main():
    clear_proxies()
    if not TOKEN or TOKEN.startswith("<") or "你" in TOKEN:
        print("请设置 ASSISTIVE_DEVICE_TOKEN，不要把真实令牌写进仓库。")
        return 1
    backup = CONFIG_PATH.read_bytes() if CONFIG_PATH.is_file() else None
    backend_proc = None
    backend_handle = None
    voice_proc = None
    voice_handle = None
    try:
        write_sim_config()
        backend_proc, backend_handle = ensure_backend()
        if backend_proc == "busy" or backend_proc == "missing" or backend_proc == "failed":
            return 1
        status, demo_token, payload = login(DEMO_USER, DEMO_PASSWORD)
        if status != 200 or not demo_token:
            print("演示账号登录失败", status, payload)
            return 1
        child_token = ensure_child(demo_token)
        voice_proc, voice_handle = start_voice()
        if voice_proc is None:
            return 1
        asyncio.run(run_client_until_bind(demo_token, child_token))
        print("模拟设备联调通过。")
        return 0
    except Exception as exc:
        print("模拟设备联调失败:", exc)
        print("--- 语音服务日志 ---")
        print(tail(VOICE_LOG, 120))
        print("--- 后端日志 ---")
        print(tail(BACKEND_LOG, 40))
        return 1
    finally:
        stop_proc(voice_proc)
        if voice_handle:
            voice_handle.close()
        if backend_handle:
            backend_handle.close()
        if backup is None:
            CONFIG_PATH.unlink(missing_ok=True)
        else:
            CONFIG_PATH.write_bytes(backup)
        if backend_proc not in (None, "busy", "missing", "failed"):
            print("后端仍在 8081 运行，便于接着看网页。语音服务已停，避免假的合成占着 8000。")


async def run_client_until_bind(demo_token, child_token):
    """先走未绑定的一轮，再绑定，再走完整一轮，最后解绑核对。"""
    import websockets

    url = f"ws://127.0.0.1:{VOICE_PORT}/xiaozhi/v1/"
    async with websockets.connect(
        url,
        additional_headers={"device-id": DEVICE, "client-id": DEVICE},
        open_timeout=10,
        max_size=2 ** 20,
    ) as ws:
        await ws.send(json.dumps({
            "type": "hello",
            "version": 1,
            "transport": "websocket",
            "audio_params": {
                "format": "opus",
                "sample_rate": 24000,
                "channels": 1,
                "frame_duration": 60,
            },
        }))
        await asyncio.wait_for(ws.recv(), 10)
        deadline = time.time() + 40
        while time.time() < deadline:
            text = tail(VOICE_LOG, 400)
            if "实例化组件失败" in text:
                raise AssertionError("语音服务组件初始化失败:\n" + text)
            if "连接组件已就绪" in text:
                break
            await asyncio.sleep(0.3)
        else:
            raise AssertionError("语音服务连接没有就绪:\n" + tail(VOICE_LOG, 80))
        await asyncio.sleep(0.3)

        await say(ws, "结束", "当前没有进行中的听写", llm=False)
        await say(ws, "开始听写", "第 1 个单词：制作", llm=False)
        await say(ws, "phase-a-make", "答对啦", llm=False)
        await say(ws, "结束", "答对 1 个", llm=False)
        check_phase_a(demo_token, child_token)

        bind_device(child_token)
        await say(ws, "开始听写", "第 1 个单词：制作", llm=False)
        await say(ws, "嗯", "请回答单词，或者说结束", llm=False)
        await say(ws, "你好呀", "请回答单词，或者说结束", llm=False)
        await say(ws, "今天天气怎么样", LLM_MARKER, llm=True)
        await say(ws, "再听一遍", "再听一遍：制作", llm=False)
        await say(ws, "mak", "不对哦，再听一遍：制作", llm=False)
        await say(ws, "mak", "正确答案是 make", llm=False)
        await say(ws, "狗的英文难道不是off吗？WOLF.", "不对哦，再听一遍：鱼", llm=False)
        await say(ws, "fich", "正确答案是 fish", llm=False)
        await say(ws, "继续听写呀", "继续听写。第 3 个单词：树", llm=False)
        await say(ws, "12", "不对哦，再听一遍：树", llm=False)
        end = await say(ws, "zzzz", "下面补练", llm=False, timeout=40)
        if "同一个规则" not in end or "蛋糕" not in end:
            raise AssertionError("结束后没有按掌握不扎实进入补练: " + end)
        await say(ws, "cake", "对比一下，听：椅子", llm=False)
        chair = await say(ws, "chair", "这个词慢一点", llm=False)
        if "树" not in chair:
            raise AssertionError("不会读的补练应回到「树」: " + chair)
        await say(ws, "tree", "补练结束", llm=False)
        check_accounts(demo_token, child_token)

        unbind_device(child_token)
        await say(ws, "开始听写", "第 1 个单词：制作", llm=False)
        await say(ws, "phase-c-make", "答对啦", llm=False)
        await say(ws, "结束", "答对 1 个", llm=False)
        check_unbound_again(demo_token, child_token)


def check_phase_a(demo_token, child_token):
    demo = attempts_of(demo_token)
    child = attempts_of(child_token)
    phase_a = find_answer(demo, "make", "phase-a-make")
    if not phase_a or not phase_a[0].get("correct") or phase_a[0].get("source") != "DEVICE":
        raise AssertionError("未绑定时应记在 device-demo，并且答对: " + json.dumps(phase_a, ensure_ascii=False))
    if find_answer(child, "make", "phase-a-make"):
        raise AssertionError("未绑定的那一题不应记到测试孩子账号")
    print("未绑定的一轮已记在 device-demo。")


if __name__ == "__main__":
    sys.exit(main())
