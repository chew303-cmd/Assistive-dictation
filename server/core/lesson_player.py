"""按课听写的播报状态机。

语文和「只念不答」只念词，不把孩子的话当成答案。
英语语音作答的对错以调用方从后端拿回的结果为准，这里只决定下一句怎么说。
"""
import unicodedata

READ_ONLY = "READ_ONLY"
VOICE = "VOICE"
_PUNCT = set(" \t\r\n，。！？、,.!?;；:：~～\"'“”‘’（）()[]【】…·-—_")
_TRAIL = set("呀啊吧呢嘛哦喔")
_COMMANDS = {
    "finish": ("结束听写", "停止听写", "退出听写", "不听写了", "听写结束", "不听了", "不写了", "结束"),
    "repeat": ("再念一遍", "再读一遍", "再听一遍", "再说一遍", "再报一遍", "重听一遍", "没听清", "重听", "重复"),
    "pause": ("暂停一下", "先停一下", "暂停", "先停"),
    "resume": ("继续听写", "接着听写", "继续", "接着"),
}


class LessonUtterance:
    def __init__(self, kind, speech="", command=""):
        self.kind = kind
        self.speech = speech
        self.command = command


class LessonPlayer:
    def __init__(self, words, mode, subject, title, task_id=None, max_attempts=2):
        self.words = list(words or [])
        self.mode = mode or READ_ONLY
        self.subject = subject or ""
        self.title = title or "这一课"
        self.task_id = task_id
        self.max_attempts = max_attempts
        self.index = 0
        self.attempt = 0
        self.correct_count = 0
        self.active = False
        self.phase = "idle"
        self.moved = False

    @classmethod
    def from_task(cls, task):
        words = []
        for item in task.get("words") or []:
            words.append({"word": item.get("word") or "", "meaning": item.get("meaning") or ""})
        return cls(
            words,
            task.get("mode") or READ_ONLY,
            task.get("subjectCode") or "",
            _title_from_label(task.get("textbookLabel") or ""),
            task_id=task.get("taskId"),
        )

    @property
    def listens_for_answer(self):
        return self.active and self.mode == VOICE and self.phase == "waiting"

    def start(self):
        if not self.words:
            self.active = False
            self.phase = "done"
            return "这一课没有词语。"
        self.active = True
        self.index = 0
        self.attempt = 0
        self.phase = "waiting" if self.mode == VOICE else "speaking"
        ready = "请准备好纸和笔。" if self.mode == READ_ONLY else ""
        return f"好，开始听写。这一课是{self.title}。{ready}" + self._line(False)

    def on_utterance(self, text):
        if not self.active:
            return None
        command = _command(text)
        if command == "start":
            return LessonUtterance("ignore", "听写已经开始了。")
        if self.phase == "paused" and command != "resume":
            if command:
                return self._apply(command)
            return LessonUtterance("ignore", "先停着。要继续可以说：继续。")
        if command:
            return self._apply(command)
        if not self.listens_for_answer:
            return LessonUtterance("ignore", "请在纸上写。要重听可以说：再念一遍。")
        if not _letters(text):
            return LessonUtterance("ignore", "请回答单词，或者说结束。")
        return LessonUtterance("answer", "")

    def apply_command(self, command):
        result = self._apply(command)
        return result.speech

    def accept_grade(self, correct):
        """后端已经判完。答对或用完机会才进入下一个词。"""
        self.moved = False
        item = self._current()
        if correct:
            self.correct_count += 1
            self.attempt = 0
            return "答对啦！" + self.advance()
        self.attempt += 1
        if self.attempt < self.max_attempts:
            return "不对哦，再听一遍：" + self._spoken(item)
        revealed = item.get("word") or ""
        return f"正确答案是 {revealed}。" + self.advance()

    def advance(self):
        self.moved = True
        self.attempt = 0
        if self.index + 1 >= len(self.words):
            return self._finish()
        self.index += 1
        self.phase = "waiting" if self.mode == VOICE else "speaking"
        return self._line(False)

    def _apply(self, command):
        self.moved = False
        if command == "pause":
            self.phase = "paused"
            return LessonUtterance("command", "先停一下。", "pause")
        if command == "resume":
            self.phase = "waiting" if self.mode == VOICE else "speaking"
            return LessonUtterance("command", "继续。" + self._line(False), "resume")
        if command == "repeat":
            if self.phase == "paused":
                self.phase = "waiting" if self.mode == VOICE else "speaking"
            return LessonUtterance("command", self._line(True), "repeat")
        if command == "finish":
            return LessonUtterance("command", self._finish(early=True), "finish")
        return LessonUtterance("ignore", "请在纸上写。要重听可以说：再念一遍。")

    def _finish(self, early=False):
        self.active = False
        self.phase = "done"
        self.moved = True
        if self.mode == READ_ONLY:
            if early:
                return "听写先停在这里。写好后请在网页上拍照上传。"
            return "词语念完了。写好后请在网页上拍照上传。"
        return f"听写结束。答对 {self.correct_count} 个，一共 {len(self.words)} 个。"

    def _line(self, repeat):
        item = self._current()
        spoken = self._spoken(item)
        if self._say_twice():
            head = "再念一遍" if repeat else (
                f"第 {self.index + 1} 个{'词语' if self.subject == 'yuwen' else '单词'}"
            )
            return f"{head}：{spoken}。{spoken}。"
        if repeat:
            return f"再听一遍：{spoken}"
        return f"第 {self.index + 1} 个单词：{spoken}"

    def _spoken(self, item):
        if self.subject == "yuwen":
            return item.get("word") or ""
        return item.get("meaning") or item.get("word") or ""

    def _say_twice(self):
        return self.subject == "yuwen" or self.mode == READ_ONLY

    def _current(self):
        if not self.words:
            return {"word": "", "meaning": ""}
        return self.words[min(self.index, len(self.words) - 1)]


def _title_from_label(label):
    text = (label or "").strip()
    if " · " in text:
        text = text.split(" · ")[-1].strip()
    parts = text.split(" ", 1)
    if len(parts) == 2 and parts[0].isdigit():
        return parts[1]
    return text or "这一课"


def _letters(text):
    return "".join(ch for ch in (text or "").lower() if ch.isalpha())


def _compact(text):
    normalized = unicodedata.normalize("NFKC", text or "").lower()
    return "".join(ch for ch in normalized if ch not in _PUNCT)


def _core(compact):
    while compact and compact[-1] in _TRAIL:
        compact = compact[:-1]
    return compact


def _command(text):
    core = _core(_compact(text))
    if not core:
        return ""
    if "开始听写" in core or core in {"听写开始", "开始拼写"}:
        return "start"
    for name, phrases in _COMMANDS.items():
        if core in phrases:
            return name
        for phrase in phrases:
            if core.endswith(phrase) and len(core) <= len(phrase) + 2:
                return name
    return ""
