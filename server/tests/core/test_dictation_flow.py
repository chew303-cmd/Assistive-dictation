"""现行听写方案：状态机判定、JSONL、repeat 和结束分数。

真机会话 4e600656 的日志只有 4 条（apple 报词、apple 答对、cat 报词、repeat cat）。
中间的闲聊「狗的英文难道不是off吗？WOLF.」「继续听写呀」没有进状态机，
模型自己报了「第 4 个单词：书」，随后的 repeat 仍停在 cat。
这里按那次对话应有的顺序回放，并断言修正后的判定、索引、播报和日志。
"""
import json
import os
import tempfile
from pathlib import Path

from config.config_loader import get_project_dir

_CONFIG = os.path.join(get_project_dir(), "data", ".config.yaml")
if not os.path.exists(_CONFIG):
    if os.environ.get("DICTATION_TEST_AS_SCRIPT") == "1":
        raise SystemExit("缺少 data/.config.yaml，听写模块无法导入")
    import pytest

    pytest.skip(
        "导入听写模块需要 git 忽略的 data/.config.yaml，当前环境没有这份本地配置",
        allow_module_level=True,
    )

from core.dictation import (  # noqa: E402
    LLM_PROGRESS_NOTE,
    NO_SESSION_TEXT,
    HOLD_TEXT,
    ApiWordListProvider,
    DictationError,
    dialogue_text_for_tool,
    extract_answer,
    get_device_id,
    get_word_list_provider,
    route_utterance,
)
from core.dictation_gate import apply_dictation_asr, remember_dictation_turn  # noqa: E402
from plugins_func.functions.change_role import prompts  # noqa: E402
from plugins_func.functions.dictation import (  # noqa: E402
    begin_session,
    dictation,
    dictation_function_desc,
)


class Conn:
    def __init__(self, log_dir, device_id="unit-test", headers=None):
        self.config = {
            "dictation": {
                "word_list_path": "data/wordlist.json",
                "log_dir": log_dir,
                "max_attempts": 2,
                "word_list_source": "local",
            }
        }
        self.device_id = device_id
        self.headers = headers or {}
        self._dictation_session = None
        self.dialogue = _Dialogue()


class _Dialogue:
    def __init__(self):
        self.messages = []

    def put(self, message):
        self.messages.append(message)


def _logs(log_dir):
    rows = []
    for path in sorted(Path(log_dir).glob("*.jsonl")):
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip():
                rows.append(json.loads(line))
    return rows


def _say(conn, text):
    return apply_dictation_asr(conn, text)


def test_extracts_english_word_from_mixed_asr():
    assert extract_answer("Apple!") == "apple"
    assert extract_answer("APPLE.") == "apple"
    assert extract_answer("是 apple 吗") == "apple"
    assert extract_answer("A P P L E") == "apple"
    assert extract_answer("狗的英文难道不是off吗？WOLF.") == "wolf"
    assert extract_answer("ＷＯＬＦ") == "wolf"
    assert extract_answer("嗯") == ""
    assert extract_answer("继续听写呀") == ""


def test_routes_control_answer_and_passthrough():
    assert route_utterance("我们开始听写吧", False).kind == "start"
    assert route_utterance("结束", False).kind == "idle_end"
    assert route_utterance("听写结束", False).kind == "idle_end"
    assert route_utterance("结束", True).kind == "end"
    assert route_utterance("继续听写呀", True).kind == "continue"
    assert route_utterance("再念一遍", True).kind == "repeat"
    wolf = route_utterance("狗的英文难道不是off吗？WOLF.", True)
    assert wolf.kind == "answer"
    assert wolf.answer == "wolf"
    assert route_utterance("今天天气怎么样", True).kind == "passthrough"
    assert route_utterance("你好呀", True).kind == "hold"
    assert route_utterance('{"speaker":"孩子","content":"结束"}', True).kind == "end"


def test_word_list_stays_out_of_llm_prompt():
    blob = json.dumps(dictation_function_desc, ensure_ascii=False)
    blob += prompts["听写老师"]
    blob += LLM_PROGRESS_NOTE
    for piece in ("苹果", "书", "apple", "cat", "book", "第 4 个单词"):
        assert piece not in blob
    hidden = dialogue_text_for_tool("dictation", "第 4 个单词：书")
    assert hidden == LLM_PROGRESS_NOTE
    assert "书" not in hidden
    connection = Path(get_project_dir(), "core", "connection.py").read_text(encoding="utf-8")
    assert "dialogue_text_for_tool" in connection
    base = Path(get_project_dir(), "agent-base-prompt.txt").read_text(encoding="utf-8")
    assert "苹果" not in base and "第 4 个单词" not in base


