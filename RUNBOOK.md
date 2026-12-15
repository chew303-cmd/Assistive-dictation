# RUNBOOK · 本机运行手册（自动化 Agent 必读）

> 目标：clone/拉取本仓库后，在这台开发机上**零修补**跑起三个服务。
> 最后验证：2026-12-08（合并 PR#1/PR#2 之后，后端测试 7/7、前端构建通过、语音服务 50 测试通过）。
> 本机路径约定：仓库根 = 本文件所在目录。

---

## 0. 机器档案（改这些之前先看）

| 项 | 值 |
|----|----|
| JDK | `C:\Users\Administrator\.jdks\ms-17.0.19`（必须 17+，Spring Boot 4.0.6 要求） |
| Python 环境 | miniconda env `xiaozhi-esp32-server`：`write-helper\env\miniconda3\Scripts\conda.exe` |
| MySQL | 本机服务常驻（`D:\mysql\mysql-9.6.0-winx64`），root 密码在 `backend/src/main/resources/application-local.yml`（gitignored，勿提交勿外传） |
| 数据库 | `project1`（`db/init.sql` 一键初始化；`schema.sql`/`data.sql` 启动时自动执行 IF NOT EXISTS） |
| 端口 | 后端 8081 ｜ 前端 5173 ｜ 语音对话 8000 ｜ 语音 OTA 8003 |
| 防火墙 | 已放行 `xiaozhi-ws-8000`、`xiaozhi-ota-8003`（Private+Public） |

⚠️ **代理陷阱（必踩坑，先做这步）**：本机终端常驻 `HTTP_PROXY`/`HTTPS_PROXY` 等环境变量（FlClash 残留）。VPN 没开时这些变量指向死端口，会让语音服务器的出网请求（TTS/LLM）全部失败（报「指定的网络名不再可用」或 403），也会让 npm/git/pip 走错路。**启动语音服务器前必须清掉**，Git Bash 写法见下文。git/pip 需要访问 GitHub/外网时，先确认代理应用已开启。

## 1. 后端（Spring Boot，端口 8081）

```powershell
cd <仓库根>\backend
# IDEA 运行：BackendApplication，Active profiles 必须填 local
# 命令行运行：
$env:JAVA_HOME="C:\Users\Administrator\.jdks\ms-17.0.19"
$env:SPRING_PROFILES_ACTIVE="local"
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=local"
```

- **必须激活 `local` profile**：`application.yml` 全部用 `${ASSISTIVE_*}` 占位符（无默认值），不激活会报 `Could not resolve placeholder 'ASSISTIVE_JWT_SECRET'`
- 本机真实值在 `backend/src/main/resources/application-local.yml`（gitignored）：数据库连接、JWT secret、设备令牌（`device.token=test-device-token`、`device-demo` 密码 `test-device-pass`，与测试用例写死值一致）
- 首次/新库初始化：`mysql -u root -p < src/main/resources/db/init.sql`（建 `project1` 库 + 表 + USER/ADMIN 角色）
- **跑测试**：同样需要 `SPRING_PROFILES_ACTIVE=local`（测试是 `@SpringBootTest`，默认配置连 `mindlink` 空密码库会 Access denied）；`mvnw test` 应 7/7 通过
- 启动成功的标志：日志 `Started BackendApplication`，8081 监听；新表缺失时会由 `schema.sql` 自动补建（IF NOT EXISTS），旧数据不受影响

## 2. 前端（React + Vite，端口 5173）

```powershell
cd <仓库根>\frontend
npm install        # 依赖已锁定在 package-lock.json
npm run build      # tsc --noEmit + vite build，必须通过
npm run dev        # 开发服务器 http://localhost:5173
```

- 接口地址在 `.env.local`（gitignored，本机已存在）：`VITE_API_BASE_URL=http://localhost:8081`
- 演示账号：`device-demo` / `test-device-pass`（后端 DeviceUserInitializer 自动创建；词表/知识点/作答记录/学习报告读真实接口，mock 已删除）

## 3. 语音服务器（xiaozhi-esp32-server，端口 8000/8003）

⚠️ 有两份代码，**运行的是这份**（不是仓库里的 `server/`）：

```
D:\个人资料\小智AI\XIAOZHI 32（软件部分）\xiaozhi-esp32-server\main\xiaozhi-server
```

Git Bash 启动（注意 `env -u` 清代理）：

```bash
cd "D:\个人资料\小智AI\XIAOZHI 32（软件部分）\xiaozhi-esp32-server\main\xiaozhi-server"
env -u HTTP_PROXY -u HTTPS_PROXY -u ALL_PROXY -u http_proxy -u https_proxy -u all_proxy \
  "D:\个人资料\小智AI\XIAOZHI 32（软件部分）\write-helper\env\miniconda3\Scripts\conda.exe" \
  run --no-capture-output -n xiaozhi-esp32-server python app.py
```

