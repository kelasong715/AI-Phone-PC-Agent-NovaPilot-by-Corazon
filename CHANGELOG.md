# AI 手机 / 电脑操控助手（NovaPilot）变更记录｜柯拉松（Corazon）制作

本项目从 Windows 与 Android 双端分别迭代后合并为单仓库。版本号按端独立演进：同一功能以先落地的端为准，另一端在后续版本对齐。

## [Android v1.8.9] — 2026-12-22

### 星轨球常驻阶段文字 + 整句语音识别后执行 + 左右滑动切换模式

- `core/LiveModels.kt`：`LiveUiState` 新增 `stageLabelTitle` 与 `stageLabelDetail`，覆盖正在听/播报/准备中（还没开始思考）/大模型思考中/执行动作/等你确认/已暂停/出错了，细节含「听到：…」、当前动作、错误原因与打断提示。
- `accessibility/LiveHudOverlay.kt`：新增 226×46dp `StageLabelView` 两行文字牌，贴在星轨球下方、不拦截触摸、随球拖动、靠底自动放到球上方；渲染时按阶段切换强调色；预分配 `TextPaint` 避免 onDraw 分配。
- `app/LiveController.kt`：移除 `VOICE_PROVISIONAL` 与 480ms 半句防抖提交逻辑；`handleVoicePartial` 只更新 `lastPartial` 给阶段文字显示「听到：…」；`handleVoiceFinal` 才按整句提交指令或执行短命令；`submitInstructionInternal` 去掉 provisional 参数。`ui/SettingsScreen.kt` 文案改为「持续语音监听（整句识别后执行）」。
- `core/Models.kt` / `ui/ChatScreen.kt`：新增 `ModeSwipe.targetMode`，消息区/空白区支持横向滑动（72dp 阈值）在对话模式与工作模式间切换；任务或回复运行中沿用原有禁止切换提示。
- 单测：新增 `V189StageUiTest` 4 项（阶段文字与滑动方向/阈值）。
- `android/app/build.gradle.kts`：`versionCode 21` / `versionName 1.8.9`。
- 文档同步更新 README、ANDROID_SYNC、android/README.md，并新增 `android/质量核查报告-v1.8.9.md`。

### 测试与构建

- `testDebugUnitTest lintDebug assembleDebug assembleRelease` 成功；**32 个测试类 / 297 项通过 / 0 失败 / 0 跳过**；Lint 0 错误 / 2 个说明性警告（`ObsoleteSdkInt`、`ChromeOsAbiSupport`）。
- release APK `60,953,133` 字节 SHA-256 `481da68b40aa27830bbc493d3db0d33375601e4102b21a7c85c8495db4b29a0e`；debug APK `67,689,585` 字节 SHA-256 `ead5a20e3b936c2cfed4639980380be695131675d33f18c85b80488024c18c86`；v2 签名与 1.0.0～1.8.8 同一证书。
- **未做真机验收**：开发环境没有安卓真机/模拟器；语音打断沿用 v1.8.7 逻辑，豆包 API Key 未提供未做云端联调。

## [Android v1.8.8] — 2026-12-22

### 阶段状态可视化：准备中 ≠ 大模型思考中

- `core/Models.kt`：`TaskPhase` 新增 `PREPARING`（准备中），`isActive` 包含它。
- `core/LiveModels.kt`：`LivePhase` 新增 `PREPARING`；`visualMode` 中 `PREPARING` 映射为 `LISTENING`（呼吸），只有 `THINKING/ACTING/CONNECTING` 才是 `WORKING`（快转）；`overlayTitle` 准备中文案「已收到，正在读取屏幕（还没开始思考）…」、思考中文案「大模型思考中…」；`canInterrupt` 包含 `PREPARING`。
- `core/AgentEngine.kt`：任务启动、每轮读屏前、动作后等待界面变化前、视觉回退重新读屏前均发 `TaskPhase.PREPARING`（含「还没开始思考」）；真正调用 `callModelWithRetry` 前一刻才发 `TaskPhase.THINKING`「大模型思考中…」；解析失败重试与等待心跳保持 `THINKING`。
- `app/LiveController.kt`：`submitInstructionInternal` 初始阶段由 `THINKING` 改为 `PREPARING`，状态文案「已收到，正在读取屏幕（还没开始思考）…」；`onPhase` 映射 `TaskPhase.PREPARING -> LivePhase.PREPARING`；恢复默认阶段与打断后文案同步适配。
- `accessibility/LiveHudOverlay.kt`：`resolveMode` 将 `LISTENING/PREPARING/IDLE` 都映射为呼吸态 `OrbMode.LISTENING`，`THINKING/ACTING` 等才切快速旋转；无障碍描述同步更新。
- `ui/LiveScreen.kt`：顶部 Pill 与 `ActiveStatusCard` 改为按 `state.phase` 显示（`PREPARING`「已收到 · 准备中」、`THINKING`「大模型思考中」等）；`LiveOrb` mode 与 `livePhaseColor` 支持 `PREPARING`。
- `service/AgentForegroundService.kt`、`accessibility/FloatingControlOverlay.kt`、`ui/ChatScreen.kt`：映射与文案支持 `PREPARING`（「已收到 · 准备中」/「正在读取屏幕，还没开始思考…」）。
- 单测：`AgentEngineTest` 更新旧首阶段断言并新增「读屏保持 PREPARING、调用模型时已切 THINKING」顺序测试；新增 `V188PhaseTest` 3 项。
- `android/app/build.gradle.kts`：`versionCode 20` / `versionName 1.8.8`。
- 文档同步更新 README、ANDROID_SYNC、android/README.md，并新增 `android/质量核查报告-v1.8.8.md`。

### 测试与构建

- `testDebugUnitTest lintDebug assembleDebug assembleRelease` 成功；**31 个测试类 / 293 项通过 / 0 失败 / 0 跳过**；Lint 0 错误 / 2 个说明性警告（`ObsoleteSdkInt`、`ChromeOsAbiSupport`）。
- release APK `60,951,449` 字节 SHA-256 `e48bc7541f33a5f763fd9cb7bf77fce8cab74ad0f5fcdbbd1fa715a29bd0cf42`；debug APK `67,685,909` 字节 SHA-256 `64efc6a4b69c95fea0e8d91e29a3bf942f14d1a952d5615b0719c42fbbe9e8ad`；v2 签名与 1.0.0～1.8.7 同一证书。
- **未做真机验收**：开发环境没有安卓真机/模拟器；语音打断沿用 v1.8.7 逻辑，豆包 API Key 未提供未做云端联调。

## [Android v1.8.7] — 2026-12-21

### 修复播报期间语音打断不生效