def test_device_id_uses_connection_then_headers():
    assert get_device_id(Conn("unused", device_id="3c:dc:75:62:b8:44")) == "3c:dc:75:62:b8:44"
    by_header = Conn("unused", device_id="", headers={"device-id": "aa:bb"})
    assert get_device_id(by_header) == "aa:bb"
    by_client = Conn("unused", device_id=None, headers={"client-id": "client-1"})
    assert get_device_id(by_client) == "client-1"
    assert get_device_id(Conn("unused", device_id=None, headers={})) == "unknown-device"


def test_reveal_repeat_stop_and_new_session():
    with tempfile.TemporaryDirectory() as log_dir:
        conn = Conn(log_dir, device_id="unit-test")
        words = get_word_list_provider(conn.config["dictation"]).load()
        assert len(words) == 12

        handled, speech = _say(conn, "开始听写")
        assert handled and "第 1 个单词：苹果" in speech
        first_id = conn._dictation_session.session_id

        handled, speech = _say(conn, "apple")
        assert handled and "第 2 个单词：猫" in speech

        handled, speech = _say(conn, "dog")
        assert handled and speech == "不对哦，再听一遍：猫"
        assert conn._dictation_session.index == 1

        handled, speech = _say(conn, "pig")
        assert handled and "正确答案是 cat" in speech and "第 3 个单词：狗" in speech
        assert conn._dictation_session.index == 2

        handled, speech = _say(conn, "再听一遍")
        assert handled and speech == "再听一遍：狗"
        assert conn._dictation_session.index == 2

        handled, speech = _say(conn, "结束")
        assert handled and "答对 1 个，共 12 个" in speech
        assert conn._dictation_session is None

        handled, speech = _say(conn, "开始听写")
        assert handled and "第 1 个单词：苹果" in speech
        second_id = conn._dictation_session.session_id
        assert first_id != second_id

        rows = _logs(log_dir)
        first = [row for row in rows if row["session"] == first_id]
        second = [row for row in rows if row["session"] == second_id]
        assert "reveal" in [row["event"] for row in first]
        assert first[-1]["event"] == "stop"
        assert first[-1]["correct"] == 1 and first[-1]["total"] == 12
        assert second[0]["event"] == "word_played" and second[0]["word_index"] == 0
        assert {row["session"] for row in first} == {first_id}
        assert {row["device"] for row in first} == {"unit-test"}

        try:
            ApiWordListProvider("http://x").load()
            raise AssertionError("ApiWordListProvider 应报错")
        except DictationError:
            pass


