"""按课听写状态机：语文只念，不把识别文本当成作答。"""
from core.lesson_player import READ_ONLY, VOICE, LessonPlayer


def _chinese():
    return LessonPlayer(
        [{"word": "绿毯", "meaning": ""}, {"word": "线条", "meaning": ""}],
        READ_ONLY,
        "yuwen",
        "01 草原",
    )


def test_lesson_title_drops_the_numeric_code():
    player = LessonPlayer.from_task({
        "taskId": "9",
        "mode": "READ_ONLY",
        "subjectCode": "yuwen",
        "textbookLabel": "语文 · 人教版（统编版） · 6年级上册 · 01 草原",
        "words": [{"word": "绿毯", "meaning": ""}],
    })
    assert "草原" in player.start()
    assert "01 草原" not in player.start()


def test_retry_list_without_a_lesson_speaks_only_those_words():
    player = LessonPlayer.from_task({
        "taskId": "15",
        "mode": "READ_ONLY",
        "subjectCode": "yuwen",
        "textbookLabel": "语文 · 错词重练",
        "words": [{"word": "线条", "meaning": ""}, {"word": "绿毯", "meaning": ""}],
    })
    spoken = player.start()
    assert "错词重练" in spoken
    assert "线条" in spoken
    assert "绿毯" not in spoken
    assert player.listens_for_answer is False
    nxt = player.advance()
    assert "绿毯" in nxt
    assert "草原" not in spoken


def test_chinese_reads_twice_and_ignores_answers():
    player = _chinese()
    opening = player.start()
    assert "绿毯" in opening
    assert opening.count("绿毯") >= 2
    assert player.listens_for_answer is False

    ignored = player.on_utterance("绿毯")
    assert ignored.kind == "ignore"
    assert player.index == 0
    assert player.active

    heard = player.on_utterance("我写的是线条")
    assert heard.kind == "ignore"
    assert player.index == 0

    nxt = player.advance()
    assert "线条" in nxt
    assert player.index == 1
    closing = player.advance()
    assert "写好后请在网页上拍照上传" in closing
    assert player.active is False


def test_chinese_pause_repeat_and_finish_do_not_score():
    player = _chinese()
    player.start()
    paused = player.on_utterance("暂停")
    assert paused.command == "pause"
    assert player.phase == "paused"
    assert player.index == 0

    still = player.on_utterance("apple")
    assert still.kind == "ignore"
    assert player.index == 0

    repeated = player.apply_command("repeat")
    assert repeated.count("绿毯") >= 2
    assert player.index == 0

    closing = player.apply_command("finish")
    assert "拍照上传" in closing
    assert player.active is False
    assert player.correct_count == 0


def test_english_voice_waits_for_an_answer_and_read_only_does_not():
    voice = LessonPlayer(
        [{"word": "science", "meaning": "科学"}, {"word": "museum", "meaning": "博物馆"}],
        VOICE,
        "english",
        "Unit 1",
    )
    spoken = voice.start()
    assert "科学" in spoken
    assert voice.listens_for_answer is True
    answer = voice.on_utterance("science")
    assert answer.kind == "answer"
    moved = voice.accept_grade(True)
    assert "答对啦" in moved
    assert "博物馆" in moved
    assert voice.index == 1

    quiet = LessonPlayer(
        [{"word": "science", "meaning": "科学"}],
        READ_ONLY,
        "english",
        "Unit 1",
    )
    text = quiet.start()
    assert text.count("科学") >= 2
    assert quiet.listens_for_answer is False
    ignored = quiet.on_utterance("science")
    assert ignored.kind == "ignore"
    assert quiet.index == 0
    done = quiet.advance()
    assert "拍照上传" in done
