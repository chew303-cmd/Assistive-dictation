# 给接手的人和 AI 的说明

这个仓库是儿童无屏英语听写陪练。现在有三套工程，设备固件不在仓库里。

判分只放在 `backend/` 的 `PracticeService`。语音服务负责听和说，不自己判断对错，也不把听写交给大模型。密钥、令牌、数据库密码只放在本机环境变量或被 git 忽略的 `server/data/.config.yaml`，不要写进提交。每个功能里程碑单独开一个 PR。

真机调试交给其他 agent 时，先读 [真机调试交接文档](docs/真机调试交接文档.md)。

## 三套工程

| 目录 | 是什么 | 怎么和别人连 |
| --- | --- | --- |
| `server/` | 小智语音服务（Python）。设备连这里 | WebSocket `8000`，OTA 和文字注入 `8003`。听写时用 HTTP 调后端 |
| `backend/` | 网页和听写的后端（Spring Boot、MySQL） | 端口 `8081`。孩子用登录 JWT；设备用 `X-Device-Token` |
| `frontend/` | 网页（React、Vite） | 开发时把 `/api`、`/auth`、`/user` 代理到 `8081` |

设备跑的是小智官方固件，源码不在本仓库。配网后把自定义 OTA 指到 `http://<电脑IP>:8003/xiaozhi/ota/`，设备会来连 `ws://<电脑IP>:8000/xiaozhi/v1/`。

听写流程：孩子说「开始听写」→ 若网页已经给这台设备发了还没念的按课任务，优先念那一课；否则现行状态机按本地词表播中文意思，并在本机判定对错、决定下一句。判定之后把这一轮同步到后端：新建会话，每次作答交给 `PracticeService` 写入 `practice_item`（来源 `DEVICE`），报词、重听、结束写入 `practice_event`。后端没开、超时或令牌不对时只记日志，本地 JSONL 照常写，播报不变。意图仍是 `function_call`。`dictation.enabled` 保持关闭，那是预留的另一套方案。

按课听写：网页「按课听写」选科目、版本、年级册和课，点开始后后端给当前账号绑定的设备建一条任务。设备连着时每隔几秒来领；孩子说「开始听写」时也会优先领这条任务。语文只念词语（念两遍），不收语音作答，念完提示到网页拍照。英语默认仍走语音拼写，判分、错因和补练还是后端那一套；可以改成只念不答。每一轮同时留下一张 `grading_sheet`（待拍照），给下一轮拍照批改用。词表来源和空课见 `docs/教材词表来源.md`。页面上未核对的词标着「待核对」，核对后可以改词并标成已核对。原来的 6 个单元、37 个词和已有作答记录不动。

## 过程数据

判分仍只在 `PracticeService`。过程信号写在同一题上：`source`（`WEB` 或 `DEVICE`）、`repeat_count`、`pause_ms`、`response_ms`（从播报到作答）、`asr_text`、`elapsed_ms`。网页提交答案时可以带这些可选字段；不带时来源记为 `WEB`。

设备用 `X-Device-Token` 调用。令牌只证明请求来自语音服务，不决定记到哪个孩子。语音服务会带上连接里的设备 ID：小智请求头 `device-id`，记在 `conn.device_id`；没有时再看 `client-id`，再没有就是 `unknown-device`。后端按 `device_binding` 找到绑定的用户，作答、过程事件和补练都记在这个用户下。没有绑定、设备 ID 为空或是 `unknown-device` 时，仍记在 `DeviceUserInitializer` 创建的 `device-demo`（可用 `ASSISTIVE_DEVICE_USERNAME` 改名），听写照常播报。

现行听写同步用：