def test_replay_session_4e600656():
    """闲聊夹杂、答错、继续、repeat、结束、结束后再说结束。"""
    with tempfile.TemporaryDirectory() as log_dir:
        conn = Conn(log_dir, device_id="3c:dc:75:62:b8:44")
        handled, speech = _say(conn, "开始听写")
        assert handled and "第 1 个单词：苹果" in speech
        session_id = conn._dictation_session.session_id

        handled, speech = _say(conn, "Apple!")
        assert handled and "答对啦" in speech and "第 2 个单词：猫" in speech
        assert conn._dictation_session.index == 1

        handled, speech = _say(conn, "狗的英文难道不是off吗？WOLF.")
        assert handled
        assert "不对哦，再听一遍：猫" == speech
        assert "书" not in speech and "第 4 个单词" not in speech
        assert conn._dictation_session.index == 1

        handled, weather = _say(conn, "今天天气怎么样")
        assert handled is False and weather is None
        assert conn._dictation_session.index == 1

        handled, speech = _say(conn, "继续听写呀")
        assert handled
        assert speech == "继续听写。第 2 个单词：猫"
        assert "书" not in speech
        assert conn._dictation_session.index == 1

        handled, speech = _say(conn, "嗯")
        assert handled and speech == HOLD_TEXT
        assert conn._dictation_session.index == 1

        handled, speech = _say(conn, "再念一遍")
        assert handled and speech == "再听一遍：猫"
        assert conn._dictation_session.index == 1

        handled, speech = _say(conn, "结束")
        assert handled and speech == "听写结束。答对 1 个，共 12 个。"
        assert conn._dictation_session is None

        handled, again = _say(conn, "结束")
        assert handled and again == NO_SESSION_TEXT
        assert "听写结束" not in again

        rows = [row for row in _logs(log_dir) if row.get("session") == session_id]
        assert [row["event"] for row in rows] == [
            "word_played",
            "answer",
            "word_played",
            "answer",
            "continue",
            "hold",
            "repeat",
            "stop",
        ]
        assert all(row["session"] == session_id for row in rows)
        assert all(row["device"] == "3c:dc:75:62:b8:44" for row in rows)
        assert all("ts" in row and "word_index" in row for row in rows)
        assert rows[0]["word"] == "apple" and rows[0]["zh"] == "苹果"
        assert rows[1]["answer"] == "apple" and rows[1]["correct"] is True
        assert rows[1]["attempt"] == 1 and rows[1]["near_miss"] == 1.0
        assert isinstance(rows[1]["latency"], (int, float))
        wolf = rows[3]
        assert wolf["answer"] == "wolf" and wolf["correct"] is False
        assert wolf["word"] == "cat" and wolf["zh"] == "猫" and wolf["word_index"] == 1
        assert "WOLF" in wolf["asr"]
        assert "attempt" in wolf and "near_miss" in wolf and "latency" in wolf
        assert rows[4]["event"] == "continue" and rows[4]["word_index"] == 1
        assert rows[4]["word"] == "cat" and rows[4]["zh"] == "猫"
        assert rows[6]["event"] == "repeat" and rows[6]["word_index"] == 1
        assert rows[6]["zh"] == "猫"
        assert rows[7]["event"] == "stop"
        assert rows[7]["correct"] == 1 and rows[7]["total"] == 12 and rows[7]["wrong"] == 1
        assert rows[7]["word"] == "cat"
        assert all(row.get("word") != "book" for row in rows)
        assert "书" not in json.dumps(rows, ensure_ascii=False)

        idle = [row for row in _logs(log_dir) if row["event"] == "idle_stop"]
        assert len(idle) == 1 and idle[0]["session"] == ""
        assert not any(row["event"] == "stop" and row["session"] == "" for row in _logs(log_dir))

        remember_dictation_turn(conn)
        stored = " ".join(message.content for message in conn.dialogue.messages)
        assert "书" not in stored and "苹果" not in stored and "cat" not in stored


def test_tool_stop_without_session_does_not_announce_end():
    with tempfile.TemporaryDirectory() as log_dir:
        conn = Conn(log_dir)
        idle = dictation(conn, "stop")
        assert idle.response == NO_SESSION_TEXT
        assert "听写结束" not in idle.response

        started = dictation(conn, "start")
        assert "第 1 个单词：苹果" in started.response
        checked = dictation(conn, "check", "狗的英文难道不是off吗？WOLF.")
        assert checked.response == "不对哦，再听一遍：苹果"
        again = dictation(conn, "repeat")
        assert again.response == "再听一遍：苹果"
        assert conn._dictation_session.index == 0
        stopped = dictation(conn, "stop")
        assert stopped.response == "听写结束。答对 0 个，共 12 个。"
        second = dictation(conn, "stop")
        assert second.response == NO_SESSION_TEXT
        assert "听写结束" not in second.response


def _restore_env(name, previous):
    if previous is None:
        os.environ.pop(name, None)
    else:
        os.environ[name] = previous


def test_backend_down_still_speaks_and_writes_jsonl():
    previous_url = os.environ.get("ASSISTIVE_BACKEND_URL")
    previous_token = os.environ.get("ASSISTIVE_DEVICE_TOKEN")
    os.environ["ASSISTIVE_BACKEND_URL"] = "http://127.0.0.1:9"
    os.environ["ASSISTIVE_DEVICE_TOKEN"] = "test-device-token"
    try:
        with tempfile.TemporaryDirectory() as log_dir:
            conn = Conn(log_dir, device_id="offline-device")
            handled, speech = _say(conn, "开始听写")
            assert handled and "第 1 个单词：苹果" in speech
            handled, speech = _say(conn, "apple")
            assert handled and "答对啦" in speech and "第 2 个单词：猫" in speech
            handled, speech = _say(conn, "结束")
            assert handled and speech == "听写结束。答对 1 个，共 12 个。"
            rows = _logs(log_dir)
            assert [row["event"] for row in rows] == ["word_played", "answer", "word_played", "stop"]
            assert rows[1]["answer"] == "apple" and rows[1]["correct"] is True
    finally:
        _restore_env("ASSISTIVE_BACKEND_URL", previous_url)
        _restore_env("ASSISTIVE_DEVICE_TOKEN", previous_token)


