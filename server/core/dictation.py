"""听写模式核心逻辑（与服务器框架解耦，便于复用和单测）

设计要点：
- 单词来源通过 WordListProvider 抽象。当前提供 LocalWordListProvider（读本地 JSON）；
  后续要对接团队后端时，实现 ApiWordListProvider 并在配置里把 word_list_source 改成
  "api" 即可，业务代码不需要改动。
- 会话状态挂在连接对象上，一个设备一个会话，互不干扰。
- 会话进行中，孩子的识别文本先在这里匹配答案、重听、继续、结束。
  只有明确不是听写的话才交给大模型。报词句子只从这里生成。
- 过程信号（报词时间、作答内容、对错、尝试次数、近似度、作答时延）实时写入 JSONL
  日志，供后续"感-诊-迁-策"功能使用。状态机经手的每一步都要落一条。
- 同一条记录会再尝试同步到网页后端。后端不可用时只记日志，不改变播报和判定。
"""
import difflib
import json
import os
import re
import time
import unicodedata
import uuid
from datetime import datetime

from config.config_loader import get_project_dir
from config.logger import setup_logging
from core.dictation_remedial import build_plans
from core.dictation_sync import DictationSync

TAG = __name__
logger = setup_logging()

# 写进大模型对话历史的占位。不能带词表，也不能带当前题目。
LLM_PROGRESS_NOTE = "听写流程已由系统播报。"
NO_SESSION_TEXT = "当前没有进行中的听写"
HOLD_TEXT = "请回答单词，或者说结束"
_LATIN_WORD = re.compile(r"[A-Za-z0-9]+")
_PUNCT = set(" \t\r\n，。！？、,.!?;；:：~～\"'“”‘’（）()[]【】…·-—_《》<>")
_TRAIL = set("呀啊吧呢嘛哦喔哈哟呐吗")
_PREFIXES = ("请你帮我", "请帮我", "我想要", "我要", "我想", "帮我", "请你", "请")
_END_PHRASES = (
    "结束听写", "停止听写", "退出听写", "不听写了", "听写结束",
    "不听了", "不写了", "结束",
)
_REPEAT_PHRASES = (
    "再念一遍", "再读一遍", "再听一遍", "再说一遍", "再报一遍", "再来一遍",
    "没听清", "没听见", "听不清", "听不见", "重复一遍", "重听一遍",
    "再念", "再读", "重听", "重复", "repeat",
)
_CONTINUE_PHRASES = ("继续听写", "接着听写", "继续", "接着来", "接着")
_PASS_KEYWORDS = (
    "播放音乐", "放首歌", "放一首歌", "来首歌", "听首歌", "放歌",
    "天气", "新闻", "切换角色", "几点了", "现在几点", "什么时间", "几点钟",
    "再见", "拜拜", "晚安",
)


class DictationError(Exception):
    pass


class Route:
    """一句话在听写状态机里的归类。"""

    def __init__(self, kind, answer=""):
        self.kind = kind
        self.answer = answer


def dialogue_text_for_tool(tool_name, spoken):
    """工具结果进对话历史时，听写报词换成不含题目的占位。"""
    if tool_name == "dictation":
        return LLM_PROGRESS_NOTE
    return spoken


def extract_english_words(text):
    """从大小写、标点和中英混杂的识别文本里抽出英文单词。

    连续的单字母（如 A P P L E）收成一个词。多个词都保留，判定时用最后一个。
    """
    if not text:
        return []
    normalized = unicodedata.normalize("NFKC", str(text))
    tokens = _LATIN_WORD.findall(normalized)
    words = []
    letters = []

    def flush():
        if letters:
            words.append("".join(letters))
            letters.clear()

    for token in tokens:
        lowered = token.lower()
        if len(lowered) == 1 and lowered.isalpha():
            letters.append(lowered)
        else:
            flush()
            words.append(lowered)
    flush()
    return words


def extract_answer(text):
    words = extract_english_words(text)
    return words[-1] if words else ""


def _compact(text):
    normalized = unicodedata.normalize("NFKC", text or "").lower()
    return "".join(ch for ch in normalized if ch not in _PUNCT)