- `POST /api/device/dictation/sessions`，开一轮，不按网页的三个词一组抽题。正文里的 `deviceId` 用来查找绑定
- `POST /api/device/dictation/sessions/{sessionId}/answers`，正文有 `word`、`zh`、`answer`、`asrText`、`deviceId`，以及可选的 `repeatCount`、`pauseMs`、`responseMs`。对错和错因由 `PracticeService` 写入
- `POST /api/device/dictation/sessions/{sessionId}/finish`，这一轮结束。正文可带 `deviceId`
- `POST /api/device/dictation/remedial-words`，按已经判定的错因挑补练词和一句播报。不会读重听原词，掌握不扎实换同知识点的词，知识点混淆练对比词
- `POST /api/device/dictation/sessions` 可以带 `remedial: true` 和 `sourceSessionId`，补练另开一轮，单元名是「设备补练」
- `POST /api/device/events`，正文 `{ "events": [ { "type": "word_played", "sessionId": "...", "deviceId": "...", ...任意字段 } ] }`。已知字段取出类型、会话和时间，整段 JSON 原样存进 `practice_event.payload`。事件里的 `deviceId`（或 `device`）决定记到哪个用户。一次最多 100 条
- `GET /api/account/device`、`PUT /api/account/device`、`DELETE /api/account/device`：登录后查看、绑定、解绑自己的设备。一台设备同一时间只绑定一个账号，一个账号同时只绑一台。同一用户再次绑定同一台设备保持原样；设备已经绑在别的账号上，或自己还绑着另一台时，拒绝这次绑定

按课听写（登录后）：

- `GET /api/textbooks/tree`：科目、版本、册、课。`GET /api/textbooks/lessons/{id}` 看这一课的词
- `PUT /api/textbooks/lessons/{id}`：改这一课的词，并用 `verified` 标成已核对或仍待核对。`PUT /api/textbooks/volumes/{id}/verified` 标整册
- `POST /api/lesson-tasks`：给当前绑定的设备发一轮。正文 `{ "lessonId": 1, "mode": "VOICE" }`。语文会改成只念。没绑定设备会拒绝。`GET /api/lesson-tasks`、`GET /api/lesson-tasks/current`、`GET /api/lesson-tasks/{id}` 看进度。`POST /api/lesson-tasks/{id}/command` 正文 `{ "action": "pause" }`，还可以 `resume`、`repeat`、`finish`

设备来领（`X-Device-Token`，正文里的 `deviceId` 必须是这轮任务的那台）：

- `GET /api/device/lesson-tasks/next?deviceId=`
- `POST /api/device/lesson-tasks/{id}/claim`
- `POST /api/device/lesson-tasks/{id}/progress`，正文 `{ "deviceId", "event": "word_played", "index": 0 }`。事件还有 `paused`、`resumed`、`repeated`、`finished`
- `POST /api/device/lesson-tasks/{id}/answers`：只有英语语音作答会判分。语文和只念不答会拒绝

单题入口仍留给预留方案，现行同步不走它：

- `POST /api/device/sessions/{sessionId}/items/{itemId}/answer`，正文可加 `repeatCount`、`pauseMs`、`responseMs`

登录后查看：

- `GET /api/vocabulary/catalog`、`POST/PUT/DELETE /api/vocabulary/words`
- `GET/POST/PUT/DELETE /api/knowledge/{code}`
- `GET /api/practice/attempts`、`GET /api/practice/events?sessionKey=`
- `GET /api/practice/report`
- `GET /api/practice/remediation`（按最近错因给出补救推荐。不会自动排多天的课，也不会改词表）
- `GET /api/practice/device-activity`（最近一次设备作答和今天的设备题数，不表示设备在线。今天按北京时间）
- `GET /api/practice/error-model`（错因模型分析。读 `analysis/error-cause-model.json`，返回样本数、数据来源、LightGBM 指标和 SHAP。没有结果文件时是空状态。不参与判分）

已有数据库启动时会补列，并补上 `device_binding` 表，不会清空账号和练习。词表页、知识点页、作答记录、学习报告和工作台上的设备状态读这些接口。错因由 `ErrorDiagnosis` 根据题目的知识点、答案和过程信号得出。词表里已有的单词沿用原来的知识点；对不上的单词记在「未归类」，诊断仍会给出结果。

错因模型分析在 `analysis/`，说明见 `docs/错因模型分析.md`。标签仍是规则诊断的三种错因，只用答错记录。训练脚本把指标和 SHAP 写进 `analysis/error-cause-model.json`，后端只读这个文件。真实错题不够时用标明的模拟数据。模型不改听写、补练和设备绑定。

## 本地启动

