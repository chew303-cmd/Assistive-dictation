"""模拟：网页发起语文六上某一课，设备把词念完，网页能看到进度。

不打开 dictation.enabled，也不走 server/core/device_dictation。
用法（后端已经起来，令牌和演示账号密码与后端一致）：

    python scripts/lesson_dictation_round.py
    python scripts/lesson_dictation_round.py --title 草原
"""
import argparse
import json
import os
import sys
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "server"))

from core.lesson_player import LessonPlayer  # noqa: E402


def main():
    parser = argparse.ArgumentParser(description="模拟按课听写：网页发起，设备念词，网页看进度")
    parser.add_argument("--title", default="草原")
    parser.add_argument("--base-url", default=os.environ.get("ASSISTIVE_BACKEND_URL", "http://127.0.0.1:8081"))
    parser.add_argument("--token", default=os.environ.get("ASSISTIVE_DEVICE_TOKEN", "test-device-token"))
    parser.add_argument("--username", default=os.environ.get("ASSISTIVE_DEVICE_USERNAME", "device-demo"))
    parser.add_argument("--password", default=os.environ.get("ASSISTIVE_DEVICE_USER_PASSWORD", "test-device-pass"))
    parser.add_argument("--device-id", default="sim-lesson-device")
    args = parser.parse_args()
    base = args.base_url.rstrip("/")

    jwt = request(base, "POST", "/auth/login", {"username": args.username, "password": args.password})["token"]
    auth = {"Authorization": "Bearer " + jwt}
    request(base, "DELETE", "/api/account/device", None, auth)
    request(base, "PUT", "/api/account/device", {"deviceId": args.device_id}, auth)

    tree = request(base, "GET", "/api/textbooks/tree", None, auth)
    lesson_id = find_lesson(tree, args.title)
    if lesson_id is None:
        raise SystemExit(f"教材里没有「{args.title}」")
    detail = request(base, "GET", f"/api/textbooks/lessons/{lesson_id}", None, auth)
    if not detail["words"]:
        raise SystemExit(f"「{args.title}」没有词语，换一课")
    if detail["verified"]:
        print("这一课已经核对过")
    else:
        print("这一课标记为待核对")

    task = request(base, "POST", "/api/lesson-tasks", {"lessonId": lesson_id}, auth)
    print(f"网页已发起 {task['textbookLabel']}，状态 {task['status']}，共 {task['wordCount']} 个词")
    if task["listensForAnswer"]:
        raise SystemExit("语文不应该听语音作答")

    device_headers = {"X-Device-Token": args.token}
    claimed = request(base, "POST", f"/api/device/lesson-tasks/{task['taskId']}/claim",
                      {"deviceId": args.device_id}, device_headers)
    player = LessonPlayer.from_task(claimed)
    print("设备：" + player.start())
    report(base, args, player, "word_played")
    seen = snapshot(base, task["taskId"], auth)
    if seen["playedCount"] < 1:
        raise SystemExit("网页没有看到第一个词的进度")
    print(f"网页看到进度 {seen['playedCount']}/{seen['wordCount']}，当前「{current_word(seen)}」")

    while player.active:
        speech = player.advance()
        print("设备：" + speech)
        report(base, args, player, "finished" if not player.active else "word_played")

    final = snapshot(base, task["taskId"], auth)
    print(f"网页最终进度 {final['playedCount']}/{final['wordCount']}，状态 {final['status']}，批改单 {final['gradingStatus']}")
    if final["playedCount"] != final["wordCount"] or final["status"] != "FINISHED":
        raise SystemExit("网页进度和设备念完的结果不一致")
    if final["gradingStatus"] != "AWAITING_PHOTO":
        raise SystemExit("没有留下待拍照的词语清单")
    if "拍照上传" not in speech:
        raise SystemExit("念完没有提示拍照上传")
    print("模拟设备这一轮念完了，网页进度对齐。")


def report(base, args, player, event):
    request(
        base,
        "POST",
        f"/api/device/lesson-tasks/{player.task_id}/progress",
        {"deviceId": args.device_id, "event": event, "index": player.index},
        {"X-Device-Token": args.token},
    )


def snapshot(base, task_id, auth):
    return request(base, "GET", f"/api/lesson-tasks/{task_id}", None, auth)


def current_word(task):
    for word in task.get("words") or []:
        if word.get("current"):
            return word.get("word")
    return task["words"][0]["word"] if task.get("words") else ""


def find_lesson(subjects, title):
    for subject in subjects:
        if subject.get("code") != "yuwen":
            continue
        for edition in subject.get("editions") or []:
            for volume in edition.get("volumes") or []:
                for lesson in volume.get("lessons") or []:
                    if lesson.get("title") == title:
                        return lesson.get("id")
    return None


def request(base, method, path, body, headers=None):
    payload = None if body is None else json.dumps(body).encode("utf-8")
    req = urllib.request.Request(
        base + path,
        data=payload,
        method=method,
        headers={"Content-Type": "application/json", "Accept": "application/json", **(headers or {})},
    )
    try:
        with urllib.request.urlopen(req, timeout=10) as response:
            parsed = json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")
        raise SystemExit(f"{method} {path} -> {exc.code} {detail}") from exc
    if parsed.get("code") != 200:
        raise SystemExit(f"{method} {path} -> {parsed}")
    return parsed.get("data")


if __name__ == "__main__":
    main()