- `AndroidManifest.xml`：新增 `android.permission.MODIFY_AUDIO_SETTINGS`，保证 `AcousticEchoCanceler` / 音频效果在荣耀等机型可正常创建。
- `app/LiveController.kt`：
  - 播报语音打断监听改到 TTS 的 `onStart` 回调里启动（此前在 `speak()` 里立即启动，TTS 引擎启动慢时预热期没有回声，会把开头播报误判或阈值失真）；`onStart` 还会校验当前 utterance 是否已结束，避免已打断后把状态改回播报中。
  - 新增会话内一次性的「播报语音打断已就绪」日志，附带回声消除是否可用与触发阈值，方便真机确认监听确实在工作。
- `core/BargeInDetector.kt`：重写监听逻辑：
  - 跳过 RMS<220 的静音段再校准（最长等待 1400ms，至少 4 个 100ms 窗口），避免 TTS 真正出声前的静音被当成底噪；
  - 预热底噪从「最大值」改为 60 分位，阈值 `max(800, 底噪×1.65)` 且封顶 6500；
  - 连续 2 个 100ms 窗口超过阈值即触发（能捕捉「停」等短命令），保留最近 6 个窗口（约 600ms）预卷；
  - 触发后先停止并释放监听 AudioRecord，再回调 `onDetected`，避免与恢复的 ASR 抢麦；
  - AEC 改到主线程创建；`stop()` 同步 stop+release；`onMonitorReady` 回调阈值与 AEC 状态。
- `V187BargeInTest.kt`：新增 5 项阈值计算单测（空样本/安静底噪/分位不被峰值拉高/高底噪封顶/单样本边界）。
- `android/app/build.gradle.kts`：`versionCode 19` / `versionName 1.8.7`。
- 文档同步更新 README、ANDROID_SYNC、android/README.md，并新增 `android/质量核查报告-v1.8.7.md`。

### 测试与构建

- `testDebugUnitTest lintDebug assembleDebug assembleRelease` 成功；**30 个测试类 / 289 项通过 / 0 失败 / 0 跳过**；Lint 0 错误 / 2 个说明性警告（`ObsoleteSdkInt`、`ChromeOsAbiSupport`）。
- release APK `60,951,773` 字节 SHA-256 `8c83644c9725ec23ff2527b61fa4ce47ea20086b4137376a7754e734389650a5`；debug APK `68,080,983` 字节 SHA-256 `f8618991f2fd12a570f49276eeded863ac7c2d1d0de15a2458e7f57485fcc244`；v2 签名与 1.0.0～1.8.6 同一证书。
- **未做真机验收**：开发环境没有安卓真机/模拟器，语音打断仍需在荣耀手机上实测；豆包 API Key 未提供，豆包云端 ASR 未端到端联调。

## [Android v1.8.6] — 2026-12-21

### 调整 / 清空对话模式与工作模式顶层欢迎区

- `ui/ChatScreen.kt`：
  - **对话模式**无消息且未生成时不再渲染 `ChatWelcomeContent`（移除 StarLogo/标题、模型 API 未配置提示条、「生成个人观察报告」入口、记忆统计卡与推荐问题），改为纯空白区域；正在生成回复时仍显示 `ChatGeneratingPlaceholder`。
  - **工作模式**无消息时不再渲染 `WelcomeContent`（移除 StarLogo/标题、「模型 API / 无障碍 / 后台守护」三行状态卡与推荐任务），改为纯空白区域；已有会话消息、`ActiveTaskStrip` 与 `InputBar` 保持不变。
  - 删除不再使用的 `WelcomeContent`、`ChatWelcomeContent`、`Suggestion`/`SuggestionCard`、`welcomeSuggestions`/`chatSuggestions`、`ChatMemoryTile`、`ReadinessRow`/`ReadinessDivider`、`startUserReport()`、`memoryStats` 与 `accessibilityConnected` 参数；后端 `generateUserReport()` 与 `MemoryDigestBuilder` 保留。
- `ui/NovaRoot.kt`：移除 `ChatScreen` 不再需要的 `accessibilityConnected` 实参。
- `android/app/build.gradle.kts`：`versionCode 18` / `versionName 1.8.6`。
- 文档同步更新 README、ANDROID_SYNC、android/README.md，并新增 `android/质量核查报告-v1.8.6.md`。

### 测试与构建

- `testDebugUnitTest lintDebug assembleDebug assembleRelease` 成功；**29 个测试类 / 284 项通过 / 0 失败 / 0 跳过**；Lint 0 错误 / 2 个说明性警告（`ObsoleteSdkInt`、`ChromeOsAbiSupport`）。
- release APK `60,949,721` 字节 SHA-256 `a8f6579c67d6856c69adb7aac70d89ae5874b70f7e683436d5704c5322d9fc6d`；debug APK `67,683,425` 字节 SHA-256 `8fba23cc4dbd39fa30bba53dba420ff21e6b67296f858c28da3b8ff1b2361a9f`；v2 签名与 1.0.0～1.8.5 同一证书。
- **未做真机界面验收**：开发环境没有安卓真机/模拟器，留空后的布局观感需在荣耀手机上确认；v1.8.5 的豆包语音/打断/屏幕纠错未真机验收与云端联调的限制仍适用。

## [Android v1.8.5] — 2026-12-21

### 新增 / 前端减法、星空星轨悬浮球控制面板、豆包流式语音、语音打断与屏幕纠错

