"""模拟大模型。不访问 DeepSeek 或其他云端。

听写状态机接住的话不会进到这里。
只有明确交给闲聊的话才会调用，并固定回一句标记，方便确认没有被拿去报词。
把调用次数追加到环境变量 ASSISTIVE_FAKE_LLM_LOG 指向的文件。
只在模拟联调把 selected_module.LLM 指到 FakeLLM 时使用。
"""
import os

from core.providers.llm.base import LLMProviderBase

MARKER = "模拟大模型收到闲聊。"


class LLMProvider(LLMProviderBase):
    def __init__(self, config):
        self.config = config or {}

    def _note(self):
        path = (os.environ.get("ASSISTIVE_FAKE_LLM_LOG") or "").strip()
        if not path:
            return
        with open(path, "a", encoding="utf-8") as handle:
            handle.write("call\n")

    def response(self, session_id, dialogue, **kwargs):
        self._note()
        yield MARKER

    def response_with_functions(self, session_id, dialogue, functions=None):
        self._note()
        yield MARKER, None
