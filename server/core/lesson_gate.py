"""把按课听写接到设备上。

网页先在后端建好任务。设备连着时每隔几秒主动领；
孩子说「开始听写」时也优先领这个任务，没有才走原来的本地词表。
这里不读取、也不打开 dictation.enabled。
"""
import asyncio
import threading
import uuid

from config.logger import setup_logging
from core.lesson_client import LessonClient, LessonClientError
from core.lesson_player import LessonPlayer

TAG = __name__
logger = setup_logging()
_lock = threading.Lock()


def claim_lesson_on_start(conn):
    """有待开始或进行中的按课任务时返回开场白，否则返回 None。"""
    try:
        return _claim(conn)
    except LessonClientError as exc:
        logger.bind(tag=TAG).warning(f"按课听写没领到: {exc}")
        return None


def handle_lesson_asr(conn, text):
    """进行中的按课任务消化这句话。没有任务时返回 None。"""
    player = getattr(conn, "_lesson_player", None)
    if player is None or not getattr(player, "active", False):
        if player is not None:
            conn._lesson_player = None
        return None
    result = player.on_utterance(text)
    if result is None:
        return None
    client = getattr(conn, "_lesson_client", None)
    if result.kind == "answer":
        return _grade(conn, player, client, text)
    if result.kind == "command" and client is not None:
        event = {"pause": "paused", "resume": "resumed", "repeat": "repeated", "finish": "finished"}.get(result.command)
        if event:
            _safe_progress(client, player, event)
        if not player.active:
            conn._lesson_player = None
        return result.speech
    return result.speech


async def poll_lesson_task(conn):
    """设备空闲时主动领任务并开口。已经在听写里就不要打断。"""
    if _dictation_active(conn):
        return
    player = getattr(conn, "_lesson_player", None)
    if player is not None and getattr(player, "active", False):
        return
    try:
        speech = await asyncio.to_thread(_claim, conn)
    except LessonClientError as exc:
        logger.bind(tag=TAG).info(f"按课听写暂无任务: {exc}")
        return
    if not speech:
        return
    await _speak(conn, speech)


def _claim(conn):
    with _lock:
        player = getattr(conn, "_lesson_player", None)
        if player is not None and getattr(player, "active", False):
            return None
        if _dictation_active(conn):
            return None
        client = LessonClient.from_conn(conn)
        if client is None:
            return None
        task = client.next_task()
        if not task:
            return None
        if task.get("status") == "FINISHED":
            if (task.get("command") or "").upper() == "FINISH":
                client.progress(task.get("taskId"), "finished", task.get("currentIndex") or 0)
            return None
        if task.get("status") == "PENDING":
            task = client.claim(task.get("taskId"))
        player = LessonPlayer.from_task(task)
        conn._lesson_player = player
        conn._lesson_client = client
        speech = player.start()
        _schedule_drive(conn)
        return speech


def _grade(conn, player, client, text):
    if client is None:
        return "这题先记下，等一下再说。"
    try:
        item = client.submit_answer(player.task_id, text)
    except LessonClientError as exc:
        logger.bind(tag=TAG).warning(f"按课作答没有写入: {exc}")
        return "这题没记上，请再说一遍。"
    speech = player.accept_grade(bool(item.get("correct")))
    if player.moved:
        event = "finished" if not player.active else "word_played"
        _safe_progress(client, player, event)
    if not player.active:
        conn._lesson_player = None
    return speech


def _safe_progress(client, player, event):
    try:
        client.progress(player.task_id, event, player.index)
    except LessonClientError as exc:
        logger.bind(tag=TAG).warning(f"按课进度没有写入: {exc}")


def _dictation_active(conn):
    session = getattr(conn, "_dictation_session", None)
    return session is not None and getattr(session, "active", False)


def _schedule_drive(conn):
    loop = getattr(conn, "loop", None)
    if loop is None or not loop.is_running():
        return
    existing = getattr(conn, "_lesson_drive", None)
    if existing is not None and not existing.done():
        return
    conn._lesson_drive = asyncio.run_coroutine_threadsafe(_drive(conn), loop)


async def _drive(conn):
    """念完当前词后继续往后念。语音作答时停在这一词，等孩子说。"""
    player = getattr(conn, "_lesson_player", None)
    client = getattr(conn, "_lesson_client", None)
    if player is None or client is None:
        return
    _safe_progress(client, player, "word_played")
    while player.active and not conn.stop_event.is_set():
        await asyncio.sleep(1.1)
        if not player.active or conn.stop_event.is_set():
            return
        try:
            remote = await asyncio.to_thread(client.next_task)
        except LessonClientError:
            remote = None
        command = ((remote or {}).get("command") or "").lower()
        if command == "pause":
            speech = player.apply_command("pause")
            await _speak(conn, speech)
            _safe_progress(client, player, "paused")
            continue
        if command == "repeat":
            speech = player.apply_command("repeat")
            await _speak(conn, speech)
            _safe_progress(client, player, "repeated")
            continue
        if command == "finish":
            speech = player.apply_command("finish")
            await _speak(conn, speech)
            _safe_progress(client, player, "finished")
            conn._lesson_player = None
            return
        if command == "resume" and player.phase == "paused":
            speech = player.apply_command("resume")
            await _speak(conn, speech)
            _safe_progress(client, player, "resumed")
            continue
        if player.phase == "paused":
            continue
        if player.mode != "READ_ONLY":
            continue
        speech = player.advance()
        await _speak(conn, speech)
        event = "finished" if not player.active else "word_played"
        _safe_progress(client, player, event)
    if not player.active:
        conn._lesson_player = None


async def _speak(conn, speech):
    if not speech:
        return
    conn.sentence_id = uuid.uuid4().hex
    conn.client_abort = False
    tts = getattr(conn, "tts", None)
    if tts is None:
        logger.bind(tag=TAG).info(f"按课听写待播报（语音合成还没准备好）: {speech}")
        return
    try:
        from core.handle.sendAudioHandle import send_stt_message

        await send_stt_message(conn, "按课听写")
    except Exception as exc:
        logger.bind(tag=TAG).warning(f"按课听写回传文本失败: {exc}")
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
        logger.bind(tag=TAG).error(f"按课听写播报失败: {exc}")
