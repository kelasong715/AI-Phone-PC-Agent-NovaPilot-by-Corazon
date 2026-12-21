# AI 手机 / 电脑操控助手（NovaPilot）｜柯拉松（Corazon）制作

<p align="center">
  <img src="docs/assets/nova.png" width="112" alt="NovaPilot AI 手机 / 电脑操控助手图标" />
</p>

<p align="center">
  <strong>让 AI 看懂屏幕、动手操作 Android 手机和 Windows 电脑，并在动手前先想清楚。</strong><br/>
  一个开源的 AI 手机 / 电脑操控助手（AI Agent）<br/>
  作者：<strong>柯拉松（Corazon）</strong> · 项目又名：星控 Nova
</p>

> **一句话看懂**：NovaPilot（AI 手机 / 电脑操控助手）可以替你操作 **Android 手机 + Windows 电脑**。你用自然语言说出任务，它会先看屏幕、理解控件，再决定「点哪里、输入什么、何时等待」，最后真正执行点击、滑动与键盘输入；遇到问题还会思考换方法。
>
> 英文简介：**NovaPilot — an open-source AI agent that observes and operates Android phones and Windows PCs, created by Corazon (柯拉松).**

NovaPilot 会把自然语言任务拆成「观察屏幕 → 理解控件 → 点击/输入/等待 → 核对结果 → 出错换方法」的执行闭环。它不绑定单一模型服务：内置官方 DeepSeek 默认配置，也支持多套 OpenAI 兼容 API 配置随时切换、扫描模型列表、填写自定义备注。

> 名称说明：应用界面与旧文档里的「星控 Nova」是同一项目；仓库名、发布页与搜索结果统一使用「AI 手机 / 电脑操控助手（NovaPilot）｜柯拉松（Corazon）制作」。
>
> 当前仓库状态：**Windows v1.7.0** 已完成决策逻辑重写并与 Android 对齐；**Android v1.8.9** 新增星轨球旁常驻两行阶段文字、改为整句语音识别定稿后才执行（去掉半句提前动手）、主界面支持左右滑动切换对话/工作模式；v1.8.8 做阶段状态可视化（新增「准备中」阶段：接收语音/读屏拼提示词时星轨球保持呼吸并显示「还没开始思考」，真正向大模型发请求后才切快速旋转显示「大模型思考中」）；v1.8.7 重做播报期间的语音打断（TTS 出声后才启动监听、AEC 权限补齐、分位阈值 + 短窗口触发 + 触发前同步释放麦克风，听 AI 汇报时随时开口即可打断）；v1.8.6 进一步清空对话/工作模式顶层欢迎区（不再显示「生成个人观察报告」、记忆统计、推荐问题，也不再显示「模型 API / 无障碍 / 后台守护」状态卡，中间全部留空）；v1.8.5 做全应用前端减法（去掉多余栏目条与大段解释、功能全部保留），并把「实时互动」悬浮球升级为**星空质感的中心星体 + 三条椭圆星轨小球（72dp，左上角）**：**倾听/接收语音时整球呼吸放大缩小且星轨慢速转动，思考/干活时三条星轨以 2s / 3s / 4s 周期快速相对旋转**，播报略快；单击小球不再跳回 App，而是就地展开「暂停/继续」与「停止」小面板。语音新增**豆包流式语音识别模型 2.0**（火山引擎 WebSocket，接口与模型已预填，API Key 由用户在设置页填写，未配置或鉴权失败自动回退内置离线中文 Vosk）；新增**按当前屏幕内容纠正同音误识别**（如微信联系人「李嘉」被听成「一家」）与 **TTS 播报中用户开口即打断、带约 0.5 秒预卷继续收音**。实时互动仍只走正常 OpenAI 兼容 API，无需 Realtime Key。Windows 63 项自动化测试与启动冒烟通过；Android 32 个测试类 / 297 项 JVM 单元测试全部通过，debug/release APK 已构建并通过版本与签名校验（尚未真机验收，豆包 Key 尚未提供未做云端联调）。通用判别规范见 [docs/DECISION_LOGIC.md](docs/DECISION_LOGIC.md)，双端同步状态见 [docs/ANDROID_SYNC.md](docs/ANDROID_SYNC.md)。

## 功能亮点

- **双模式协作**：`工作模式`直接操控桌面/手机完成任务；`对话模式`基于历史对话与任务记录总结、分析、给建议，不误触设备。
- **会观察、会判断**：每轮采集窗口标题、可见窗口、控件树与截图；BFS 广度优先读取控件并优先保留交互控件；按六步流程判断（看结果→看现场→判加载→选最稳动作→动手前自检→动手后核对）。
- **点击更准**：控件树直接输出 `中心(cx,cy)` 与 `[禁用]`；落点偏离命名控件边缘 18 像素内会自动校准到中心，并把命中结果反馈给模型核对（Windows / Android v1.7.0 双端）。
- **防打转、防烧 Token**：重复无效动作先提醒、第 3 次直接阻止；A-B-A-B 两步循环提醒；无进展自动暂停；多套 API 可开启失败自动切换（双端 v1.7.0）。
- **条件等待**：`wait` 可等待指定文字或应用/窗口出现，默认最长 8 秒，出现即继续，超时提示换方法（双端 v1.7.0）。
- **边跑边放技能**：Windows 用 `hold_and_click` 按住方向键同时在鼠标位置连点；Android 用多指 `combo` 手势（按住摇杆同时连点技能键），取消或异常时也会清理手势状态。
- **图片输入与图片名识别**：可发图让助手理解并操作；文字里提到已附图/资源库图片的名字也能自动匹配。
- **个人资源库**：保存常用提示词、资料、参考图与工作流模板，在对话中用 `@` 或名字引用。
- **模型与 API 灵活管理**：官方 DeepSeek 预填 DeepSeek 官方接口与模型；支持最多 6 套配置自定义备注、一键切换、扫描 `/models` 选择模型；支持用量与费用估算。
- **安全确认**：删除文件、支付、发送消息等敏感动作按策略确认；每个任务可随时停止或暂停补充指令。
- **实时互动（Android v1.8.5，星空星轨悬浮球 + 豆包流式语音/语音打断 + 屏幕纠错）**：底部「实时」标签，连续语音边说边做并随时打断、快速文字指令实时追踪、左上角 72dp 可拖动星轨悬浮球与屏幕标注（圆圈/方框/箭头/标点 + 文字）。**只走正常 OpenAI 兼容 API**（复用当前生效接口，无需 Realtime Key）。悬浮球与主界面大球统一为**星空质感「中心星体 + 三条椭圆星轨」**：**倾听/接收语音时整球呼吸式放大缩小，同时三条星轨慢速转动（12s/16s/20s）；连接/思考/执行时三条星轨以 2s / 3s / 4s 周期快速相对旋转；TTS 播报略快**；悬浮层没有任何对话框/胶囊背景/文字，单击小球就地展开小型玻璃面板（暂停/继续、停止，8～14 秒自动收起，不再跳回 App）。语音**默认内置离线中文（Vosk small-cn 0.22）**，可在设置切到**豆包流式语音识别模型 2.0**（火山引擎 WebSocket，接口/模型预填，填 API Key 即用；不可用时自动回退离线）或系统语音；**播报时用户再次开口会立即打断 TTS 并带着预卷继续收音**；识别结果会**按当前屏幕文本纠正同音错字**（如联系人「李嘉」被听成「一家」）。思考链路精简为专用短提示词 + 末 8 条动作/压缩反馈、动作后 55ms 控件树自适应轮询与 45ms 尾停顿、350ms 起短退避，无步数上限。

