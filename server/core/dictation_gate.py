"""把现行听写状态机接到识别文本上。

听写会话活跃时，先匹配答案、重听、继续、结束。
只有明确不是听写的话才返回 False，交给后面的大模型。
报词文本会播放，但不会把词表或当前题目写进大模型的对话历史。
状态机里的后端同步是同步 HTTP。这里把它放到线程里，避免堵住事件循环。

这里不读取、也不打开方案 B 的 dictation.enabled。
"""
import asyncio
import uuid

from config.logger import setup_logging
from core.dictation import (
    LLM_PROGRESS_NOTE,
    NO_SESSION_TEXT,
    log_idle_stop,
    route_utterance,
    utterance_text,
)
from plugins_func.functions.dictation import begin_session

TAG = __name__
logger = setup_logging()


def apply_dictation_asr(conn, text):
    """返回 (handled, speech)。handled 为 False 时调用方继续走大模型。"""
    heard = utterance_text(text)
    conn._dictation_last_text = heard
    lesson_speech = _lesson_speech(conn, heard)
    if lesson_speech is not None:
        return True, lesson_speech
    session = getattr(conn, "_dictation_session", None)
    active = session is not None and getattr(session, "active", False)
    if session is not None and not active:
        conn._dictation_session = None
        session = None
    route = route_utterance(heard, session_active=active)
    if route.kind == "passthrough":
        return False, None
    if route.kind == "start":
        started = _lesson_start(conn)
        if started:
            return True, started
        return True, begin_session(conn)
    if route.kind == "idle_end":
        log_idle_stop(conn)
        return True, NO_SESSION_TEXT
    if session is None:
        return False, None
    speech = session.handle_route(route, heard)
    if not session.active:
        conn._dictation_session = None
    return True, speech


def remember_dictation_turn(conn):
    """对话历史只留占位，避免模型看见当前题目后自己往下报词。"""
    dialogue = getattr(conn, "dialogue", None)
    if dialogue is None:
        return
    from core.utils.dialogue import Message

    dialogue.put(Message(role="user", content="（听写作答）"))
    dialogue.put(Message(role="assistant", content=LLM_PROGRESS_NOTE))


def _lesson_speech(conn, heard):
    """按课任务进行中时，先交给按课状态机。没有任务时返回 None。"""
    try:
        from core.lesson_gate import handle_lesson_asr

        return handle_lesson_asr(conn, heard)
    except Exception as exc:
        logger.bind(tag=TAG).error(f"按课听写接话失败: {exc}")
        player = getattr(conn, "_lesson_player", None)
        if player is not None and getattr(player, "active", False):
            return "听写功能暂时出了点问题，请稍后再试"
        return None


def _lesson_start(conn):
    """孩子说开始听写时，优先领网页上待开始的按课任务。"""
    try:
        from core.lesson_gate import claim_lesson_on_start

        return claim_lesson_on_start(conn)
    except Exception as exc:
        logger.bind(tag=TAG).warning(f"按课听写没有领到，改走原来的词表: {exc}")
        return None


async def handle_dictation_gate(conn, text) -> bool:
    try:
        handled, speech = await asyncio.to_thread(apply_dictation_asr, conn, text)
    except Exception as exc:
        logger.bind(tag=TAG).error(f"听写状态机出错: {exc}")
        remember_dictation_turn(conn)
        await _speak(conn, utterance_text(text), "听写功能暂时出了点问题，请稍后再试")
        return True
    if not handled:
        return False
    remember_dictation_turn(conn)
    await _speak(conn, utterance_text(text), speech or "")
    return True


async def _speak(conn, heard, speech):
    conn.sentence_id = uuid.uuid4().hex
    conn.client_abort = False
    try:
        from core.handle.sendAudioHandle import send_stt_message

        await send_stt_message(conn, heard)
    except Exception as exc:
        logger.bind(tag=TAG).warning(f"听写回传识别文本失败: {exc}")
    tts = getattr(conn, "tts", None)
    if tts is None:
        logger.bind(tag=TAG).error("听写要播报，但语音合成还没准备好")
        return
    try:
        from core.providers.tts.dto.dto import ContentType, SentenceType, TTSMessageDTO

        tts.store_tts_text(conn.sentence_id, speech)
        tts.tts_text_queue.put(
            TTSMessageDTO(
                sentence_id=conn.sentence_id,
                sentence_type=SentenceType.FIRST,
                content_type=ContentType.ACTION,
            )
        )
        tts.tts_one_sentence(conn, ContentType.TEXT, content_detail=speech)
        tts.tts_text_queue.put(
            TTSMessageDTO(
                sentence_id=conn.sentence_id,
                sentence_type=SentenceType.LAST,
                content_type=ContentType.ACTION,
            )
        )
    except Exception as exc:
        logger.bind(tag=TAG).error(f"听写播报失败: {exc}")
