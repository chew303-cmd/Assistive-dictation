"""用本机环境变量调一次真实的手写识别，并在本地对照词表打分。

不把密钥写进命令行以外的文件。示例：

    $env:ASSISTIVE_VISION_API_KEY = '你的密钥'
    python scripts/vision_smoke.py --image scripts/samples/yuwen-handwriting.png --words 绿毯,线条,柔美

默认地址是智谱 OpenAI 兼容接口，模型 glm-4v-flash。
这个免费模型官方不收 base64，一次也只收一张图。若接口拒绝，把
ASSISTIVE_VISION_MODEL 换成支持 data URL 的视觉模型即可，不用改代码。
"""
import argparse
import base64
import json
import os
import urllib.error
import urllib.request


def main():
    parser = argparse.ArgumentParser(description="对一张听写照片调一次真实识别")
    parser.add_argument("--image", default="scripts/samples/yuwen-handwriting.png")
    parser.add_argument("--words", default="绿毯,线条,柔美", help="按听写顺序，用逗号分开")
    args = parser.parse_args()
    words = [word.strip() for word in args.words.split(",") if word.strip()]
    if not words:
        raise SystemExit("请提供词表")
    key = os.environ.get("ASSISTIVE_VISION_API_KEY", "").strip()
    if not key:
        raise SystemExit("还没有 ASSISTIVE_VISION_API_KEY。配好后再跑，或在网页上手动批改。")
    base = os.environ.get("ASSISTIVE_VISION_BASE_URL", "https://open.bigmodel.cn/api/paas/v4").rstrip("/")
    model = os.environ.get("ASSISTIVE_VISION_MODEL", "glm-4v-flash").strip()
    url = base if base.endswith("/chat/completions") else base + "/chat/completions"
    content_type = "image/png" if args.image.lower().endswith(".png") else "image/jpeg"
    with open(args.image, "rb") as image:
        encoded = base64.b64encode(image.read()).decode("ascii")
    prompt = (
        "这些照片是同一次听写作业。请只报告你在图上看到的孩子原样写法，不要替孩子改正。\n"
        "看不清或没写的用空字符串。只输出 JSON：{\"writings\":[\"写法1\"]}\n词语：\n"
        + "\n".join(f"{index + 1}. {word}" for index, word in enumerate(words))
    )
    payload = {
        "model": model,
        "temperature": 0,
        "messages": [{
            "role": "user",
            "content": [
                {"type": "image_url", "image_url": {"url": f"data:{content_type};base64,{encoded}"}},
                {"type": "text", "text": prompt},
            ],
        }],
    }
    request = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        method="POST",
        headers={"Authorization": "Bearer " + key, "Content-Type": "application/json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            body = json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")
        raise SystemExit(f"识别接口返回 {exc.code}：{detail[:500]}") from exc
    content = body.get("choices", [{}])[0].get("message", {}).get("content", "")
    print("模型原文：")
    print(content)
    writings = parse_writings(content, len(words))
    correct = 0
    print("\n批改：")
    for expected, recognized in zip(words, writings):
        same = compact(expected) == compact(recognized) and compact(expected) != ""
        correct += int(same)
        print(f"- {expected} 写成 {recognized or '（空）'} {'对' if same else '错'}")
    score = round(1000 * correct / len(words)) / 10
    print(f"\n总分 {score:g} / 100，写对 {correct} / {len(words)}")


def parse_writings(content, count):
    start = content.find("{")
    end = content.rfind("}")
    if start < 0 or end <= start:
        raise SystemExit("识别结果不是规定的 JSON，可以重试或在网页上手动批改。")
    try:
        data = json.loads(content[start:end + 1])
    except json.JSONDecodeError as exc:
        raise SystemExit("识别结果不是规定的 JSON，可以重试或在网页上手动批改。") from exc
    writings = data.get("writings")
    if not isinstance(writings, list):
        raise SystemExit("识别结果里没有 writings。")
    texts = ["" if item is None else str(item).strip() for item in writings]
    texts = (texts + [""] * count)[:count]
    return texts


def compact(text):
    return "".join(ch.lower() for ch in text if not ch.isspace())


if __name__ == "__main__":
    main()