## 双端版本一览

| 平台 | 最新版本 | 技术栈 | 状态 |
|---|---|---|---|
| Windows 10/11 x64 | **v1.7.0** | .NET 8 / WPF | 63 项测试通过，Release 冒烟通过；[说明](windows/README.md) · [核查报告](windows/质量核查报告.md) |
| Android 8.0+（API 26+） | **v1.8.9** | Kotlin / Jetpack Compose / 无障碍服务 / 系统 HttpURLConnection + OkHttp（仅豆包语音）/ Vosk 离线语音 / 豆包流式语音 | 32 个测试类 / 297 项 JVM 单元测试通过；Lint 0 错误（2 个说明性警告）；debug/release APK 构建与签名校验通过；[说明](android/README.md) |

Android v1.8.5 聚焦「前端减法 + 星空星轨悬浮球 + 语音升级 + 随时打断」。

- **全应用前端减法（功能不变）**：全局卡片、状态胶囊、底部导航扁平化；设置页各分区移除副标题长说明，实时设置卡重写为极简卡片（只留三个语音引擎 Compact 选项、选中豆包时的 API Key 输入与预填地址提示）；聊天欢迎页、实时页、操控中心、资源库只保留核心信息与操作。
- **星轨悬浮球升级为星空质感**：72dp 悬浮球（左上角 x=4dp / y=30dp）加入星尘背景、十字星芒、日冕、多层径向渐变中心星体与高光，三条椭圆星轨带彗尾 SweepGradient 亮弧、轨道星尘、卫星拖尾与星芒，前半圈压在星体前方形成环绕立体层次；不再是 2D 贴图观感。主界面大球 `LiveOrb` 同步升级。
- **动效语义调整**：倾听/接收语音时整球呼吸放大缩小，**同时三条星轨慢速转动**（12s / 16s / 20s，正反交替）；思考/干活时三条星轨以 2s / 3s / 4s 快速相对旋转；播报略快（9s / 12s / 15s）。`StarOrbitV184Test` / `LiveVoiceV182Test` 已同步更新。
- **点击悬浮球就地展开控制面板**：单击不再跳回 App，而是在悬浮球下方展开 108×88dp 深色玻璃小面板——第一行「暂停 / 继续」（暂停后变为继续）、第二行「停止」，8～14 秒无操作自动收起；无障碍服务回调改为 `onTogglePause / onStopLive`。
- **接入豆包流式语音识别模型 2.0**：新增 `DoubaoVoiceRecognizer`（OkHttp WebSocket，`wss://openspeech.bytedance.com/api/v3/speech-to-text/realtime`，握手头 `X-Api-Key`，`session.create` 指定 16k PCM、`seed-asr-realtime-2.0`、`delay=high`、`server_vad` 800ms，处理 partial/completed/error/closed，断线重试 2 次，鉴权失败回调 `onFatal`）；新增 `LiveVoiceEngine.DOUBAO`，API Key 存于 `SecretVault` 加密槽位；设置页预填地址/模型，仅需填 Key。未填 Key 或豆包失败时本轮会话自动回退内置离线中文（不改写用户设置）。
- **按屏幕内容纠错**：新增 `ScreenTextCollector`（无障碍收集当前可见短文本）与 `ScreenContextCorrector`（按动作语境窗口 + 同音/拼音编辑距离 1～2 纠错，带停用词与量词保护），如打开微信找「李嘉」被识别成「一家」会自动纠正为「李嘉」；final 有变化写日志「已按屏幕内容纠正：…」。
- **语音打断 TTS**：新增 `BargeInDetector`（播报期间接管麦克风，优先 `VOICE_COMMUNICATION` + AEC/降噪，700ms 预热测回声峰值，阈值 `max(2600, echoPeak×1.75)` 且连续 3 个 100ms 窗口，保留约 500ms 预卷；开口即 `tts.stop()` 并把预卷喂给识别器）；另加 3.5 秒 TTS 回声文本护栏丢弃与 AI 播报重合的长句，短命令（停/暂停/继续）永远放行。
- **构建与测试**：`versionCode 17` / `versionName 1.8.5`，新增 OkHttp 4.12.0（仅豆包 WebSocket 使用）；**29 个测试类 / 284 项 JVM 单元测试通过**；Lint 0 错误（2 个说明性警告）；release APK `60,959,557` 字节 SHA-256 `e47cab9ebf321a781c9f8649deccd4ebd25af0929bd8422ffafbf249b595974c`，debug APK `67,701,569` 字节 SHA-256 `c09aeb4d3dbcf7f8a89e46598924513503c1c478c8e8d81f1e920765a870256a`；v2 签名与 1.0.0～1.8.4 相同，可直接覆盖升级。**未做真机验收、豆包 API Key 未提供未云端联调**：悬浮球观感/触摸面板、豆包识别、打断阈值与屏幕纠错需真机实测。