def _core(compact):
    changed = True
    while changed and compact:
        changed = False
        for prefix in _PREFIXES:
            if compact.startswith(prefix) and len(compact) > len(prefix):
                compact = compact[len(prefix):]
                changed = True
                break
        while compact and compact[-1] in _TRAIL:
            compact = compact[:-1]
            changed = True
    return compact


def _match_phrase(compact, phrases):
    core = _core(compact)
    if core in phrases:
        return True
    for extra in ("好吗", "一下", "好"):
        if core.endswith(extra) and core[: -len(extra)] in phrases:
            return True
    return False


def _is_start_command(compact):
    if compact in {"听写开始", "开始拼写"}:
        return True
    if "开始听写" not in compact:
        return False
    rest = _core(compact.replace("开始听写", "", 1))
    return rest in {"", "我们", "现在", "想", "要", "我"}


def _is_clearly_not_dictation(compact):
    """明确在聊别的（天气、歌曲、告别）。拿不准的不要进这里。"""
    if not compact or "听写" in compact or len(compact) > 24:
        return False
    return any(keyword in compact for keyword in _PASS_KEYWORDS)


def utterance_text(text):
    """说话人 JSON 只取 content，其它文本原样返回。"""
    raw = (text or "").strip()
    if raw.startswith("{") and raw.endswith("}"):
        try:
            data = json.loads(raw)
        except json.JSONDecodeError:
            return raw
        if isinstance(data, dict) and data.get("content"):
            return str(data["content"]).strip()
    return raw


def route_utterance(text, session_active):
    """会话活跃时优先走状态机。只有明确不是听写内容才交给大模型。"""
    raw = utterance_text(text)
    compact = _compact(raw)
    if not compact:
        return Route("hold" if session_active else "passthrough")
    if _is_start_command(compact):
        return Route("start")
    if _match_phrase(compact, _END_PHRASES):
        return Route("end" if session_active else "idle_end")
    if not session_active:
        return Route("passthrough")
    if _match_phrase(compact, _REPEAT_PHRASES):
        return Route("repeat")
    if _match_phrase(compact, _CONTINUE_PHRASES):
        return Route("continue")
    answer = extract_answer(raw)
    if answer:
        return Route("answer", answer)
    if _is_clearly_not_dictation(compact):
        return Route("passthrough")
    return Route("hold")


def get_device_id(conn):
    """设备归属：连接上的 device_id，其次 header，最后 unknown-device。"""
    device_id = getattr(conn, "device_id", None)
    if device_id:
        return str(device_id)
    headers = getattr(conn, "headers", None) or {}
    try:
        found = headers.get("device-id") or headers.get("client-id")
    except Exception:
        found = None
    return str(found) if found else "unknown-device"


def score_sentence(correct_count, total):
    return f"听写结束。答对 {correct_count} 个，共 {total} 个。"


def write_process_log(log_dir, record):
    """追加一条 JSONL。失败只记警告，不打断听写。"""
    directory = log_dir or "data/dictation_logs"
    if not os.path.isabs(directory):
        directory = os.path.join(get_project_dir(), directory)
    day = datetime.now().strftime("%Y-%m-%d")
    path = os.path.join(directory, f"{day}.jsonl")
    try:
        os.makedirs(directory, exist_ok=True)
        with open(path, "a", encoding="utf-8") as f:
            f.write(json.dumps(record, ensure_ascii=False) + "\n")
    except Exception as e:
        logger.bind(tag=TAG).warning(f"写听写过程日志失败: {e}")
    return path


def log_idle_stop(conn):
    """没有进行中的听写时又说了结束。留下记录，但不写成一轮听写的结束。"""
    cfg = {}
    config = getattr(conn, "config", None) or {}
    if isinstance(config, dict):
        cfg = config.get("dictation") or {}
    record = {
        "ts": datetime.now().isoformat(timespec="milliseconds"),
        "session": "",
        "device": get_device_id(conn),
        "event": "idle_stop",
        "word_index": None,
        "asr": utterance_text(getattr(conn, "_dictation_last_text", "")),
    }
    write_process_log(cfg.get("log_dir", "data/dictation_logs"), record)
    DictationSync(cfg, record["device"], "").publish(record)


class WordListProvider:
    """单词表提供者接口：实现只需返回 [{"word": "apple", "zh": "苹果"}, ...]"""

    def load(self):
        raise NotImplementedError