- **全应用前端减法（功能不变）**：此前已把全局卡片/状态胶囊/底部导航变扁平，精简聊天欢迎页、实时页、操控中心、资源库与设置页；本轮继续清理 `ui/SettingsScreen.kt` 剩余 `SectionHeader` 副标题（空副标题不再渲染），并将 `LiveSettingsCard` 整段重写为极简卡片（无标题长说明，三引擎 Compact 选择，选中豆包时显示 API Key 密码输入与预填地址说明）。
- **星轨悬浮球视觉升级** `accessibility/LiveHudOverlay.kt`：72dp 窗口（x=4dp / y=30dp），加入星空底、星尘、十字星芒、日冕、多层径向渐变中心星体与高光、三条椭圆星轨彗尾 SweepGradient 亮弧、轨道星尘、卫星拖尾与星芒，前半圈压在星体前；`ui/LiveScreen.kt` 大球同步升级。
- **星轨动效语义** `core/LiveModels.kt`：`LiveOrbMotion` 改为倾听也慢转（12s/16s/20s、正反交替），播报 9s/12s/15s 略快，思考仍为 2s/3s/4s 快转；倾听呼吸 0.94–1.05（1800ms）、播报 0.95–1.06（1300ms）；`ringRotationDegrees` 增加可选 `speaking` 参数；`LiveScreen` 时钟改为 720000ms 公倍数。
- **点击悬浮球展开控制面板**：`Callbacks` 改为 `onTogglePause / onStopLive`；单击不再发 `EXTRA_OPEN_LIVE` 跳 App，而是在球下展开 108×88dp 深色玻璃面板（暂停/继续、停止，8s/14s 自动收起）；`NovaAccessibilityService` 接线到 `pauseOrResumeLive()` 与 `stopLive(...)`。
- **豆包流式语音识别**：`core/LiveModels.kt` 新增 `LiveVoiceEngine.DOUBAO` 与预填常量（`wss://openspeech.bytedance.com/api/v3/speech-to-text/realtime`、`seed-asr-realtime-2.0`、`delay=high`、16k、VAD 800ms）；新增 `core/DoubaoVoiceRecognizer.kt`（OkHttp WebSocket、`X-Api-Key` 握手、`session.create`、`input_audio_buffer.append`、partial/completed/error/closed、重试 2 次、鉴权失败 `onFatal`、`pause/resume/stop/restart/resumeWithPreroll`）；`AppSettings.liveDoubaoApiKey/liveDoubaoConfigured`、`SecretVault.KEY_SPEECH_SECRET`、`SettingsStore` 保存/读取；`LiveController` 新增有效引擎解析与回退（未填 Key 或 `onFatal` 时当前会话自动回退离线，不改设置）；设置页新增豆包选项与 Key 输入。
- **屏幕内容纠错**：新增 `core/ScreenContextCorrector.kt`（动作语境窗口 + 同音/编辑距离、停用词、量词保护、ICU 拼音转换）与 `accessibility/ScreenTextCollector.kt`（BFS 收集可见短文本）；`LiveController` 每 800ms 刷新屏幕词表，partial/final 先纠错（「一家」→「李嘉」），变化时日志提示。
- **语音打断 TTS**：新增 `core/BargeInDetector.kt`（`VOICE_COMMUNICATION` + AEC/降噪、700ms 预热测回声峰值、阈值 `max(2600, echoPeak×1.75)`、连续 3 个 100ms 窗口、500ms 预卷）；`LiveVoiceInput.resumeWithPreroll`、`VoskVoiceRecognizer` 预卷喂入；`LiveController` 播报时启动打断监听而非只暂停收音，触发后停 TTS、恢复收音并带预卷，另加 3.5 秒 TTS 回声文本护栏（长句重合丢弃，短命令放行）；`submitInstructionInternal`/`pauseLive` 开头立即打断 TTS。
- **构建配置**：`versionCode 17` / `versionName 1.8.5`；新增 `com.squareup.okhttp3:okhttp:4.12.0`（仅豆包流式语音 WebSocket 使用）。

### 测试与构建

- 更新 `StarOrbitV184Test`、`LiveVoiceV182Test`、`LocalVoiceV183Test`；新增 `V185FeatureTest` 5 项（豆包配置默认值/sanitize、屏幕纠错「一家→李嘉」、普通短语/量词保护、已正确文本不变、候选提取与 Levenshtein）；合计 **29 个测试类 / 284 项通过 / 0 失败 / 0 跳过**。
- 执行 `testDebugUnitTest lintDebug assembleDebug assembleRelease` 成功；Lint 0 错误 / 2 个说明性警告（`ObsoleteSdkInt`、`ChromeOsAbiSupport`）；修复本轮新增的 2 条 `DrawAllocation`（`onDraw` 复用成员数组）；release APK `60,959,557` 字节 SHA-256 `e47cab9ebf321a781c9f8649deccd4ebd25af0929bd8422ffafbf249b595974c`，debug APK `67,701,569` 字节 SHA-256 `c09aeb4d3dbcf7f8a89e46598924513503c1c478c8e8d81f1e920765a870256a`；v2 签名与历史版本同一证书。
- **未做真机验收，且用户尚未提供豆包 API Key**：悬浮球星空观感与点击面板、豆包 WebSocket 云端识别、语音打断阈值（回声误触发/打断灵敏度）、无障碍屏幕纠错实际效果均需在荣耀真机上实测；豆包不可用时自动回退离线为合理默认实现。

## [Android v1.8.4] — 2026-12-21

### 重做 / 实时悬浮 UI 改为「星球 + 星轨」小球，不再使用对话框式面板

- `accessibility/LiveHudOverlay.kt` 整文件重写：
  - 去掉顶部 372dp 宽圆角面板、标题/副标题/识别文字/延迟/Token、开麦/暂停/停止/允许/拒绝按钮行 —— **不再有任何对话框、胶囊或文字窗格**。
  - 新悬浮层是一个 `64dp × 64dp` 全透明窗口（`TYPE_ACCESSIBILITY_OVERLAY`），只用 Android Canvas 自绘：中心一颗径向渐变星球（球体高光 + 亮边），外圈 3 条不同倾角（-24° / 42° / 84°）的椭圆星轨，每条星轨带卫星光点与尾迹点；窗口默认贴在**左上角**（x=8dp，y=40dp，每次开始实时互动自动回到左上角）。
  - **动画语义**：倾听/接收语音时星轨全部静止，整颗星球+星轨按 `LiveOrbMotion` 做呼吸式放大缩小（悬浮球因尺寸小把幅度放大 1.9 倍，0.92～1.07；播报转紫且呼吸更快）；连接/思考/执行（`WORKING`）时三条星轨以 **2s / 3s / 4s** 周期、正反交替相对旋转（`ringRotationDegrees`），同时只保留极轻呼吸；暂停为灰蓝静止 + 中心暂停条；出错/待确认分别为红橙/琥珀脉冲 + 感叹号（待确认提示点击打开实时页）。
  - **交互**：整颗悬浮球可单指拖动（自动限制在屏幕内，不拦截窗外触摸），单击 `performClick()` 打开 App 并跳到「实时」标签页（`MainActivity` 新增 `EXTRA_OPEN_LIVE` 与 `onNewIntent` 处理，`NovaRoot` 增加 `openLiveRequest` 参数）；控制按钮仍保留在实时页面与通知栏动作中。
  - 全屏透明 `AnnotationCanvasView` 标注层（圆圈/方框/箭头/标点 + 文字气泡）保留，独立于悬浮球，不拦截触摸。
