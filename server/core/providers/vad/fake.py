"""模拟语音活动检测。不加载 Silero，也不读麦克风。

只在模拟联调把 selected_module.VAD 指到 FakeVAD 时使用。
真机配置不要选它。
"""
from core.providers.vad.base import VADProviderBase


class VADProvider(VADProviderBase):
    def __init__(self, config):
        self.config = config or {}

    def is_vad(self, conn, data) -> bool:
        return False
