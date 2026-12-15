"""模拟语音识别。不加载模型，也不访问云端。

设备如果真的送来音频，这里返回空文本。
模拟客户端走 listen/detect 直接交识别后的文字，不会用到这里。
只在模拟联调把 selected_module.ASR 指到 FakeASR 时使用。
"""
from typing import Optional, Tuple

from core.providers.asr.base import ASRProviderBase
from core.providers.asr.dto.dto import InterfaceType


class ASRProvider(ASRProviderBase):
    def __init__(self, config, delete_audio_file):
        super().__init__()
        self.interface_type = InterfaceType.LOCAL
        self.config = config or {}
        self.delete_audio_file = delete_audio_file

    async def speech_to_text(self, opus_data, session_id, artifacts=None) -> Tuple[Optional[str], Optional[str]]:
        return "", None