- `ui/LiveScreen.kt`：`LiveOrb` 从 8 瓣云朵重绘为同款「星球 + 三条椭圆星轨」核心（172dp 待机 / 168dp 运行态），倾听呼吸缩放（星轨静止）、干活星轨相对旋转（2s/3s/4s），播报转紫更快；移除云朵路径、播放三角与周围光点，保留暂停条/出错感叹号；同步更新实时页文案为「星球星轨 · 倾听呼吸 · 思考星轨旋转」。
- `core/LiveModels.kt`：`LiveOrbMotion` 新增 `WORKING_ORBIT_PERIODS_MS = [2000, 3000, 4000]`、`ORBIT_RING_COUNT = 3` 与纯函数 `ringRotationDegrees(mode, elapsedMs, ringIndex)`：仅 `WORKING` 旋转，三条星轨速度不同、方向 +/− 交替，`LISTENING/IDLE/PAUSED/ERROR` 恒为 0；原有呼吸周期/缩放常量保持不变。
- `accessibility/NovaAccessibilityService.kt`：`LiveHudOverlay.Callbacks` 精简为 `onOpenLive()`，单击悬浮球通过 `Intent` 打开 `MainActivity` 并带 `OPEN_LIVE` extra。
- `app/LiveController.kt`、`ui/SettingsScreen.kt`：确认提示与实时设置说明同步改为星轨悬浮球/实时页操作说明。
- `android/app/build.gradle.kts`：`versionCode 16` / `versionName 1.8.4`。

### 测试与构建

- 新增 `StarOrbitV184Test` 3 项：倾听/待机/暂停/出错星轨恒不旋转；思考/干活三条星轨速度不同且方向交替（半周期 ±180°）；角度按周期无缝回绕、越界索引夹取、12s 公倍数循环归零；合计 **28 个测试类 / 278 项通过 / 0 失败 / 0 跳过**。
- 执行 `testDebugUnitTest lintDebug assembleDebug assembleRelease` 全部成功（BUILD SUCCESSFUL）；Lint 0 错误 / 2 个说明性警告（既有 `ObsoleteSdkInt` + 只保留手机 ABI 触发的 `ChromeOsAbiSupport`）；release APK `60,541,838` 字节 SHA-256 `c3f3141900f6d7d73d2f4dbce75545d887f55aa01e27d4b4689af13ea7939f2a`，debug APK `67,687,321` 字节 SHA-256 `ab0edd96161486913e09b589e0b5539c1faaa51f2f2541e8814d56b2ef3f121c`；已校验 versionCode/versionName、ABI 原生库与模型分卷、v2 签名。
- **未做真机验收**：悬浮球在荣耀真机上的实际触摸/拖动、快捷单击跳转实时页、不同状态动画切换与视觉观感仍需真机确认。

## [Android v1.8.3] — 2026-12-21

### 新增 / 内置离线中文语音（Vosk），解决国产 ROM 系统语音错误码 8/11

- **问题定位**：v1.8.2 真机日志显示系统 `SpeechRecognizer` 依次报「启动超时」「错误码 11（`ERROR_SERVER_DISCONNECTED`）」「错误码 8（`ERROR_RECOGNIZER_BUSY`）」「多次重连仍未成功（错误码 11）」。荣耀等国产 ROM 没有可用的系统语音识别服务，继续重建系统识别器无法解决。
- `core/LiveVoiceInput.kt`（新增）：统一语音识别接口（`start/restart/pause/resume/stop`），`VoskVoiceRecognizer` 与 `ContinuousVoiceRecognizer` 共同实现。
- `core/VoskVoiceRecognizer.kt`（新增）：内置 Vosk 离线中文识别器。assets 内置 `vosk-model-small-cn-0.22.zip.001~.003` 三分卷（每卷 14,632,918 字节，合计 43,898,754 字节，运行时用 `SequenceInputStream` 按顺序拼接成完整 zip 流；解压约 68MB），首次使用时在单线程 `nova-vosk-prep` 解压到 `filesDir/vosk-model-small-cn-0.22` 并写入 `.nova-model-ready` 版本标记，之后复用内存 `Model` 秒开；16kHz 单声道 PCM16 `AudioRecord`（`VOICE_RECOGNITION` 失败回退 `MIC`），独立 `nova-vosk-audio` 线程每次读 1600 样本（100ms）调用 `acceptWaveForm`：未断句回传去重后的 partial（边说边做），Vosk 自动断句后回传 final；`pause/resume` 真正停止/重建 `AudioRecord` 释放麦克风；加载失败、启动失败、读取中断均带次数退避重试并回传明确文案；所有回调切回主线程并带 generation 校验。
- `core/VoskTextNormalizer.kt`（新增）：整理 Vosk 中文按词空格（CJK 之间、CJK 与拉丁/数字之间去空格，中文标点两侧去空格，保留英文单词间空格），解析 `text` / `partial` JSON 容错。
- `core/LiveModels.kt`：新增 `LiveVoiceEngine`（`OFFLINE`「内置离线中文（推荐）」/「离线中文」，`SYSTEM`「系统语音（兼容）」/「系统语音」）及说明文案。
- `core/Models.kt` + `data/SettingsStore.kt`：`AppSettings.liveVoiceEngine` 默认 `OFFLINE`，`live_voice_engine` 持久化并容错读取旧值。
- `app/LiveController.kt`：`voice` 改为 `LiveVoiceInput?` 并记录 `voiceEngineInUse`；`startVoice()` 按设置实例化 `VoskVoiceRecognizer` 或 `ContinuousVoiceRecognizer`，日志显示当前语音引擎；`start()` / `enableVoice()` 在离线模式只检查麦克风权限、不再检查 `SpeechRecognizer.isRecognitionAvailable`，仅 `SYSTEM` 模式检查系统服务；启动状态文案与语音日志区分离线/系统引擎；`stop()` 重置引擎记录。
- `ui/SettingsScreen.kt`：实时设置卡新增「语音识别引擎」双卡片选择（选中青色描边高亮）与说明，更新实时运行说明与持续语音监听描述。
- `android/app/build.gradle.kts`：`versionCode 15` / `versionName 1.8.3`；新增 `implementation("com.alphacephei:vosk-android:0.3.75")`；`ndk.abiFilters = arm64-v8a / armeabi-v7a`；`packaging.jniLibs.useLegacyPackaging = true`。
- `android/app/src/main/assets/vosk-model-small-cn-0.22.zip.001~.003`（新增）：Vosk 中文小模型（Apache-2.0），因 GitHub Git Blobs API 拒绝 43.9MB 单文件（422 input too large）而拆成 3 个 14,632,918 字节分卷，`VoskVoiceRecognizer` 运行时用 `SequenceInputStream` 按顺序拼接后解压。

### 测试与构建