需要 JDK 17 或当前已验证过的 21、Maven（可用 `backend/mvnw`）、Python 3.10（本环境 3.12 也能装上依赖）、Node.js 22、MySQL 8 或 MariaDB、ffmpeg。

### 数据库

```sql
CREATE DATABASE IF NOT EXISTS mindlink CHARACTER SET utf8mb4;
```

连接账号要能建表。后端启动时会执行 `schema.sql` 和 `data.sql`（6 个单元、37 个词）。

PowerShell：

```powershell
$env:ASSISTIVE_DB_USER = '你的数据库用户名'
$env:ASSISTIVE_DB_PASSWORD = '你的数据库密码'
$env:ASSISTIVE_JWT_SECRET = '自己设的一长串随机字符'
$env:ASSISTIVE_DEVICE_TOKEN = '自己设的设备服务令牌'
$env:ASSISTIVE_DEVICE_USER_PASSWORD = '演示账号的网页登录密码'
cd backend
.\mvnw.cmd spring-boot:run
```

`ASSISTIVE_DEVICE_TOKEN` 和 `ASSISTIVE_DEVICE_USER_PASSWORD` 不设的话，网页练习仍可用，设备听写接口会拒绝。设了之后，首次启动会创建用户 `device-demo`（可用 `ASSISTIVE_DEVICE_USERNAME` 改名）。已经绑定的设备，用孩子自己的账号登录，就能在作答记录、诊断报告和补救推荐里看到这台设备的听写。还没绑定的设备仍记在 `device-demo` 下。

数据库不在本机 `3306` 时，再设 `ASSISTIVE_DB_URL`。后端端口默认 `8081`，可用 `ASSISTIVE_PORT` 修改。

拍照批改调用视觉模型，用的是 OpenAI 兼容的 `chat/completions` 图片格式。不设密钥时，网页会提示去配置，也可以手动批改。测试把 `ASSISTIVE_VISION_MODE` 设为 `fake`，不访问网络。

```powershell
$env:ASSISTIVE_VISION_BASE_URL = 'https://open.bigmodel.cn/api/paas/v4'
$env:ASSISTIVE_VISION_MODEL = 'glm-4.1v-thinking-flash'
$env:ASSISTIVE_VISION_API_KEY = '你的视觉模型密钥'
```

默认就是上面的智谱地址和 `glm-4.1v-thinking-flash`，超时 90 秒。实测 `glm-4v-flash` 会把错字改成它认为对的词，不适合批改。提示词只告诉模型有几处，不把标准答案发给它，避免它按词表重排。原图写在 `data/grading-photos/`，已忽略，不进 git。自己试一张图：

```powershell
python scripts\vision_smoke.py --image scripts\samples\yuwen-handwriting.png --words 绿毯,线条,柔美
```

### 语音服务

在 `server/` 下：

```powershell
conda create -n xiaozhi-esp32-server python=3.10 -y
conda activate xiaozhi-esp32-server
pip install torch==2.2.2 torchaudio==2.2.2 --index-url https://download.pytorch.org/whl/cpu
pip install -r requirements-minimal.txt
python models\download_models.py
copy data\.config.example.yaml data\.config.yaml
```

然后编辑 `server/data/.config.yaml`（这个文件已被 git 忽略）：

- `server.websocket`：电脑的局域网 IP，例如 `ws://192.168.1.20:8000/xiaozhi/v1/`
- `LLM.openai.api_key`：DeepSeek 密钥。只闲聊时需要。听写判分不需要它
- `dictation.device_token`：和后端 `ASSISTIVE_DEVICE_TOKEN` 写成同一个。示例里只留占位符
- `dictation.backend_url`：后端地址，本机是 `http://127.0.0.1:8081`。这两项也可以用环境变量 `ASSISTIVE_BACKEND_URL`、`ASSISTIVE_DEVICE_TOKEN` 覆盖
- `dictation.enable_text_inject`：只给预留方案用脚本喂文字。现行同步不要打开 `dictation.enabled`

`python models\download_models.py` 会下载语音识别模型，并把 Silero 人声检测模型放到代码要读的路径。服务启动不会自动下载 Silero。

启动：

```powershell
cd server
python app.py
```