def test_round_syncs_without_changing_speech():
    from tests.core.test_dictation_sync import BackendStub

    stub = BackendStub()
    previous_url = os.environ.get("ASSISTIVE_BACKEND_URL")
    previous_token = os.environ.get("ASSISTIVE_DEVICE_TOKEN")
    os.environ["ASSISTIVE_BACKEND_URL"] = stub.url
    os.environ["ASSISTIVE_DEVICE_TOKEN"] = "test-device-token"
    try:
        with tempfile.TemporaryDirectory() as log_dir:
            conn = Conn(log_dir, device_id="sync-device")
            handled, speech = _say(conn, "开始听写")
            assert handled and speech == "好，开始听写！第 1 个单词：苹果"
            handled, speech = _say(conn, "Apple!")
            assert handled and "答对啦！第 2 个单词：猫" in speech
            handled, speech = _say(conn, "dog")
            assert handled and speech == "不对哦，再听一遍：猫"
            handled, speech = _say(conn, "再听一遍")
            assert handled and speech == "再听一遍：猫"
            handled, speech = _say(conn, "kat")
            assert handled and "正确答案是 cat" in speech and "第 3 个单词：狗" in speech
            handled, speech = _say(conn, "结束")
            assert handled and speech == "听写结束。答对 1 个，共 12 个。"
            rows = _logs(log_dir)
            answers_logged = [row for row in rows if row["event"] == "answer"]
            assert answers_logged[0]["correct"] is True
            assert "书" not in json.dumps(rows, ensure_ascii=False)
        answers = [call[2] for call in stub.calls if call[0].endswith("/answers")]
        assert [item["answer"] for item in answers] == ["apple", "dog", "kat"]
        assert answers[0]["deviceId"] == "sync-device"
        opened = [call for call in stub.calls if call[0] == "/api/device/dictation/sessions"]
        assert opened[0][2]["deviceId"] == "sync-device"
        assert answers[1]["repeatCount"] == 0
        assert answers[2]["repeatCount"] == 1 and answers[2]["word"] == "cat"
        assert answers[0]["asrText"] == "Apple!"
        events = []
        for call in stub.calls:
            if call[0].endswith("/events"):
                events.extend(call[2]["events"])
        kinds = [event["type"] for event in events]
        assert kinds[0] == "word_played"
        assert "repeat" in kinds and "stop" in kinds and "answer" in kinds
        assert stub.calls[-1][0].endswith("/finish")
        assert all(call[1] == "test-device-token" for call in stub.calls)
    finally:
        stub.stop()
        _restore_env("ASSISTIVE_BACKEND_URL", previous_url)
        _restore_env("ASSISTIVE_DEVICE_TOKEN", previous_token)