class LocalWordListProvider(WordListProvider):
    """从本地 JSON 文件读取单词表（支持 [{"word","zh"}] 或 {"words":[...]} 两种格式）"""

    def __init__(self, path):
        self.path = path

    def load(self):
        path = self.path
        if not os.path.isabs(path):
            path = os.path.join(get_project_dir(), path)
        if not os.path.exists(path):
            raise DictationError(f"单词表文件不存在: {path}")
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        words = data.get("words", data) if isinstance(data, dict) else data
        if not isinstance(words, list) or not words:
            raise DictationError(f"单词表为空: {path}")
        result = []
        for w in words:
            if isinstance(w, dict):
                result.append({"word": str(w.get("word", "")).strip(),
                               "zh": str(w.get("zh", w.get("word", ""))).strip()})
            else:
                result.append({"word": str(w).strip(), "zh": str(w).strip()})
        if not any(item["word"] for item in result):
            raise DictationError(f"单词表没有有效单词: {path}")
        return result


class ApiWordListProvider(WordListProvider):
    """预留：从团队后端接口拉取单词表（方案二，落地时实现）。

    接口约定：GET {url} 返回 {"words": [{"word": "...", "zh": "..."}, ...]}
    """

    def __init__(self, url):
        self.url = url

    def load(self):
        raise DictationError(
            "单词表来源配置为 api，但 ApiWordListProvider 尚未实现。"
            "请先把 dictation.word_list_source 改回 local，或联系开发同学落地后端接口。"
        )


def get_word_list_provider(cfg):
    """按配置创建单词表提供者"""
    source = (cfg or {}).get("word_list_source", "local")
    if source == "api":
        return ApiWordListProvider((cfg or {}).get("api_url", ""))
    return LocalWordListProvider((cfg or {}).get("word_list_path", "data/wordlist.json"))


