"""英语听写工具。

判定、重听、进度全部由服务端 DictationSession 负责。
听写会话活跃时，识别文本会先被 core.dictation_gate 接住，不再交给大模型自由发挥。
本工具仍保留，供「开始听写」和大模型在明确无关的话之后调用。
模型看不到词表，也不能自己报「第几个单词」。

注册为 ToolType.SYSTEM_CTL（code 4），保证执行器会把 conn 传入本函数。
"""
from config.logger import setup_logging
from plugins_func.register import register_function, ToolType, ActionResponse, Action
from core.dictation import (
    DictationSession,
    NO_SESSION_TEXT,
    get_device_id,
    get_word_list_provider,
    log_idle_stop,
)

TAG = __name__
logger = setup_logging()

dictation_function_desc = {
    "type": "function",
    "function": {
        "name": "dictation",
        "description": "英语听写。孩子明确说开始听写、重听当前题、结束，或刚说出要判定的话时才调用。"
                       "你没有词表，也不知道当前题目，禁止自己编造或播报「第几个单词」。"
                       "报词和判定以本工具返回的文本为准，必须原样播出，不要改写。"
                       "answer 里放孩子的原话，不要替他改成你猜的单词。",
        "parameters": {
            "type": "object",
            "properties": {
                "action": {
                    "type": "string",
                    "enum": ["start", "check", "repeat", "stop"],
                    "description": "start 新开一轮听写；check 判断孩子刚才的原话；"
                                   "repeat 重听当前题；stop 结束并报告答对个数",
                },
                "answer": {
                    "type": "string",
                    "description": "check 时填写孩子的原话，不要改写",
                },
            },
            "required": ["action"],
        },
    },
}


def _get_cfg(conn):
    return (getattr(conn, "config", None) or {}).get("dictation", {}) or {}


def _get_session(conn):
    session = getattr(conn, "_dictation_session", None)
    if session is not None and not getattr(session, "active", False):
        conn._dictation_session = None
        return None
    return session


def begin_session(conn):
    """每次开始都新建会话，避免多轮听写共用一个 session。"""
    previous = getattr(conn, "_dictation_session", None)
    if previous is not None and getattr(previous, "active", False):
        previous.stop(abandon=True)
    cfg = _get_cfg(conn)
    words = get_word_list_provider(cfg).load()
    session = DictationSession(words, cfg, device_id=get_device_id(conn))
    conn._dictation_session = session
    logger.bind(tag=TAG).info(
        f"听写会话创建: {session.session_id}, 单词数 {len(words)}"
    )
    return "好，开始听写！" + session.play_current()


@register_function("dictation", dictation_function_desc, ToolType.SYSTEM_CTL)
def dictation(conn, action, answer=None):
    """听写工具入口，返回给 TTS 直接播报的文本"""
    try:
        action = (action or "").strip()
        if action == "start":
            return ActionResponse(
                action=Action.RESPONSE,
                result="听写开始",
                response=begin_session(conn),
            )
        if action == "repeat":
            session = _get_session(conn)
            if session is None:
                return ActionResponse(
                    action=Action.RESPONSE, result="未开始",
                    response="听写还没开始哦，先说：开始听写",
                )
            return ActionResponse(
                action=Action.RESPONSE, result="重听", response=session.repeat()
            )
        if action == "check":
            session = _get_session(conn)
            if session is None:
                return ActionResponse(
                    action=Action.RESPONSE, result="未开始",
                    response="听写还没开始哦，先说：开始听写",
                )
            _, text, _ = session.check(answer or "")
            if not session.active:
                conn._dictation_session = None
            return ActionResponse(
                action=Action.RESPONSE, result="判断完成", response=text
            )
        if action == "stop":
            session = _get_session(conn)
            if session is None:
                conn._dictation_last_text = answer or "结束"
                log_idle_stop(conn)
                return ActionResponse(
                    action=Action.RESPONSE, result="没有进行中的听写",
                    response=NO_SESSION_TEXT,
                )
            text = session.stop()
            conn._dictation_session = None
            return ActionResponse(
                action=Action.RESPONSE, result="结束", response=text
            )
        return ActionResponse(
            action=Action.RESPONSE, result="未知动作",
            response="请回答单词，或者说结束",
        )
    except Exception as e:
        logger.bind(tag=TAG).error(f"听写工具出错: {e}")
        return ActionResponse(
            action=Action.RESPONSE, result="出错",
            response="听写功能暂时出了点问题，请稍后再试",
        )