- 成功标志：日志出现 `OTA接口是` 和 `Websocket地址是` 两行；8000/8003 监听
- 真实配置在 `data/.config.yaml`（gitignored，含 DeepSeek/硅基流动 Key）。**除非任务明确要求，禁止改动/提交此文件**
- TTS 已是硅基流动 CosyVoice2（国内直连）；EdgeTTS 因手机热点出国链路丢包已弃用
- 换网络后 IP 会变：同步改 `data/.config.yaml` 的 `server.websocket` + 设备配网页自定义 OTA（`http://<电脑IP>:8003/xiaozhi/ota/`），然后重启服务器
- 仓库 `server/` 子目录与运行副本保持同步（2026-12-08 已同步 device_dictation 方案 B 代码）；**改服务器代码只改运行副本，验证通过后再同步回仓库 `server/`**

## 4. 听写双方案（重要，别混）

| 方案 | 实现 | 状态 |
|------|------|------|
| 现行（真机已验证） | function call 工具：`plugins_func/functions/dictation.py` + `core/dictation.py`，`Intent: function_call`，本地词表 `data/wordlist.json`，过程日志 `data/dictation_logs/*.jsonl` | **生效中** |
| 方案 B（PR#1） | `core/device_dictation/` 包 + `receiveAudioHandle` 钩子，判分走网页后端（X-Device-Token） | 预留未启用（需 `dictation.enabled=true` + `Intent: nointent` 才接管；未启用时 runtime 直接放行） |

改听写逻辑改**现行方案**；方案 B 的配置模板段已注释保留在两个 example yaml 里。不要把 `dictation.enabled` 设为 `true`。

按课听写加在现行方案旁边，不走方案 B：网页「按课听写」给绑定设备发任务，语音服务在 `core/lesson_gate.py` 里拉取并念词。语文只念不答；英语默认同原来的语音拼写。词从哪来、哪几课是空的，见 `docs/教材词表来源.md`。听写结束后在网页拍照批改。识别接口用环境变量 `ASSISTIVE_VISION_BASE_URL`、`ASSISTIVE_VISION_MODEL`、`ASSISTIVE_VISION_API_KEY`，默认 `https://open.bigmodel.cn/api/paas/v4` 和 `glm-4.1v-thinking-flash`，超时 90 秒。密钥不要写进仓库。实测 `glm-4v-flash` 会把错字改对，不要用它批改。试真实识别：`python scripts/vision_smoke.py --image scripts/samples/yuwen-handwriting.png --words 绿毯,线条,柔美`。真机还要听一遍的步骤见 `docs/真机验证清单.md`。不接麦克风时：

```powershell
$env:ASSISTIVE_DEVICE_TOKEN = 'test-device-token'
$env:ASSISTIVE_DEVICE_USER_PASSWORD = 'test-device-pass'
$env:ASSISTIVE_BACKEND_URL = 'http://127.0.0.1:8081'
python scripts/lesson_dictation_round.py --title 草原
```

现行方案会把报词、作答、重听、结束同步到网页后端（`POST /api/device/dictation/sessions` 和 `/answers`、`/finish`，过程事件走原来的 `/api/device/events`）。地址和令牌写在 `dictation.backend_url`、`dictation.device_token`，或环境变量 `ASSISTIVE_BACKEND_URL`、`ASSISTIVE_DEVICE_TOKEN`。示例配置只有占位符。没配、后端没开、超时或令牌不对时，听写照常播报，JSONL 照常写。设备令牌只证明这是语音服务。作答记到哪个账号，看连接请求头 `device-id`（语音服务记在 `conn.device_id`，OTA 日志写「OTA请求设备ID」，听写 JSONL 的字段是 `device`）有没有在网页「设备绑定」里绑到孩子账号：绑定了就记在那个账号下，没绑定仍记在 `device-demo`。网页作答记录里来源是「设备」。同步运行副本时不要覆盖 `data/.config.yaml`。

## 5. 不接真机的模拟联调

仓库里的 `server/` 就是要跑的语音服务。下面这条命令用假客户端走现行听写，并连真实后端和数据库。不要把 `dictation.enabled` 设成 `true`。

```bash
python scripts/simulate_device_e2e.py
```

- 数据库要先能连上（库名默认 `mindlink`，账号可用环境变量改）
- 后端没开时脚本会拉起，并设置 `SPRING_PROFILES_ACTIVE=local`
- 语音服务由脚本拉起，VAD / ASR / TTS / LLM 换成假实现，不下载语音模型，也不访问云端合成
- 8000 已被占用时脚本直接停，避免连到另一套还在用云端语音的进程
- 临时配置写在 git 忽略的 `server/data/.config.yaml`，跑完如果原来有这份文件会放回去
- 真机上还要听的每一步见 `docs/真机验证清单.md`

真机首测（会话 4e600656）暴露的 4 个问题已在代码里修过（听写中被大模型绕过、过程日志缺事件、重听报错词、结束不报分数）。模拟联调会再走一遍。喇叭里听起来是否自然，仍要真机确认。

## 6. 红线（违反会出事故）

1. `server/data/.config.yaml`、`backend/src/main/resources/application-local.yml`、`frontend/.env.local` 含真实密钥，**严禁提交**
2. 提交前扫描 diff：`sk-` 开头的 key、password/token 字面值一律不得入库（听写 JSONL 日志已核实无敏感字段，允许入库）
3. 推送用普通 `git push`，**禁止 `--force`**；改历史需要用户明确授权
4. 换网络先改 websocket IP 再启动设备联调
5. 测试期望值写死在用例里（`test-device-token`/`test-device-pass`），改令牌要同步改 `application-local.yml` 和测试