class DictationSession:
    """单个听写会话：管理进度、尝试次数、统计，并写过程日志"""

    def __init__(self, words, cfg, device_id=""):
        self.session_id = uuid.uuid4().hex[:8]
        self.words = words
        self.max_attempts = max(1, int((cfg or {}).get("max_attempts", 2)))
        self.log_dir = (cfg or {}).get("log_dir", "data/dictation_logs")
        if not os.path.isabs(self.log_dir):
            self.log_dir = os.path.join(get_project_dir(), self.log_dir)
        self.device_id = device_id or ""
        self.index = 0          # 当前单词下标（0-based），只在答对或公布答案后前进
        self.attempt = 0        # 当前单词已尝试次数
        self.correct_count = 0
        self.wrong_count = 0
        self.active = True
        self.phase = "dictation"
        self.remedial_items = []
        self.remedial_index = 0
        self.remedial_correct = 0
        self.remedial_wrong = 0
        self.last_played_ts = None  # 上次报词时间，用于计算作答时延
        self._backend = DictationSync(cfg, self.device_id, self.session_id)
        self._ensure_log_dir()

    # ---------- 日志 ----------
    def _ensure_log_dir(self):
        os.makedirs(self.log_dir, exist_ok=True)

    def _log(self, event, **extra):
        record = {
            "ts": datetime.now().isoformat(timespec="milliseconds"),
            "session": self.session_id,
            "device": self.device_id,
            "event": event,
            "word_index": self.remedial_index if self.phase == "remedial" else self.index,
        }
        if self.phase == "remedial":
            record["phase"] = "remedial"
        record.update(extra)
        write_process_log(self.log_dir, record)
        self._backend.publish(record)

    # ---------- 流程 ----------
    def current(self):
        return self.words[self.index] if 0 <= self.index < len(self.words) else None

    def play_current(self):
        """播报当前单词（报中文意思，孩子说英文），返回给 TTS 的文本"""
        w = self.current()
        if w is None:
            return "听写已经全部完成啦"
        self.attempt = 0
        self.last_played_ts = time.time()
        self._log("word_played", word=w["word"], zh=w["zh"])
        return f"第 {self.index + 1} 个单词：{w['zh']}"

    def check(self, answer, asr=None):
        """判断孩子答案。先抽出英文单词，再和当前题精确比对。

        返回 (correct, response_text, near_miss)。没有英文单词时不计入尝试次数。
        """
        w = self.current()
        if w is None or not self.active:
            return False, "听写还没有开始，请先说：开始听写", 0.0

        raw = answer if asr is None else asr
        extracted = extract_answer(answer if answer else raw)
        if not extracted:
            self.hold(raw)
            return False, HOLD_TEXT, 0.0

        self.attempt += 1
        latency = None
        if self.last_played_ts:
            latency = round(time.time() - self.last_played_ts, 2)

        target = extract_answer(w["word"]) or "".join(
            ch for ch in w["word"].lower() if ch.isalnum()
        )
        near = round(difflib.SequenceMatcher(None, extracted, target).ratio(), 2)
        correct = bool(extracted and extracted == target)
        fields = {
            "word": w["word"],
            "zh": w["zh"],
            "answer": extracted,
            "asr": raw or "",
            "correct": correct,
            "attempt": self.attempt,
            "near_miss": near,
            "latency": latency,
        }

        if correct:
            self.correct_count += 1
            self._log("answer", **fields)
            self._advance()
            if self.index >= len(self.words):
                return True, self.finish(), near
            return True, f"答对啦！{self.play_current()}", near

        self.wrong_count += 1
        self._log("answer", **fields)
        if self.attempt < self.max_attempts:
            # 答错再报当前题，索引不动
            self.last_played_ts = time.time()
            return False, f"不对哦，再听一遍：{w['zh']}", near
        # 两次都错：公布答案，进下一个
        self._log("reveal", word=w["word"], zh=w["zh"], answer=extracted,
                  asr=raw or "", attempt=self.attempt, near_miss=near)
        revealed = w["word"]
        self._advance()
        if self.index >= len(self.words):
            return False, f"正确答案是 {revealed}。{self.finish()}", near
        return False, f"正确答案是 {revealed}。{self.play_current()}", near

    def repeat(self):
        """重播当前题，不推进索引。"""
        w = self.current()
        if w is None or not self.active:
            return "听写已经全部完成啦"
        self.last_played_ts = time.time()
        self._log("repeat", word=w["word"], zh=w["zh"])
        return f"再听一遍：{w['zh']}"

    def continue_current(self):
        """「继续听写」回到当前题，不跳到后面的词。"""
        w = self.current()
        if w is None or not self.active:
            return "听写已经全部完成啦"
        self.last_played_ts = time.time()
        self._log("continue", word=w["word"], zh=w["zh"])
        return f"继续听写。第 {self.index + 1} 个单词：{w['zh']}"

    def hold(self, text):
        """边界不清：留在当前题，并留下日志。"""
        w = self.current()
        extra = {"asr": text or ""}
        if w is not None:
            extra["word"] = w["word"]
            extra["zh"] = w["zh"]
        self._log("hold", **extra)
        return HOLD_TEXT

    def handle_route(self, route, raw_text):
        if self.phase == "remedial":
            return self._handle_remedial(route, raw_text)
        if route.kind == "repeat":
            return self.repeat()
        if route.kind == "continue":
            return self.continue_current()
        if route.kind == "end":
            return self.stop()
        if route.kind == "answer":
            _, text, _ = self.check(raw_text)
            return text
        if route.kind == "hold":
            return self.hold(raw_text)
        return HOLD_TEXT

    def stop(self, abandon=False):
        """主动结束。播报分数并写结束事件。

        有错因时接着补练，结束句本身不变，补练接在后面。
        abandon 用于孩子直接新开一轮：只收尾，不再补练。
        """
        if self.phase == "remedial":
            return self._close_remedial("补练结束。")
        w = self.current()
        total = len(self.words)
        extra = {
            "total": total,
            "correct": self.correct_count,
            "wrong": self.wrong_count,
        }
        if w is not None:
            extra["word"] = w["word"]
            extra["zh"] = w["zh"]
        self._log("stop", **extra)
        sentence = score_sentence(self.correct_count, total)
        if abandon:
            self.active = False
            return sentence
        extra_speech = self._start_remedial()
        if extra_speech:
            return sentence + extra_speech
        self.active = False
        return sentence

    def _advance(self):
        self.index += 1

    def finish(self):
        total = len(self.words)
        self._log("summary", total=total,
                  correct=self.correct_count, wrong=self.wrong_count)
        sentence = score_sentence(self.correct_count, total)
        extra_speech = self._start_remedial()
        if extra_speech:
            return sentence + extra_speech
        self.active = False
        return sentence + "要再来一轮吗？"

    def _start_remedial(self):
        plans = build_plans(self._backend.mistakes(), self._backend.fetch_plan)
        if not plans:
            return ""
        self.phase = "remedial"
        self.remedial_items = plans
        self.remedial_index = 0
        self.attempt = 0
        self._backend.begin_remedial_round()
        first = plans[0]
        self._log("remedial_start", total=len(plans), cause=first.get("cause"),
                  strategy=first.get("strategy"), word=first.get("word"), zh=first.get("zh"))
        return f"下面补练 {len(plans)} 个。" + self._play_remedial()

    def _current_plan(self):
        if 0 <= self.remedial_index < len(self.remedial_items):
            return self.remedial_items[self.remedial_index]
        return None

    def _play_remedial(self):
        plan = self._current_plan()
        if plan is None:
            return self._close_remedial("补练结束。要再来一轮吗？")
        self.attempt = 0
        self.last_played_ts = time.time()
        self._log("word_played", word=plan["word"], zh=plan["zh"],
                  cause=plan.get("cause"), strategy=plan.get("strategy"))
        return plan["prompt"]

    def _handle_remedial(self, route, raw_text):
        if route.kind == "end":
            return self._close_remedial("补练结束。")
        if route.kind in {"repeat", "continue"}:
            return self._repeat_remedial()
        if route.kind == "answer":
            return self._answer_remedial(raw_text)
        if route.kind == "hold":
            return self.hold(raw_text)
        return HOLD_TEXT

    def _repeat_remedial(self):
        plan = self._current_plan()
        if plan is None:
            return self._close_remedial("补练结束。")
        self.last_played_ts = time.time()
        self._log("repeat", word=plan["word"], zh=plan["zh"], cause=plan.get("cause"))
        return f"再听一遍：{plan['zh']}"

    def _answer_remedial(self, raw):
        plan = self._current_plan()
        if plan is None:
            return self._close_remedial("补练结束。")
        extracted = extract_answer(raw)
        if not extracted:
            self.hold(raw)
            return HOLD_TEXT
        self.attempt += 1
        latency = None
        if self.last_played_ts:
            latency = round(time.time() - self.last_played_ts, 2)
        target = extract_answer(plan["word"]) or "".join(
            ch for ch in plan["word"].lower() if ch.isalpha()
        )
        near = round(difflib.SequenceMatcher(None, extracted, target).ratio(), 2)
        correct = bool(extracted and extracted == target)
        fields = {
            "word": plan["word"],
            "zh": plan["zh"],
            "answer": extracted,
            "asr": raw or "",
            "correct": correct,
            "attempt": self.attempt,
            "near_miss": near,
            "latency": latency,
            "cause": plan.get("cause"),
            "strategy": plan.get("strategy"),
        }
        if correct:
            self.remedial_correct += 1
            self._log("answer", **fields)
            return self._advance_remedial("答对啦！")
        self.remedial_wrong += 1
        self._log("answer", **fields)
        if self.attempt < self.max_attempts:
            self.last_played_ts = time.time()
            return f"不对哦，再听一遍：{plan['zh']}"
        self._log("reveal", word=plan["word"], zh=plan["zh"], answer=extracted,
                  asr=raw or "", attempt=self.attempt, near_miss=near,
                  cause=plan.get("cause"))
        return self._advance_remedial(f"正确答案是 {plan['word']}。")

    def _advance_remedial(self, prefix):
        self.remedial_index += 1
        self.attempt = 0
        if self.remedial_index >= len(self.remedial_items):
            return prefix + self._close_remedial("补练结束。要再来一轮吗？")
        return prefix + self._play_remedial()

    def _close_remedial(self, speech):
        if self.phase == "closed":
            self.active = False
            return speech
        self._log("remedial_summary", total=len(self.remedial_items),
                  correct=self.remedial_correct, wrong=self.remedial_wrong)
        self.phase = "closed"
        self.active = False
        return speech