Android v1.8.4 聚焦「实时悬浮 UI 不挡视野」：重写 `LiveHudOverlay.kt`，移除顶部 372dp 圆角对话框、文字信息、开麦/暂停/停止/允许/拒绝按钮行，只保留一个 **64dp 全透明窗口**，用 Canvas 自绘「中心星球 + 3 条不同倾角椭圆星轨 + 卫星光点」，每次开始实时互动自动回到左上角（8dp / 40dp），可单指拖动、单击跳到实时页。**动画语义**：倾听/接收语音时星轨静止、整颗星轨球呼吸式放大缩小（播报转紫、呼吸更快）；连接/思考/执行时三条星轨以 2s / 3s / 4s 周期、正反交替相对旋转；暂停/出错/待确认各有灰蓝/红橙/琥珀静态或脉冲态。`LiveModels.kt` 新增可单测的 `ringRotationDegrees`；`LiveScreen.kt` 的 172dp/168dp 主球同步重绘为同款星轨星球；`MainActivity`/`NovaRoot` 支持单击悬浮球直达「实时」标签。v1.8.3 内置离线中文语音（Vosk）及其他实时能力保持不变。**未做真机验收**：悬浮球真机触摸、拖动、状态动画和视觉观感仍需在荣耀手机上确认。

Android v1.8.3 聚焦「实时语音在国产 ROM 上彻底可用」：新增 `LiveVoiceEngine`（`OFFLINE` 默认 / `SYSTEM` 可选），默认内置 Vosk 离线中文识别器 `VoskVoiceRecognizer`（assets 内置 `vosk-model-small-cn-0.22.zip.001~.003` 三分卷（运行时拼接后解压），首次解压到私有目录后复用内存模型；16kHz 单声道 PCM 100ms 分块送入 Vosk，自动断句回传 partial/final；`pause/resume` 真正释放/重占麦克风；失败自动重试并带 generation 校验），配套 `VoskTextNormalizer` 整理中文词间空格与标点；`LiveController` 按设置选择引擎，离线模式不再检查 `SpeechRecognizer.isRecognitionAvailable`，设置页新增「语音识别引擎」双卡片并可随时切回系统语音。v1.8.2 的 Skydive 云朵动效、前台服务麦克风类型、系统语音重建与看门狗、正常 API 单路线保持。**注意**：APK 因内置 42MB 模型与 arm64-v8a / armeabi-v7a 双 ABI 原生库增至约 60.5MB；Vosk 小模型为离线轻量模型，中文准确率有限（尤其专有名词），但完全不再受系统语音服务错误码 8/11 影响。Windows 端暂未同步实时互动，后续版本对齐。

Android v1.8.2 聚焦「实时互动」的语音可用性与视觉重做：前台服务新增 `FOREGROUND_SERVICE_MICROPHONE` 权限与 `specialUse|microphone` 类型（仅实时开麦时升级，切到其他 App 仍可收音）；重写 `ContinuousVoiceRecognizer`（固定 `zh-CN`、CLIENT/BUSY/AUDIO/网络错误销毁重建、启动 4.5 秒/收音 9~12 秒/出结果 4.5 秒看门狗、pause 时释放识别器、generation 防止迟到回调污染）；`LiveController` 增加真实 `micListening` 与独立 `micError`、单键「重连语音」、TTS utterance 校验与 8~20 秒播报超时兜底；`LiveOrb` 与 HUD `LivePulseDotView` 改为参考图的 Skydive 风格 8 瓣云朵与深蓝播放核心，倾听呼吸微缩放、干活整朵旋转，并重排运行态状态卡为居中大云朵布局。v1.8.1 引入的正常 API 单路线、精简提示词、55ms 控件树轮询与短退避保持不变。

Android v1.7.0 已同步 Windows v1.7.0 的判别核心：BFS + 交互优先的控件观察、`[禁用]` 标记、点击自动校准（≤18 像素）、最近控件反馈、控件树 + 截图 SHA-256 联合指纹、重复动作第 2 次提醒 / 第 3 次阻止、A-B-A-B 循环提醒、按动作自适应停顿、`wait` 条件等待（`until_text` / `until_app`）和六步决策提示词。平台差异保留：Windows 用 `hold_and_click` 模拟键鼠同时操作，Android 用多指 `combo` 模拟「边跑边放技能」。

## 快速开始

### 普通用户