- 新增 `LocalVoiceV183Test` 4 项：默认离线引擎与可选值、`sanitized` 保留引擎、中文去空格/中英混排/标点/英文空格整理、partial/final JSON 解析容错；合计 **27 个测试类 / 275 项通过 / 0 失败 / 0 跳过**。
- 执行 `testDebugUnitTest lintDebug assembleDebug assembleRelease` 全部成功（BUILD SUCCESSFUL）；Lint 0 错误 / 2 个说明性警告（既有 `ObsoleteSdkInt` + 因只保留手机 ABI 触发的 `ChromeOsAbiSupport`）；release APK `60,541,242` 字节 SHA-256 `7aefc977f3680f1f3083db109db32b13432accf3c29fcd99fe52b6bd6d0d5c04`，debug APK `81,655,757` 字节 SHA-256 `6dbbf9452226e2c62ce636a7f57b9841290e5b2864ae0c42a0042082989f93de`；已校验 versionCode/versionName、ABI 原生库（`libvosk.so` / `libjnidispatch.so`）与 assets 模型、v2 签名。
- **未做真机与真实 API Key 验收**：Vosk 小模型中文准确率（长指令/专有名词有限）、荣耀真机首次解压耗时、后台切 App 时 `AudioRecord` 收音、TTS 播报 pause/resume 需真机实测。新增 `android/THIRD_PARTY_NOTICES.md` 记录 Vosk / JNA / Apache-2.0。

## [Android v1.8.2] — 2026-12-21

### 修复 / 实时语音“听不进去”与后台麦克风被掐断

- `AndroidManifest.xml`：新增 `FOREGROUND_SERVICE_MICROPHONE` 权限；`AgentForegroundService` 改为 `android:foregroundServiceType="specialUse|microphone"`，同步更新 specialUse subtype 文案为「实时开麦时使用麦克风类型」。
- `AgentForegroundService.kt`：新增 `foregroundType` 与 `micForegroundActive`；`startForegroundCompat(notification, includeMic)` 用 `ServiceCompat.startForeground` 动态组合类型（API 34 含 `SPECIAL_USE`；API 30+ 且已授权时叠加 `MICROPHONE`）；`onCreate` 以 `specialUse` 启动，`collect` 按 `liveActive && settings.liveContinuousVoice && live.micEnabled && !live.micMuted && hasMicPermission()` 动态升级/降级，切到其他 App 继续说话时不再被系统按后台限制掐断麦克风。
- `core/ContinuousVoiceRecognizer.kt` 整文件重写：固定 `zh-CN`（同时写入 `EXTRA_LANGUAGE` / `EXTRA_LANGUAGE_PREFERENCE`，避免国产 ROM 默认英文导致中文不识别）；新增 `EXTRA_MAX_RESULTS=3` 与更短静音等待参数；`generation` 校验丢弃旧回调；`CLIENT/BUSY/AUDIO/NETWORK/语言/未知` 错误全部销毁并重建 recognizer，`NO_MATCH/SPEECH_TIMEOUT` 140ms 快速续听；`pause()` 销毁识别器、`resume()` 重建、新增 `restart()`；新增启动 4.5 秒、收音/进度 12 秒、说话中 9 秒、结束说话后 4.5 秒看门狗；无权限/无系统语音服务给出明确诊断。
- `core/LiveModels.kt`：`LiveUiState` 新增 `micListening`（实际是否就绪）与 `micError`（语音通道诊断，不覆盖任务 `error`）；新增 `LiveOrbMotion`、`VoiceErrorKind`、`VoiceRecoveryPolicy`（重建/清错/停听判断、退避延迟、错误文案与四段看门狗常量）。
- `app/LiveController.kt`：`onListeningChanged` 只更新 `micListening`，不再把 `micEnabled` 粘滞为 true；语音错误写 `micError` 并置 `micListening=false`；`enableVoice()` 未就绪且未播报时 `restart()` 否则 `resume()`；`toggleMic()` 支持未开启/静音时开麦、未就绪时立即重连、正常时静音；启动无系统语音服务时写入 `micError`；`stop()` 清理语音状态；TTS 记录 `currentUtteranceId`，`UtteranceProgressListener` 覆盖 `onStop` 与双 `onError`，`finishSpeaking(utteranceId)` 只接受当前 utterance，`speak()` 设置 8～20 秒时长看门狗，避免 TTS 不回调导致永久暂停收音。

### 重做 / Skydive 云朵核心 UI 与动效

- `ui/LiveScreen.kt`：`LiveOrb` 重写为参考上传图的 8 瓣浅蓝渐变云朵/花朵（极坐标轮廓 `r=R*(0.88+0.10*cos(8θ)+0.018*cos(4θ))` + 中点二次贝塞尔平滑）+ 双层外光晕 + 双层高光描边 + 内部深蓝圆角播放三角 + 周围浅蓝光点；**倾听仅呼吸式微放大/微缩小（1500ms，0.96～1.035，不旋转）**，**干活（连接/思考/执行）整朵云 2400ms 持续旋转**，播报转紫且呼吸略快（1150ms，0.97～1.055），待机轻呼吸、暂停缩 0.94 显示暂停条、出错红橙警示色 + 感叹号；`ActiveStatusCard` 改为居中 168dp 大云朵 + 状态胶囊 + 居中状态文字，去掉横向小圆球；底部只保留一个主麦克风按钮（语音已关闭/开启语音/开麦/重连语音/静音）+ 黄色 `micError` 诊断条；待机页云朵 172dp；顶部副标题改为「Skydive 风格云朵 · 倾听呼吸 · 干活旋转 · 随时打断」。
- `accessibility/LiveHudOverlay.kt`：`LivePulseDotView` 重写为同款 30dp 云朵状态灯（Android Canvas 自绘，`onSizeChanged` 预创建 6 个渐变 shader，按 `LiveOrbMotion` 呼吸/旋转；播报转紫、暂停条、错误感叹号）；HUD 圆角 20→16dp、内边距略调；麦克风按钮文案改为「开麦/重连/静音」，未就绪用黄色；meta 增加「语音重连中」。
- `ui/SettingsScreen.kt`：实时设置卡与持续语音说明更新为云朵动效、语音看门狗、麦克风前台服务类型与自动重建。

### 测试与构建

- 新增 `LiveVoiceV182Test` 6 项：倾听呼吸不旋转且幅度受限、干活旋转/待机安静/越界夹取、语音状态独立于任务 error、恢复策略重建与退避、错误文案、看门狗时长；合计 **26 个测试类 / 271 项通过 / 0 失败 / 0 跳过**。
- 版本升至 `versionCode 14` / `versionName 1.8.2`；执行 `testDebugUnitTest lintDebug assembleDebug assembleRelease` 全部成功（BUILD SUCCESSFUL）；Lint 0 错误 / 1 个既有 `ObsoleteSdkInt` 警告；合并清单确认包含 `FOREGROUND_SERVICE_MICROPHONE` 与 `android:foregroundServiceType="specialUse|microphone"`；release APK `10,397,125` 字节 SHA-256 `70f7b14ab51cd376930d446905547e3c1fca033669e43fdde758ec8dac6b86be`，debug APK `16,460,278` 字节 SHA-256 `0af45425da91b34063c3ee17256995f655e378084e3f2c41c34761eb849caccc`。新增 `android/质量核查报告-v1.8.2.md`。未做真机与真实 API Key 端到端验收；Windows 端仍未同步实时互动。