def test_remedial_follows_three_causes_and_keeps_normal_speech():
    """错因来自后端时，结束句后面才进入补练。补练词用后端返回的，不改前面的判定。"""
    from tests.core.test_dictation_sync import BackendStub

    def answer_item(body):
        word = body.get("word") or ""
        answer = body.get("answer") or ""
        known = {
            ("make", ""): ("CANNOT_READ", "blank", "silent_e", "这次没有写出字母。"),
            ("make", "mak"): ("UNSTABLE", "silent_e_missing_e", "silent_e", "检查词尾是否漏写 e。"),
            ("fish", "fich"): ("CONFUSED", "sh_as_ch", "sh", "这个词里是 sh，不是 ch。"),
            ("tree", "12"): ("CANNOT_READ", "not_a_word", "ee", "这次没有说出完整的英文字母。"),
            ("tree", "zzzz"): ("CANNOT_READ", "unrelated", "ee", "写出的词和目标差得比较远。"),
        }
        if (word, answer) in known:
            cause, rule, knowledge, hint = known[(word, answer)]
            return {
                "correct": False,
                "errorCause": cause,
                "errorRule": rule,
                "knowledgeCode": knowledge,
                "suggestion": hint,
                "expectedSpelling": word,
                "source": "DEVICE",
            }
        return {
            "correct": answer == word,
            "errorCause": None,
            "expectedSpelling": word,
            "source": "DEVICE",
        }

    def plan(body):
        plans = {
            "make": ("game", "游戏", "同一个规则，再听一个：游戏", "same_rule"),
            "fish": ("chair", "椅子", "这个词里是 sh，不是 ch。对比一下，听：椅子", "contrast"),
            "tree": ("tree", "树", "这个词慢一点。中间是两个 e。再听一遍：树", "slow_replay"),
        }
        word, zh, prompt, strategy = plans[body.get("word")]
        return {
            "strategy": strategy,
            "cause": body.get("cause"),
            "word": word,
            "zh": zh,
            "knowledgeCode": body.get("knowledgeCode") or "",
            "replayOriginal": word == body.get("word"),
            "prompt": prompt,
        }

    stub = BackendStub(answer_item=answer_item, plan=plan)
    previous_url = os.environ.get("ASSISTIVE_BACKEND_URL")
    previous_token = os.environ.get("ASSISTIVE_DEVICE_TOKEN")
    os.environ["ASSISTIVE_BACKEND_URL"] = stub.url
    os.environ["ASSISTIVE_DEVICE_TOKEN"] = "test-device-token"
    try:
        with tempfile.TemporaryDirectory() as log_dir:
            words = Path(log_dir) / "words.json"
            words.write_text(json.dumps({"words": [
                {"word": "make", "zh": "制作"},
                {"word": "fish", "zh": "鱼"},
                {"word": "tree", "zh": "树"},
            ]}, ensure_ascii=False), encoding="utf-8")
            conn = Conn(log_dir, device_id="remedial-device")
            conn.config["dictation"]["word_list_path"] = str(words)

            handled, speech = _say(conn, "开始听写")
            assert handled and speech == "好，开始听写！第 1 个单词：制作"
            handled, speech = _say(conn, "嗯")
            assert handled and speech == HOLD_TEXT
            assert conn._dictation_session.index == 0
            handled, speech = _say(conn, "mak")
            assert handled and speech == "不对哦，再听一遍：制作"
            handled, speech = _say(conn, "mak")
            assert handled and "正确答案是 make" in speech and "第 2 个单词：鱼" in speech
            handled, speech = _say(conn, "fich")
            assert speech == "不对哦，再听一遍：鱼"
            handled, speech = _say(conn, "fich")
            assert "正确答案是 fish" in speech and "第 3 个单词：树" in speech
            handled, speech = _say(conn, "12")
            assert speech == "不对哦，再听一遍：树"
            handled, speech = _say(conn, "zzzz")
            assert "正确答案是 tree" in speech
            assert "答对 0 个，共 3 个" in speech
            assert "下面补练 3 个。" in speech
            assert "同一个规则，再听一个：游戏" in speech
            assert "蛋糕" not in speech
            assert conn._dictation_session is not None and conn._dictation_session.phase == "remedial"

            handled, speech = _say(conn, "game")
            assert handled and speech.startswith("答对啦！")
            assert "对比一下，听：椅子" in speech
            handled, speech = _say(conn, "chair")
            assert "这个词慢一点。中间是两个 e。再听一遍：树" in speech
            handled, speech = _say(conn, "tree")
            assert "答对啦！" in speech and "补练结束" in speech
            assert conn._dictation_session is None

            rows = _logs(log_dir)
            assert any(row["event"] == "remedial_start" and row.get("phase") == "remedial" for row in rows)
            remedial_answers = [row for row in rows if row["event"] == "answer" and row.get("phase") == "remedial"]
            assert [row["answer"] for row in remedial_answers] == ["game", "chair", "tree"]
            assert all(row["correct"] for row in remedial_answers)
        posted = [call[2] for call in stub.calls if call[0].endswith("/answers")]
        assert "" not in [item.get("answer") for item in posted]
        assert "12" in [item.get("answer") for item in posted]
        opens = [call for call in stub.calls if call[0] == "/api/device/dictation/sessions"]
        assert opens[0][2].get("remedial") is not True
        assert opens[0][2].get("deviceId") == "remedial-device"
        assert opens[1][2].get("remedial") is True
        assert opens[1][2].get("deviceId") == "remedial-device"
        assert opens[1][2].get("sourceSessionId") == "42"
        assert stub.calls[-1][0].endswith("/finish")
    finally:
        stub.stop()
        _restore_env("ASSISTIVE_BACKEND_URL", previous_url)
        _restore_env("ASSISTIVE_DEVICE_TOKEN", previous_token)