1. 在仓库的 [Releases](https://github.com/kelasong715/AI-Phone-PC-Agent-NovaPilot-by-Corazon/releases) 页面下载 Windows 压缩包 `NovaPilot-Windows-1.7.0-win-x64.zip`；校验值见 `SHA256SUMS.txt`。
2. Windows 需要先安装 [.NET 8 Desktop Runtime](https://dotnet.microsoft.com/download/dotnet/8.0)（x64，框架依赖发布，未内置运行时）。
3. 解压后运行 `NovaPilot.exe`（应用内暂沿用「星控 Nova」显示名）；安卓端在 Releases 下载最新 Android v1.8.9 APK（`NovaPilot-v1.8.9-release.apk`），安装后开启无障碍服务、麦克风与悬浮窗权限（实时互动需要麦克风；在「设置 → 实时互动」为当前接口打开视觉即可，不需要另填 Realtime Key）。实时互动开始后左上角只有一颗 72dp 星空星轨悬浮球（可拖动、单击就地展开暂停/继续/停止小面板，不再跳回 App）；语音默认使用内置离线中文，首次开麦会解压约 68MB 模型（约 3～8 秒），无需系统语音服务；也可在设置里填豆包 API Key 切换「豆包流式识别（高精度）」或切回「系统语音（兼容）」。
4. 进入「设置」，API 默认使用 **DeepSeek 官方接口** `https://api.deepseek.com/v1`；填入你自己的 API Key，点击「测试连接」或「扫描模型」选择模型，保存即可。

### 从源码构建

Windows（需 .NET 8 SDK）：

```powershell
cd windows
dotnet build src\NovaPilot.Windows\NovaPilot.Windows.csproj -c Debug
dotnet run --project tests\NovaPilot.Tests\NovaPilot.Tests.csproj -c Release
# 发布 win-x64（依赖 .NET 8 Desktop Runtime）
.\build.ps1 -Configuration Release -Test -Publish
```

Android（需 JDK 17、Android SDK 34）：

```bash
cd android
./gradlew testDebugUnitTest
./gradlew assembleDebug
# Windows 下用 gradlew.bat；release 侧载构建默认使用 debug 签名，正式发布请配置自己的签名
```

## 仓库结构

```
.
├─ README.md                     # 你正在看的项目总览
├─ CHANGELOG.md                  # 版本变更记录
├─ CONTRIBUTING.md               # 参与贡献与提交规范
├─ SECURITY.md                   # 安全策略与密钥处理
├─ LICENSE                       # MIT
├─ windows/                      # Windows v1.7.0 完整源码、测试、构建脚本与文档
│  ├─ src/NovaPilot.Windows/     # WPF 应用（Core/Data/Platform/Services/Views/Windows）
│  ├─ tests/NovaPilot.Tests/     # 63 项自写断言回归测试
│  ├─ build.ps1
│  ├─ README.md
│  └─ 质量核查报告.md
├─ android/                      # Android v1.8.9 完整源码与 Gradle 工程
│  ├─ app/src/main/              # Kotlin / Compose / 无障碍服务 / AIDL
│  ├─ app/src/test/              # JVM 单元测试
│  ├─ gradle/wrapper/            # Gradle Wrapper 8.7
│  ├─ gradlew / gradlew.bat
│  └─ README.md
├─ docs/
│  ├─ ARCHITECTURE.md            # 总体架构与双端模块映射
│  ├─ DECISION_LOGIC.md          # 观察—判断—点击—停顿—防循环决策规范（面向双端）
│  ├─ ANDROID_SYNC.md            # Android 对齐状态与移植清单
│  └─ assets/nova.png
└─ .github/                      # CI 工作流、Issue/PR 模板
```

## 版本亮点

### Android v1.8.9 · 星轨球常驻阶段文字 + 整句语音识别后执行 + 左右滑动切换对话/工作模式

- **星轨球旁常驻两行阶段文字**：左上角星轨球下方紧贴 226×46dp 半透明文字牌（不拦截触摸、随球拖动、靠屏幕底部自动翻到球上方）。第一行粗体阶段名：正在听你说… / 正在播报… / 准备中（还没开始思考）/ 大模型思考中… / 执行动作中… / 等你确认 / 已暂停 / 出错了；第二行显示听到的半句（听到：…）、当前动作、错误原因或打断提示。
- **「该说的听不进去、不该说的又干了」的修复**：删除旧的「按半句临时语音结果提前执行（边说边做）」逻辑。临时识别结果现在只显示在星轨球旁「听到：…」，**只有整句识别定稿后才提交执行整条指令**，不再半句乱动、说到一半被自己打断重做。设置页说明同步改为「持续语音监听（整句识别后执行）」。
- **左右滑动切换模式**：主界面消息区/空白区支持横向滑动（72dp 阈值）在「对话模式 ↔ 工作模式」间切换，左滑去下一个、右滑回上一个；任务或回复运行中仍按原有限制提示不能切换。
- `versionCode 21` / `versionName 1.8.9`；**32 个测试类 / 297 项 JVM 单元测试通过**（新增 `V189StageUiTest` 4 项）；Lint 0 错误（2 个说明性警告）；release APK `60,953,133` 字节 SHA-256 `481da68b40aa27830bbc493d3db0d33375601e4102b21a7c85c8495db4b29a0e`，debug APK `67,689,585` 字节 SHA-256 `ead5a20e3b936c2cfed4639980380be695131675d33f18c85b80488024c18c86`；v2 签名与历史版本相同，可直接覆盖升级。**未做真机验收。**

### Android v1.8.8 · 阶段状态可视化：准备中保持呼吸，真正请求大模型才快转思考

- 用户话音刚停到真正请求大模型之间有取消旧任务、读屏、屏幕纠错、拼提示词等「准备延迟」，此前一收到文本就切 `THINKING` 让星轨立刻快转。本版新增 **`TaskPhase.PREPARING` / `LivePhase.PREPARING`（准备中）**：启动任务、每轮读屏前、动作后等界面变化前、视觉回退重新读屏前都发 `PREPARING`，**真正调用 `callModelWithRetry` 前一刻才发 `THINKING`**。
- 悬浮星轨球与实时界面：**准备期间保持呼吸放大缩小 + 星轨慢转**（与接收语音同一套呼吸动效），文字显示「已收到 · 准备中」「已收到，正在读取屏幕（还没开始思考）…」；**只有大模型真正思考/执行时才切三条星轨快速相对旋转**，文案「大模型思考中…」。
- 实时页顶部 Pill、执行卡片、前台服务、悬浮控制层、工作模式消息头同步支持「已收到 · 准备中」；准备阶段仍可被语音打断。
- `versionCode 20` / `versionName 1.8.8`；**31 个测试类 / 293 项 JVM 单元测试通过**（新增阶段顺序测试与 `V188PhaseTest` 3 项）；Lint 0 错误（2 个说明性警告）；release APK `60,951,449` 字节 SHA-256 `e48bc7541f33a5f763fd9cb7bf77fce8cab74ad0f5fcdbbd1fa715a29bd0cf42`，debug APK `67,685,909` 字节 SHA-256 `64efc6a4b69c95fea0e8d91e29a3bf942f14d1a952d5615b0719c42fbbe9e8ad`；v2 签名与历史版本相同，可直接覆盖升级。**未做真机验收。**

### Android v1.8.7 · 重做播报期间语音打断（听 AI 汇报时随时开口即可打断）

- 修复「AI 播报/汇报工作时用户开口却打不断」：新增 `MODIFY_AUDIO_SETTINGS` 权限让回声消除（AEC）真正可用；播报语音打断监听改为在 TTS `onStart` 真正出声后才启动，避免引擎启动延迟导致预热期没有回声、开头误判。
- 重写 `BargeInDetector`：跳过静音段校准，取预热期回声 60 分位（不再取最大值）计算阈值 `max(800, 底噪×1.65)` 并封顶 6500；连续 2 个 100ms 窗口超阈值即触发（能捕捉「停」这类短命令），保留最近 600ms 预卷；触发后先同步释放监听麦克风，再把预卷交给恢复的 ASR，避免抢麦。
- 实时对话日志首次播报时显示「播报语音打断已就绪」及回声消除/触发阈值诊断；检测到用户开口会记录「检测到你开口，已打断播报」并立即停 TTS、恢复收音。
- `versionCode 19` / `versionName 1.8.7`；**30 个测试类 / 289 项 JVM 单元测试通过**（新增 `V187BargeInTest` 5 项）；Lint 0 错误（2 个说明性警告）；release APK `60,951,773` 字节 SHA-256 `8c83644c9725ec23ff2527b61fa4ce47ea20086b4137376a7754e734389650a5`，debug APK `68,080,983` 字节 SHA-256 `f8618991f2fd12a570f49276eeded863ac7c2d1d0de15a2458e7f57485fcc244`；v2 签名与历史版本相同，可直接覆盖升级。**未做真机验收。**

### Android v1.8.6 · 清空对话/工作模式顶层欢迎区

- 按要求移除模式切换栏下方的复杂内容：**对话模式**不再显示「生成个人观察报告」、记忆统计卡与推荐问题，无消息时中间区域全部留空（生成回复时仍显示思考占位）；**工作模式**不再显示「模型 API / 无障碍 / 后台守护」状态卡片与推荐任务，无消息时中间区域全部留空。
- 删除 `WelcomeContent`/`ChatWelcomeContent`/`SuggestionCard`/`ReadinessRow`/`startUserReport` 等不再使用的前端代码；已有会话消息、运行中任务条、底部输入栏、设置页与操控中心的配置入口全部保留。
- `versionCode 18` / `versionName 1.8.6`；**29 个测试类 / 284 项 JVM 单元测试通过**；Lint 0 错误（2 个说明性警告）；release APK `60,949,721` 字节 SHA-256 `a8f6579c67d6856c69adb7aac70d89ae5874b70f7e683436d5704c5322d9fc6d`，debug APK `67,683,425` 字节 SHA-256 `8fba23cc4dbd39fa30bba53dba420ff21e6b67296f858c28da3b8ff1b2361a9f`；v2 签名与历史版本相同，可直接覆盖升级。**未做真机界面验收**。

### Android v1.8.5 · 前端减法 + 星空星轨悬浮球 + 豆包流式语音 / 语音打断 / 屏幕纠错

- **全应用前端减法（功能不变）**：全局卡片、状态胶囊、底部导航扁平化；设置页各分区移除副标题长说明，实时设置卡重写为极简卡片（只留三个语音引擎 Compact 选项、选中豆包时的 API Key 输入与预填地址提示）；聊天欢迎页、实时页、操控中心、资源库只保留核心信息与操作。
- **星轨悬浮球升级为星空质感**：72dp 悬浮球（左上角 x=4dp / y=30dp）加入星尘背景、十字星芒、日冕、多层径向渐变中心星体与高光，三条椭圆星轨带彗尾 SweepGradient 亮弧、轨道星尘、卫星拖尾与星芒，前半圈压在星体前方形成环绕立体层次；不再是 2D 贴图观感。主界面大球 `LiveOrb` 同步升级。
- **动效语义调整**：倾听/接收语音时整球呼吸放大缩小，**同时三条星轨慢速转动**（12s / 16s / 20s，正反交替）；思考/干活时三条星轨以 2s / 3s / 4s 快速相对旋转；播报略快（9s / 12s / 15s）。`StarOrbitV184Test` / `LiveVoiceV182Test` 已同步更新。
- **点击悬浮球就地展开控制面板**：单击不再跳回 App，而是在悬浮球下方展开 108×88dp 深色玻璃小面板——第一行「暂停 / 继续」（暂停后变为继续）、第二行「停止」，8～14 秒无操作自动收起；无障碍服务回调改为 `onTogglePause / onStopLive`。
- **接入豆包流式语音识别模型 2.0**：新增 `DoubaoVoiceRecognizer`（OkHttp WebSocket，`wss://openspeech.bytedance.com/api/v3/speech-to-text/realtime`，握手头 `X-Api-Key`，`session.create` 指定 16k PCM、`seed-asr-realtime-2.0`、`delay=high`、`server_vad` 800ms，处理 partial/completed/error/closed，断线重试 2 次，鉴权失败回调 `onFatal`）；新增 `LiveVoiceEngine.DOUBAO`，API Key 存于 `SecretVault` 加密槽位；设置页预填地址/模型，仅需填 Key。未填 Key 或豆包失败时本轮会话自动回退内置离线中文（不改写用户设置）。
- **按屏幕内容纠错**：新增 `ScreenTextCollector`（无障碍收集当前可见短文本）与 `ScreenContextCorrector`（按动作语境窗口 + 同音/拼音编辑距离 1～2 纠错，带停用词与量词保护），如打开微信找「李嘉」被识别成「一家」会自动纠正为「李嘉」；final 有变化写日志「已按屏幕内容纠正：…」。
- **语音打断 TTS**：新增 `BargeInDetector`（播报期间接管麦克风，优先 `VOICE_COMMUNICATION` + AEC/降噪，700ms 预热测回声峰值，阈值 `max(2600, echoPeak×1.75)` 且连续 3 个 100ms 窗口，保留约 500ms 预卷；开口即 `tts.stop()` 并把预卷喂给识别器）；另加 3.5 秒 TTS 回声文本护栏丢弃与 AI 播报重合的长句，短命令（停/暂停/继续）永远放行。
- **构建与测试**：`versionCode 17` / `versionName 1.8.5`，新增 OkHttp 4.12.0（仅豆包 WebSocket 使用）；**29 个测试类 / 284 项 JVM 单元测试通过**；Lint 0 错误（2 个说明性警告）；release APK `60,959,557` 字节 SHA-256 `e47cab9ebf321a781c9f8649deccd4ebd25af0929bd8422ffafbf249b595974c`，debug APK `67,701,569` 字节 SHA-256 `c09aeb4d3dbcf7f8a89e46598924513503c1c478c8e8d81f1e920765a870256a`；v2 签名与 1.0.0～1.8.4 相同，可直接覆盖升级。**未做真机验收、豆包 API Key 未提供未云端联调**：悬浮球观感/触摸面板、豆包识别、打断阈值与屏幕纠错需真机实测。

### Android v1.8.4 · 实时悬浮 UI 重做为「星球 + 星轨」小球（倾听呼吸 / 思考星轨旋转）

- **不再有对话框式悬浮面板**：`LiveHudOverlay.kt` 去掉顶部 372dp 圆角 HUD、标题/识别文字/延迟/Token 与所有按钮行（开麦/暂停/停止/允许/拒绝），只保留一个 `64dp × 64dp` 透明窗口；Android Canvas 自绘中心星球（径向渐变球体 + 高光 + 亮边）+ 3 条不同倾角的椭圆星轨（−24° / 42° / 84°）+ 每条星轨的卫星光点与尾迹点。每次开始实时互动自动回到**左上角**（x=8dp，y=40dp），单指拖动且限制在屏幕内，不拦截窗外触摸。
- **两种状态一眼区分**：倾听/接收语音时星轨全部静止，整颗星球+星轨做呼吸式放大缩小（`LiveOrbMotion` 原参数，悬浮球因尺寸小放大 1.9 倍到约 0.92～1.07；TTS 播报转紫且呼吸更快）；连接/思考/执行（`WORKING`）时三条星轨以 **2s / 3s / 4s** 周期、正反交替相对旋转，同时只留极轻呼吸；暂停为灰蓝静止 + 暂停条，出错/待确认分别为红橙/琥珀脉冲 + 感叹号。
- **交互收敛**：悬浮球只展示 + 拖动 + 单击；单击 `performClick()` 打开 App 并直达底部「实时」标签（`MainActivity` 新增 `EXTRA_OPEN_LIVE` 与 `onNewIntent`，`NovaRoot` 新增 `openLiveRequest`）；控制按钮保留在实时页面与通知栏动作。全屏透明 `AnnotationCanvasView` 标注层保持不变。
- **主界面同步**：`LiveScreen.kt` 的 `LiveOrb`（172dp 待机 / 168dp 运行态）从 8 瓣云朵重绘为同款星球+三条椭圆星轨，倾听呼吸、干活星轨相对旋转，播报转紫更快；移除云朵路径、播放三角与周围光点。
- **测试与构建**：`LiveOrbMotion` 新增 `WORKING_ORBIT_PERIODS_MS = [2000, 3000, 4000]`、`ORBIT_RING_COUNT = 3` 与纯函数 `ringRotationDegrees`；新增 `StarOrbitV184Test` 3 项，合计 **28 个测试类 / 278 项全部通过**；Lint 0 错误（2 个既有说明性警告）；`versionCode 16` / `versionName 1.8.4`；release APK `60,541,838` 字节 SHA-256 `c3f3141900f6d7d73d2f4dbce75545d887f55aa01e27d4b4689af13ea7939f2a`，debug APK `67,687,321` 字节 SHA-256 `ab0edd96161486913e09b589e0b5539c1faaa51f2f2541e8814d56b2ef3f121c`；v2 签名与版本/ABI/模型资产校验通过，可直接覆盖 1.0.0～1.8.3。**未做真机验收**：悬浮球在荣耀真机上的触摸/拖动、单击跳转、状态动画与观感仍需实测。

### Android v1.8.3 · 内置离线中文语音（Vosk）+ 语音引擎可选

- **为什么改**：v1.8.2 日志显示荣耀手机上系统 `SpeechRecognizer` 报 `错误码 11（ERROR_SERVER_DISCONNECTED）` 与 `错误码 8（ERROR_RECOGNIZER_BUSY）`，并“启动超时 / 多次重连仍未成功”——该 ROM 没有可用的系统语音识别服务，继续重建系统识别器无法解决。
- **内置离线中文识别**：新增 `VoskVoiceRecognizer`（实现统一 `LiveVoiceInput` 接口），通过 `com.alphacephei:vosk-android:0.3.75` 与 assets 内置的 `vosk-model-small-cn-0.22.zip.001~.003` 三分卷（合计 43,898,754 字节，运行时按顺序拼接成完整 zip 流；解压约 68MB，Apache-2.0）做 16kHz 单声道流式识别：首次使用解压到 `filesDir/vosk-model-small-cn-0.22` 并打版本标记，之后复用内存 `Model` 秒开；100ms 分块 `acceptWaveForm`，未断句持续回传 partial（边说边做），Vosk 自动断句后回传 final；`pause/resume` 真正停止/重建 `AudioRecord` 释放麦克风；启动失败、读取失败、模型损坏均自动重试并回传明确文案；所有回调带 generation 校验。
- **文本整理**：新增 `VoskTextNormalizer`，把 Vosk 中文按词空格合并成自然中文指令（如「打 开 微 信」→「打开微信」），中英混排去多余空格、保留英文单词间空格，解析 `text` / `partial` JSON 容错。
- **设置与持久化**：新增 `LiveVoiceEngine`（`OFFLINE`「内置离线中文（推荐）」默认、`SYSTEM`「系统语音（兼容）」），`AppSettings.liveVoiceEngine` + `SettingsStore` 持久化；设置页「实时互动」新增双卡片引擎选择与说明。`LiveController` 按引擎创建识别器；离线模式只检查麦克风权限、不检查 `SpeechRecognizer.isRecognitionAvailable`；切回系统语音时仍走原有 `ContinuousVoiceRecognizer`。
- **体积与兼容性**：`android/app/build.gradle.kts` 升级 `versionCode 15` / `versionName 1.8.3`，引入 Vosk 依赖，`ndk.abiFilters = arm64-v8a / armeabi-v7a`，`jniLibs.useLegacyPackaging = true`；release APK 约 60.5MB（含 42MB 模型与双 ABI `libvosk.so` / `libjnidispatch.so`），最低仍为 Android 8.0（API 26）。
- **测试与构建**：新增 `LocalVoiceV183Test` 4 项（默认引擎与可选值、`sanitized` 保留引擎、中文去空格/中英混排/标点整理、partial/final JSON 解析容错），合计 **27 个测试类 / 275 项全部通过**；Lint 0 错误（`ObsoleteSdkInt` 既有警告 + `ChromeOsAbiSupport` 说明性警告，因主动只保留手机 ABI）；debug/release APK 构建、v2 签名与版本清单校验通过。**未做真机与真实 API Key 验收**：离线模型识别准确率、首次解压耗时、后台切 App 收音仍需荣耀真机实测；Vosk 小模型对长指令/专有名词准确率有限（WER 约 23%）。

### Android v1.8.2 · 实时语音收音修复 + Skydive 云朵核心

- **语音“听不进去”修复**：清单新增 `FOREGROUND_SERVICE_MICROPHONE`，`AgentForegroundService` 声明 `specialUse|microphone` 并在实时真正开麦时才升级为麦克风前台服务类型（API 30+ 且已授权），切到其他 App 后不再被系统静默掐断麦克风；静音/停止时降级回 `specialUse`。
- **识别器重建与三段看门狗**：`ContinuousVoiceRecognizer` 固定 `zh-CN` 与更短停顿参数；`CLIENT/BUSY/AUDIO/网络/未知` 错误不再复用旧实例，直接销毁重建并按错误类型退避；启动 4.5 秒、收音 9~12 秒、结束说话后 4.5 秒不出结果都会自动重建；TTS 暂停时释放识别器、恢复时新建，杜绝国产 ROM 上 `cancel()` 后复用卡死；所有回调带 generation 校验。
- **状态真实与可诊断**：`LiveUiState` 新增 `micListening`（真实就绪）与独立 `micError`；单键语音按钮在「开启语音 / 开麦 / 重连语音 / 静音」间切换，错误会在状态卡与 HUD 明确显示原因和错误码；TTS 用 utteranceId 校验当前播报并加 8~20 秒超时兜底，避免一直卡在“正在播报”听不见用户。
- **Skydive 风格云朵 UI**：主界面 172dp 待机云朵、运行态 168dp 居中大云朵，HUD 左侧 30dp 云朵状态灯；8 瓣浅蓝渐变云朵 + 深蓝圆角播放核心、双层高光描边、柔光外晕与小光点，对齐参考图；**倾听/播报只做呼吸式微放大/微缩小（播报转紫），连接/思考/执行整朵云持续旋转**；暂停/出错分别切换灰蓝暂停条与红色警示。
- **测试与构建**：版本升至 `versionCode 14` / `versionName 1.8.2`；新增 `LiveVoiceV182Test` 6 项（呼吸/旋转参数、状态字段、恢复策略与看门狗边界），合计 **26 个测试类 / 271 项全部通过**；Lint 0 错误（1 个既有 `ObsoleteSdkInt` 警告）；debug/release APK 构建、v2 签名与版本清单校验通过；未做真机与真实 API Key 验收，Windows 待同步。

### Android v1.8.1 · 正常 API 单路线 + Skydive 双态动效 + 思考闭环优化

- 底部「实时」标签保留待机页 LiveOrb、运行态状态卡、实时记录与底部快速指令输入栏；待机页改为单条「当前接口 · 正常 API 极速循环」信息卡（当前接口备注 / 模型 / 视觉状态），不再有双路线卡片与 Realtime 配置入口。
- **只走正常 API**：实时互动固定复用当前生效的 OpenAI 兼容接口、Base URL、Key 与视觉模型（快速/便宜两套 API 手动切换后随之切换）；删除 Realtime WebSocket 客户端与 OkHttp 依赖，旧 Realtime 设置仅兼容读取并归一为正常 API。
- **倾听 / 干活双态动效**：倾听为蓝色同心涟漪 + 7 根对称声波柱 + 慢速轨道光点（播报转紫）；干活为高速彗尾星环 + 雷达扫描楔形 + 三条倾斜轨道粒子 + 旋转菱形脉冲核心 + 外圈刻度；待机 / 暂停 / 出错各有静态变体；可拖动 HUD 状态灯同步双态切换，状态胶囊显示「倾听中 / 干活中 / 已暂停 / 需处理」。屏幕标注（`annotate`：圆圈/方框/箭头/标点 + 文字，1.2–8 秒自动消失）保留。
- **运行思考优化**：实时模式改用精简专用系统提示词（约 1400 字，不再拼接完整通用提示词）；当前提示只带最近 8 条单行 ≤150 字动作与 ≤2600 字压缩反馈；步进间隔压到 ≤120ms、无步数上限、不自动回桌面、强制视觉；动作后先短等再每 55ms 轮询控件树，界面变化后留 45ms 尾停顿立即继续（打开应用/网页最多等 720ms，无可读控件树的游戏/画布只做起始短等待），网络/限流错误 350ms 起短退避（最多 2 次）。
- **语音与输入**：系统 SpeechRecognizer 持续 partial 识别，临时结果稳定约 480ms 先提交执行，最终结果差异大时自动打断重规划；TTS 播报时暂停收音；短句「停止/暂停/继续/清除标注/静音」作为会话命令；底部快速文字输入随时打断。
- 新增 `LiveOptV181Test` 10 项并更新 `LiveRealtimeV180Test` 为 7 项，合计 **25 个测试类 / 265 项全部通过**；Lint 0 错误（1 个既有 `ObsoleteSdkInt` 警告）；debug/release APK 构建、v2 签名与版本清单校验通过；未做真机与真实 API Key 验收，Windows 待同步。

### Windows v1.7.0 · 判别逻辑重写

- 控件树 **BFS 广度优先 + 交互控件加权**，最多 60 条、深度 ≤8、约 1.1 秒预算；每行输出 `中心(cx,cy)` 与禁用标记。
- 新增 `DecisionPolicy` 纯逻辑模块：点击自动校准、最近控件提示、标题+控件树+截图 SHA-256 联合指纹、重复/循环保护、按动作自适应的最短停顿。
- 动作从 20 个扩展到 21 个：新增 `hold_and_click`，支持 `right_click`/`middle_click`/`hold_click`/`key_click`/`wait_until` 等别名，`wait` 支持条件等待。
- 重写系统提示词为明确的「观察 → 判断加载/弹窗 → 选最可靠动作 → 动手前自检 → 动手后核对 → 失败复盘」框架。
- 7 项新测试，全套 **63 项通过 / 0 失败**。

完整说明与真机验收建议见 [windows/README.md](windows/README.md)。

### Android v1.7.0 · 判别逻辑与 Windows 对齐

- 新增 `core/DecisionPolicy.kt` 与 `DecisionLoopGuard`：点击自动校准（≤18 像素）、命中最小控件 / 80 像素内最近控件反馈、控件树 + 截图 SHA-256 联合界面指纹、重复无效动作第 2 次提醒 / 第 3 次阻止、A-B-A-B 两步循环提醒、按动作自适应最短停顿。
- 观察层改为 BFS 广度优先 + 交互控件优先排序，控件模型增加 `enabled` 字段，禁用控件行尾标注 `[禁用]`；仍保留 90 条 / 900 visited / 深度 40 的 Android 预算。
- `wait` 支持条件等待 `until_text` / `until_app`、`timeout_ms`（200~15000，默认 8000）与 `poll_ms`（100~1500，默认 250），出现即继续、超时给出换方法提示。
- AgentEngine 闭环重写：每轮统一计算界面指纹，设备动作执行前校准与防重复拦截，执行后把校准说明 / 点击落点 / 失败原因回传模型；按动作自适应停顿（打开应用 ≥0.8 秒、打开网页 ≥0.9 秒、点击/滚动 ≥0.16~0.18 秒，用户设置值更高则取更高）。
- 系统提示词重写为六步决策流程，并补充「坐标与点击精度」「思考、停顿与验证节奏」两节；保留 Android 多指 `combo`、`multi_tap` 与 15 秒限制说明。
- 新增 `DecisionLogicV170Test` 16 个用例；全套 **23 个测试类 / 248 项通过 / 0 失败**；Lint 0 错误（1 个既有 `ObsoleteSdkInt` 警告）；debug/release APK 构建与签名校验通过（尚未真机验收）。

完整说明与真机验收建议见 [android/README.md](android/README.md)。

## 安全与隐私

- API Key 只保存在本机：Windows 使用 DPAPI 加密存储，Android 使用 Keystore；仓库中**不包含**任何 API Key、DPAPI 密文、`local.properties`、签名密钥或用户对话数据。
- 截图、控件文本、任务历史都保存在本地数据目录；发送给模型的内容仅限完成任务所需上下文。
- 涉及删除、支付、发送、系统设置等敏感操作按策略二次确认，请勿用本工具执行违法违规或违反平台/游戏用户协议的自动化。
- 发现安全问题请按 [SECURITY.md](SECURITY.md) 私下联系维护者，不要在公开 Issue 粘贴密钥或个人数据。

## 上架发布检查清单

- [x] Windows 源码、测试、构建脚本与文档
- [x] Android 源码、Wrapper 与离线可复现的 Gradle 工程
- [x] CI 工作流（Windows 构建+测试、Android 单元测试）
- [x] `.gitignore` 排除构建产物、日志、本机数据与签名材料
- [x] `LICENSE` / `CHANGELOG` / `SECURITY` / `CONTRIBUTING` / Issue & PR 模板
- [x] 由柯拉松（Corazon）创建 GitHub 仓库并推送 `main` 分支
- [x] 建立 Release：`windows-v1.7.0`、`android-v1.7.0`、`v1.7.0` 汇总版，上传 Windows 应用包 / Android APK / 源码包与 SHA-256 校验值
- [x] 发布 Android v1.8.0：实时互动模式 APK 与源码包
- [x] 发布 Android v1.8.1：正常 API 单路线 + Skydive 双态动效 + 思考闭环优化 APK 与源码包
- [x] 发布 Android v1.8.2：实时语音收音修复 + Skydive 云朵核心 APK 与源码包
- [x] 发布 Android v1.8.3：内置离线中文语音（Vosk）+ 语音引擎可选 APK 与源码包
- [x] 发布 Android v1.8.4：星轨悬浮球 UI（倾听呼吸 / 思考星轨旋转）APK 与源码包
- [x] 发布 Android v1.8.5：前端减法 + 星空星轨悬浮球控制面板 + 豆包流式语音/语音打断/屏幕纠错 APK 与源码包
- [x] 发布 Android v1.8.6：清空对话/工作模式顶层欢迎区（去掉个人观察报告与 API/无障碍/后台守护卡片）APK 与源码包
- [x] 发布 Android v1.8.7：重做播报期间语音打断（AEC 权限、TTS onStart 启动监听、分位阈值与短窗口触发）APK 与源码包
- [x] 发布 Android v1.8.8：阶段状态可视化（准备中保持呼吸、真正请求大模型才快转，文案显示还没开始思考/大模型思考中）APK 与源码包
- [x] 发布 Android v1.8.9：星轨球常驻阶段文字、整句语音识别后执行（去掉半句提前动手）、左右滑动切换对话/工作模式 APK 与源码包

## 作者与许可证

**柯拉松（Corazon）** — 独立开发者，项目创建者与维护者。

[MIT](LICENSE) © 2026 柯拉松（Corazon）