## [Android v1.8.1] — 2026-12-21

### 重构 / 实时互动只走正常 API，不再使用 Realtime Key

- 删除 `core/RealtimeProtocol.kt`、`core/RealtimeLlmClient.kt` 与 `android/app/build.gradle.kts` 中的 OkHttp 4.12.0 依赖；实时互动统一复用当前生效的 OpenAI 兼容接口（同一 Base URL / Key / 模型 / 视觉开关），快速与便宜两套 API 手动切换后实时互动随之使用当前那套。
- `AppSettings.sanitized()` 强制 `liveTransport = COMPAT`；`LiveTransportMode.REALTIME` 仅作旧设置兼容占位并标注「已停用」；`SecretVault` / `SettingsStore` 中的旧 `liveRealtimeBaseUrl/liveRealtimeApiKey/liveRealtimeModel` 仅兼容读取，不再被业务使用。
- `LiveController` 固定 `COMPAT` 并固定使用 `llmFactory()`，移除 `switchTransport`、`RealtimeLlmClient` 分支、协议校验与 `realtimeProtocolError` 提示；`AppController` 移除 `testRealtimeConnection`、`switchLiveTransport`；设置页删除 `RealtimeSettingsCard` / `RealtimeRouteOption` 与测试连接逻辑，改为 `LiveSettingsCard`（只读展示当前接口备注 / 模型 / 视觉状态 + 运行逻辑说明 + 持续语音监听 / 语音播报 / 屏幕标注三个开关），未配置或未开视觉时给出「去接口配置 / 去开启视觉」警告。

### 动效 / Skydive 风格倾听与干活双态

- `LiveUiState.visualMode` 将阶段映射为 `IDLE / LISTENING / WORKING / PAUSED / ERROR`；顶部状态胶囊改为「倾听中 / 干活中 / 已暂停 / 需处理」。
- `LiveScreen.kt` 的 `LiveOrb` 重绘为两套 Canvas 动效：LISTENING 为蓝色（TTS 播报时转紫）三层慢速同心涟漪 + 对称 7 根声波柱 + 慢速轨道光点；WORKING（连接/思考/执行统一）为高速彗尾星环 + 120° 雷达扫描楔形 + 三条倾斜轨道粒子 + 旋转菱形脉冲核心 + 12 个外圈刻度；IDLE 为慢呼吸弧 + 三柱，PAUSED 双环暂停条，ERROR 红色环 + 感叹号。待机页去掉双路线卡片与 Realtime 提示，改为单条「当前接口 · 正常 API 极速循环」信息卡。
- `LiveHudOverlay.kt` 的 `LivePulseDotView` 去掉 `ValueAnimator`，改为 `SystemClock` + `postInvalidateOnAnimation` 自驱，并按 phase 绘制：LISTENING 慢速涟漪 + 三根声波短柱（播报转紫）、WORKING 高速旋转双星环 + 菱形核心、PAUSED 暂停条、ERROR 感叹号、IDLE 静态环点。

### 思考闭环优化 / 提示词、上下文、动作后等待与短退避

- `PromptBuilder` 新增精简专用 `LIVE_SYSTEM_PROMPT`（约 1400 字，实时模式不再拼接完整通用 `SYSTEM_PROMPT`），明确「实时互动模式」「新指令永远优先」与每轮思考协议（判断 finish/ask_user → 处理弹窗/加载 → 选最稳动作并优先 `tap_text`/控件中心、不点 `[禁用]` → 少步直达、允许 `multi_tap`/`combo`、禁止 `think` → 失败换策略、不主动 `press_home`、按需 `annotate`），并给出动作速查与示例；资源库目录复用为 `appendAssetCatalog` 附加；`LIVE_ANNOTATE_PROMPT` 保留开关。
- `PromptBuilder.buildCurrentUserPrompt(..., liveMode)` 实时模式改为「最近动作（从旧到新，最多 8 条）+ 压缩反馈」，要求 `thought ≤20 字`；普通模式保持原逻辑。
- 新增 `core/LiveModels.kt` 的 `LiveStepOptimizer` 与 `LiveSettlePlan`：动作日志压缩为末 8 条、单行 ≤150 字；反馈压缩到 ≤2600 字；`settlePlan` 按动作给出起始等待 / 轮询上限（OpenApp/OpenUrl 120/720ms，系统键/通知/快捷设置 80/420ms，Swipe/Scroll/TypeText/ClearText 55/380ms，Tap/TapText/LongPress/MultiTap/Combo 55/360ms，其余 0ms），轮询间隔 55ms、尾停顿 45ms；`liveRetryBackoffMs = (350 shl attempt).coerceAtMost(1800)`。
- `AgentEngine`：`callModelWithRetry` 实时模式改用 350→700→1400ms 短退避（与 Retry-After 取较大并封顶 10 秒），普通仍 1200ms 起指数退避；新增 `settleAfterAction`：实时动作后先睡起始等待，若控件树非空且可用「仅控件树指纹」（`observation.copy(screenshotBase64 = null)`）则不依赖截图，每 55ms 调 `device.observe(false)` 比对 `DecisionPolicy.uiFingerprint`，一旦变化再睡 45ms 尾停顿并立即返回，最多等到上限；无控件树（游戏/画布）或 wait / 本地工具不轮询。
- 常量调整：`LIVE_FAST_STEP_DELAY_MS` 140→120ms，`LIVE_VOICE_DEBOUNCE_MS` 620→480ms；实时步进间隔仍 `min(settings.stepDelayMs, 120)`、无步数上限、不自动回桌面、不自动切换备用接口、强制视觉。

### 测试与构建