def test_hold_does_not_score_or_start_remedial():
    """「嗯」和「继续听写呀」只留过程事件。答对之后不因这些话进入补练。"""
    from tests.core.test_dictation_sync import BackendStub

    def answer_item(body):
        word = body.get("word") or ""
        answer = body.get("answer") or ""
        if not answer:
            return {
                "correct": False,
                "errorCause": "CANNOT_READ",
                "errorRule": "blank",
                "knowledgeCode": "unclassified",
                "suggestion": "这次没有写出字母。",
                "expectedSpelling": word,
                "source": "DEVICE",
            }
        return {
            "correct": answer == word,
            "errorCause": None,
            "expectedSpelling": word,
            "source": "DEVICE",
        }

    stub = BackendStub(answer_item=answer_item)
    previous_url = os.environ.get("ASSISTIVE_BACKEND_URL")
    previous_token = os.environ.get("ASSISTIVE_DEVICE_TOKEN")
    os.environ["ASSISTIVE_BACKEND_URL"] = stub.url
    os.environ["ASSISTIVE_DEVICE_TOKEN"] = "test-device-token"
    try:
        with tempfile.TemporaryDirectory() as log_dir:
            conn = Conn(log_dir, device_id="hold-device")
            handled, speech = _say(conn, "开始听写")
            assert handled and "第 1 个单词：苹果" in speech
            before = [call for call in stub.calls if call[0].endswith("/answers")]
            handled, speech = _say(conn, "嗯")
            assert handled and speech == HOLD_TEXT
            assert conn._dictation_session.index == 0
            handled, speech = _say(conn, "继续听写呀")
            assert handled and speech == "继续听写。第 1 个单词：苹果"
            assert conn._dictation_session.index == 0
            after_chat = [call for call in stub.calls if call[0].endswith("/answers")]
            assert after_chat == before
            handled, speech = _say(conn, "apple")
            assert handled and "答对啦" in speech and "第 2 个单词：猫" in speech
            handled, speech = _say(conn, "结束")
            assert handled and speech == "听写结束。答对 1 个，共 12 个。"
            assert "补练" not in speech
            assert conn._dictation_session is None
            rows = [row for row in _logs(log_dir) if row.get("session")]
            assert "hold" in [row["event"] for row in rows]
            assert "continue" in [row["event"] for row in rows]
        posted = [call[2].get("answer") for call in stub.calls if call[0].endswith("/answers")]
        assert posted == ["apple"]
        kinds = []
        for call in stub.calls:
            if call[0].endswith("/events"):
                kinds.extend(event["type"] for event in call[2]["events"])
        assert "hold" in kinds and "continue" in kinds
        assert kinds.count("answer") == 1
    finally:
        stub.stop()
        _restore_env("ASSISTIVE_BACKEND_URL", previous_url)
        _restore_env("ASSISTIVE_DEVICE_TOKEN", previous_token)


def test_spaced_letters_count_as_the_current_word():
    with tempfile.TemporaryDirectory() as log_dir:
        conn = Conn(log_dir)
        begin_session(conn)
        handled, speech = _say(conn, "A P P L E")
        assert handled and "第 2 个单词：猫" in speech
        answer = [row for row in _logs(log_dir) if row["event"] == "answer"][-1]
        assert answer["answer"] == "apple" and answer["correct"] is True


def run_all():
    tests = [
        test_extracts_english_word_from_mixed_asr,
        test_routes_control_answer_and_passthrough,
        test_word_list_stays_out_of_llm_prompt,
        test_device_id_uses_connection_then_headers,
        test_reveal_repeat_stop_and_new_session,
        test_replay_session_4e600656,
        test_tool_stop_without_session_does_not_announce_end,
        test_backend_down_still_speaks_and_writes_jsonl,
        test_round_syncs_without_changing_speech,
        test_remedial_follows_three_causes_and_keeps_normal_speech,
        test_hold_does_not_score_or_start_remedial,
        test_spaced_letters_count_as_the_current_word,
    ]
    for test in tests:
        test()
        print("通过", test.__name__)


if __name__ == "__main__":
    run_all()
    print("\n✅ 听写逻辑冒烟测试全部通过")