日志里出现 `OTA接口是` 和 `Websocket地址是` 就说明起来了。没有 DeepSeek 密钥时会有一条密钥未设置的错误，听写仍然可以测。

### 网页

```powershell
cd frontend
npm ci
npm run dev
```

打开 Vite 给出的地址。登录后打开「设备绑定」，填设备 ID。这个值来自语音服务连接日志里的 `device-id`（也就是 `conn.device_id`）、OTA 日志「OTA请求设备ID」，或听写 JSONL 的 `device` 字段。绑定之后用这个账号查看作答记录。还没绑定的设备仍用 `device-demo` 查看。

### 不接麦克风的初测

现行听写（不打开 `dictation.enabled`）在后端已经起来之后：

```powershell
$env:ASSISTIVE_DEVICE_TOKEN = '和后端相同的令牌'
$env:ASSISTIVE_DEVICE_USER_PASSWORD = '演示账号密码'
$env:ASSISTIVE_BACKEND_URL = 'http://127.0.0.1:8081'
python scripts\sync_dictation_round.py
```

脚本用识别文本走「开始听写、答对、答错、重听、再错、结束」，再查作答记录和学习报告。`--offline` 会把后端指到一个没人听的端口，确认播报和 JSONL 仍在。

补练用 `python scripts/remedial_round.py`。它走一轮包含三类错因的短词表，结束后核对补练播报、作答记录和学习报告。`--offline` 确认后端不可达时听写仍能结束，并且不进入补练。

假的小智客户端连真实后端（不接麦克风，也不打开 `dictation.enabled`）：

```powershell
python scripts\simulate_device_e2e.py
```

脚本自己拉起后端（`SPRING_PROFILES_ACTIVE=local`）和语音服务。语音服务改用假的语音活动检测、识别、合成和大模型，客户端按小智协议发 `listen/detect` 文本。覆盖：开始听写、答对、三种错因、重听、含糊话和闲聊不交给大模型报词、结束后补练、绑定到测试孩子再解绑回 `device-demo`，以及作答记录、诊断报告、补救推荐、`/api/practice/error-model`。数据库要先能连上。令牌仍用环境变量，默认和后端测试同一套。8000 上如果已经有语音服务，脚本会停下来，避免连到还在用云端语音的进程。真机还要听的步骤在 `docs/真机验证清单.md`。

按课听写用 `python scripts/lesson_dictation_round.py`。它登录演示账号，绑定一台模拟设备，从网页接口发起语文六上「草原」，再按设备接口把词念完，并核对网页上的进度。`--title` 可以换成本册里另一课有词的课文。

预留方案仍用 `enable_text_inject` 为 `true` 时的 `python scripts\e2e_dictation.py`。现行同步不要靠那个脚本。

## 测试

后端（要有真实的 MySQL 或 MariaDB，库可以是空的 `mindlink`）：

```powershell
$env:ASSISTIVE_DB_USER = 'mindlink'
$env:ASSISTIVE_DB_PASSWORD = 'mindlink'
$env:ASSISTIVE_JWT_SECRET = 'test-jwt-secret-for-mindlink-device-practice'
$env:ASSISTIVE_DEVICE_TOKEN = 'test-device-token'
$env:ASSISTIVE_DEVICE_USER_PASSWORD = 'test-device-pass'
cd backend
.\mvnw.cmd test
```

语音服务：

```powershell
cd server
pip install -r requirements-test.txt
python -m pytest tests -q
```

`requirements-test.txt` 只有 pytest 相关包，运行服务不用装。

## 约定

- 真实密钥不进 git。`server/data/.config.yaml` 必须保持被忽略。`server/config.yaml` 里的天气 key 只留占位符。
- 对错、用时、是否写入 `practice_item`，只由后端 `PracticeService` 决定。
- 设备凭证是请求头 `X-Device-Token`，和网页 `Authorization: Bearer <JWT>` 分开。不要把设备令牌塞进 JWT 过滤器。
- 听写状态在 `server/core/dictation/`。改播报话术时保持短句，给孩子听。
- 一个里程碑一个 PR，基于 `main`。错因规则已经在后端，不要在语音服务里再写一套。