- 新增 `LiveOptV181Test` 10 项：`visualMode` 映射、`compactStepLog`、`compactFeedback`、`settlePlan`、短退避序列、精简提示词长度/协议/标注开关、实时当前提示仅末 8 步 + 压缩反馈、引擎「控件树变化即停（sleeps [55,55,45]）/ 无控件树不轮询」、实时重试 350ms 对比普通 1200ms 且系统提示为实时精简版。
- `LiveRealtimeV180Test` 由 12 项收缩为 7 项正常 API 用例（移除 Realtime URL / GA-beta 协议 / 流式事件 / user item 等测试，保留短指令解析、语音一致性、标注归一化、实时 UI 状态、提示词开关、annotate 解析、设置默认值与 sanitize；`COMPAT` 标签断言为「正常 API」）。
- 版本升至 `versionCode 13` / `versionName 1.8.1`；执行 `testDebugUnitTest lintDebug assembleDebug assembleRelease` 全部成功：**25 个测试类 / 265 项通过 / 0 失败 / 0 跳过**；Lint 0 错误 / 1 个既有 `ObsoleteSdkInt` 警告；release APK `10,388,237` 字节 SHA-256 `5ea6802b00cd3246a789c389918e395d56508b3c0626353cec993d4733de143d`，debug APK `16,260,969` 字节 SHA-256 `59f23d9655c9f1fe899649ea0b2e1c81fcd0addbf82801574fda23cb7a9ee099`。新增 `android/质量核查报告-v1.8.1.md`。未做真机与真实 API Key 端到端验收；Windows 端仍未同步实时互动。

## [Android v1.8.0] — 2026-12-21

### 新增 / Skydive 风格实时互动

- **实时互动页与底部「实时」标签**：`NovaTab.LIVE` + `LiveScreen.kt`，待机页 LiveOrb 动画、双路线卡片（兼容极速 / 原生实时）、快捷建议 chips；运行态状态卡（阶段/路线胶囊、状态、临时识别、当前指令、步数/延迟/Token/标注数、思考/动作/结果、确认卡片、开麦静音 / 暂停继续 / 清除标注 / 停止操作条）、实时记录列表与底部快速指令输入栏；首次使用申请 `RECORD_AUDIO`。
- **双模型路线**：
  - 兼容极速（默认 `LiveTransportMode.COMPAT`）：复用当前 OpenAI 兼容接口与视觉模型，零额外配置；`AgentEngine` 强制视觉、`maxSteps=0`（无上限）、`stepDelayMs≤140`、不自动回桌面、不自动切换备用接口。
  - 原生实时（`LiveTransportMode.REALTIME`）：`RealtimeProtocol.kt` + `RealtimeLlmClient.kt`（OkHttp WebSocket 常驻），每轮将系统提示写入 `session.instructions`，把最新用户提示（观察文本 + 至多 4 张截图的 data URL）作为 conversation item 发送，流式收 `response.text.delta` / `response.output_text.delta`，`response.done` 汇总 JSON 决策与 usage；新指令打断发送 `response.cancel`；每 4 轮重连。自动兼容 GA（`gpt-realtime*`：`session.type=realtime`、`output_modalities=["text"]`、无 beta 头）与 beta（`gpt-4o-realtime-preview` / 常见中转：`modalities=["text"]`、`turn_detection:null`、`OpenAI-Beta: realtime=v1`）。
  - 设置页新增「实时互动（Skydive 风格）」卡片：路线选择、Realtime 地址/Key/模型、模型 chips、复制当前接口 Key、测试 Realtime、连续语音/语音播报/屏幕标注开关；Realtime Key 独立加密槽位 `api_key_realtime`。
- **连续语音边说边做**：`ContinuousVoiceRecognizer.kt` 封装系统 `SpeechRecognizer` 连续监听与 partial results；`LiveIntentParser` 解析短句命令（停止/暂停/继续/清除标注/静音/开麦，含中文前缀紧贴形式）；临时识别稳定 620ms 先提交执行，最终结果与临时结果差异大时自动打断并重规划；TTS 播报时暂停收音；无系统语音识别服务自动降级文字模式。
- **屏幕标注与 HUD**：新增 `AgentAction.Annotate`（`annotate` / highlight / mark / circle / draw / 标注 / 圈出 / 标出 / 箭头 等别名，归一化坐标 0..1、形状 point/circle/arrow/box、文字 ≤200 字、时长 1200–8000ms）；`LiveHudOverlay.kt` 提供可拖动顶部 HUD 与全屏不拦截触摸的标注 Canvas（180ms 入场动画、自动消失）；`DecisionPolicy` 为 `Annotate` 返回 40ms 停顿；普通任务执行标注返回明确提示。
- **提示词与引擎**：`PromptBuilder` 增加 `LIVE_MODE_PROMPT` 与 `LIVE_ANNOTATE_PROMPT`，`RunParams.liveMode/liveProactiveAnnotate` 由 `AgentEngine` 透传；实时会话仍走统一安全确认、工具与循环保护。
- **系统接线**：`AndroidManifest.xml` 新增 `RECORD_AUDIO` 与语音识别/TTS 服务 `<queries>`；`NovaAccessibilityService` 创建/销毁 Live HUD；`AgentForegroundService` 实时会话期间保持前台与 WakeLock，通知栏停止/暂停/允许/拒绝路由到 `LiveController`；`AppController` 新增 `liveController/liveState/testRealtimeConnection/startLive/stopLive/...`。
- **测试**：新增 `LiveRealtimeV180Test` 12 个用例（短指令解析与口语前缀、临时/最终语音判定、标注归一化与时长夹取、LiveUiState、Realtime URL 规范化与校验、GA/beta 双协议 session.update 与 response.create、user item 文本+最多 4 图、流式/完成/失败/错误事件与 usage、实时提示词开关、`annotate` 决策解析、实时设置默认值与 sanitize）；全套 **24 个测试类 / 260 项通过 / 0 失败**；Lint 0 错误（1 个既有 `ObsoleteSdkInt` 警告；`LiveHudOverlay` 的 `ClickableViewAccessibility`/`SetTextI18n` 已类级抑制）。
- **构建**：`versionCode 12` / `versionName 1.8.0`；新增 OkHttp 4.12.0 依赖；debug/release APK 构建成功并通过 v2 签名与清单版本校验；未做真机与真实 Realtime API 验收；Windows 端暂未同步实时互动。

## [Android v1.7.0] — 2026-12-21

### 新增 / 与 Windows v1.7.0 判别逻辑对齐

- **决策策略模块** `core/DecisionPolicy.kt`（纯 Kotlin、可单测）：
  - 点击自动校准：`Tap` / `MultiTap` 落点未落在已命名控件内、但距某个已命名且未禁用控件边缘 ≤18 像素时，自动校准到该控件中心并反馈说明；已在控件内的点击保持原样。
  - 点击落点反馈：统一说明「落点命中控件「…」」；命中禁用控件提示可能无效；未命中时给出 80 像素内最近启用控件及中心。
  - `uiFingerprint`：包名/应用名 + 控件树（含 enabled 等状态）+ 截图 SHA-256 联合指纹；游戏/画布没有控件树但有截图时同样可检测画面变化。
  - `settleDelayMs`：按动作类型给出最短稳定停顿（打开应用 800ms、打开网页 900ms、点击 160ms、点击文字/长按/连点/组合手势/滚动 180ms、输入/清空 100ms、滑动 80ms、系统按键 140ms、wait/本地工具 0ms），并与用户步进延迟取较大值。
  - `DecisionLoopGuard`：相同设备动作在失败或界面无变化后第 2 次提醒、第 3 次直接阻止执行；检测 A→B→A→B 两步循环；wait 与本地工具不参与。
