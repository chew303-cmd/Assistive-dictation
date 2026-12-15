"""模拟语音合成。不访问 EdgeTTS 或其他云端。

把要说的字直接放进播放队列，客户端仍能在 tts 的 sentence_start 里看到字幕。
不生成音频。只在模拟联调把 selected_module.TTS 指到 FakeTTS 时使用。
"""
from core.providers.tts.base import TTSProviderBase
from core.providers.tts.dto.dto import SentenceType


class TTSProvider(TTSProviderBase):
    def __init__(self, config, delete_audio_file):
        super().__init__(config, delete_audio_file)

    async def text_to_speak(self, text, output_file):
        return None

    def to_tts_stream(self, text, opus_handler=None):
        if not text:
            return None
        self.tts_audio_queue.put(
            (SentenceType.FIRST, None, text, getattr(self, "current_sentence_id", None))
        )
        return None