- **观察层**：`ObservationBuilder` 改为 BFS 广度优先 + 交互控件（可点击/可输入/可滚动）优先排序，保留单次 90 条、900 visited、深度 40 的 Android 预算；`ScreenElement` 增加 `enabled`，观察文本行尾对禁用控件追加 `[禁用]`。
- **条件等待**：`wait` 新增 `until_text` / `until_app`（别名 `until_window` / `until_title` / `until` / `expect_text` 等）、`timeout_ms`（200~15000，默认 8000）、`poll_ms`（100~1500，默认 250）；`wait_until` / `wait_for` 别名；出现即继续，超时失败并提示不要原样重复；固定等待范围扩大到 100~15000ms。
- **AgentEngine 闭环重写**：每轮始终计算界面变化；设备动作执行前先自动校准再经循环保护检查；阻止的重复动作记为 `decision_guard` 步骤；校准说明 / 点击落点 / 失败原因写入下一轮反馈；wait 由引擎统一执行（固定等待或条件轮询）；执行后按动作自适应停顿。
- **系统提示词重写**：新增「每轮决策流程：按顺序判断」六步、「坐标与点击精度」、「思考、停顿与验证节奏」；补充 `[禁用]`、18 像素自动校准、条件等待、重复第 3 次阻止、截图哈希等说明；保留 Android `multi_tap` / `combo`（边跑边放技能、15 秒上限）与既有 16 条规则兼容性。
- **测试**：新增 `DecisionLogicV170Test` 16 个用例，覆盖自动校准、MultiTap 校准、落点反馈、自适应停顿、联合指纹、重复/循环保护、条件等待解析与执行（成功/超时）、禁用标记、提示词、引擎校准反馈、重复阻止、游戏画布截图变化不误判停滞；全套 **23 个测试类 / 248 项通过 / 0 失败**。
- **构建**：`versionCode 11` / `versionName 1.7.0`；Android Lint 0 错误（1 个既有 `ObsoleteSdkInt` 警告）；debug/release APK 构建成功并通过 v2 签名与清单版本校验；未做真机验收。

## [Windows v1.7.0] — 2026-12-20

### 新增

- **决策策略模块** `Core/DecisionPolicy.cs`（纯逻辑、可单测）：
  - 解析 UI 行中的 `中心(cx,cy)` 与 `[禁用]`；缺失中心也能容错。
  - `OptimizeClick`：点击落点在命名且未禁用控件外但距其边缘 ≤18 像素时自动校准到控件中心，并生成反馈提示。
  - `DescribeClickTarget`：说明落点命中哪个最小控件，或给出 80 像素内最近可用控件及中心。
  - `UiFingerprint`：前台标题 + 控件树 + 截图 SHA-256 联合判断界面是否变化。
  - `SettleDelayMs`：按动作类型给出最短稳定停顿。
  - `DecisionLoopGuard`：重复无效动作第 2 次提醒、第 3 次阻止；A-B-A-B 两步循环提醒。
- **`hold_and_click` 动作**（总动作数 21）：按住一个或多个键的同时在鼠标位置点击 1~10 次，支持 `interval_ms` / `hold_ms`，取消或异常时逆序释放所有按键。
- **条件等待**：`wait` 支持 `until_text` / `until_window`、`timeout_ms`、`poll_ms`，通过轻量 `PeekObservation` 轮询，不闪烁任务状态；兼容旧 `ms` 固定等待。
- 动作别名：`right_click` / `rightclick`、`middle_click` / `middleclick`、`hold_click` / `key_click` / `combo_click` / `move_while_click`、`wait_for` / `wait_until`。
- `V170Tests.cs` 7 项自动化测试，全套 63 项通过。

### 改进

- **控件树观察重写**：BFS 广度优先（原 DFS 偏向左侧分支），每窗口最多 60 行、深度 ≤8、visited ≤360、约 1100ms 预算；交互控件加权、禁用降权、容器最多 8 个；每行带中心坐标与禁用标记。
- **观察坐标缩放**：`ObservationProvider` 缩放控件行后同步缩放中心坐标、保留禁用后缀。
- **提示词重写**：六步决策流程、动作可靠性排序、动手前后核对、思考/停顿/验证节奏、连续 `think` ≤2、批量操作建议。
- **`click_text` 失败提示**：找不到文字时列出最多 8 个当前可见控件示例，引导改用准确文字或中心坐标。
- **安全确认**：敏感标题与强 UI 短语确认列表加入 `hold_and_click`。
- **界面文案**：设置页步进延迟说明更新为「最低停顿 + 动作最短稳定时间」；窗口标题/控制中心更新为 v1.7.0。

### 修复

- **点击不精准的根因之一**：旧提示词要求「直接抄控件中心坐标」，但旧版控件树未输出中心坐标，导致模型自行估算偏差；v1.7.0 在数据源头输出 `中心(cx,cy)` 并增加自动校准与命中反馈。
- 移除 `click_text` fallback 点击后的固定 60ms 休眠，改由统一的自适应停顿接管。
- 修复有静态控件树时忽略截图变化、网页滚动或画布变化被误判无进展的问题。

## [Android v1.6.1] — 上一个稳定版

- 统一截图与坐标空间并修复点击换算，提升无障碍坐标精度。
- 更新观察文案与提示词，强化精确点击规则；补坐标空间单元测试。
- 同步 v1.6.0 双模式、记忆摘要、对话提示词、API 用量、暂停与补充指令、防打转、多套 API 故障转移。

## 更早版本摘要

- **Windows v1.6.1**：同步双模式、用量/单价、故障转移、记忆摘要、暂停与补充、防打转和精确点击提示词；9 项 v1.6.1 测试。
- **Windows v1.6.0 / Android v1.6.0**：工作模式 + 对话模式、任务总结报告、按历史对话追问。
- **Android v1.5.x / Windows v1.1.x**：图片附件与图片名识别、个人资源库与 `@` 引用、多套 API 自定义备注、一键扫描模型、无步数上限、个人资源库备份导入导出。
- **Android v1.0 ~ v1.4**：初始 Android 无障碍代理、悬浮胶囊、Compose 前端、多次点击与多指组合手势、官方 DeepSeek 默认预填。
- **Windows v1.0.0**：首个 WPF 桌面版，含对话/操控中心/设置、悬浮条、安全确认。