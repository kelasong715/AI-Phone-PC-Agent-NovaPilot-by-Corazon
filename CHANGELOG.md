# AI 手机 / 电脑操控助手（NovaPilot）变更记录｜柯拉松（Corazon）制作

本项目从 Windows 与 Android 双端分别迭代后合并为单仓库。版本号按端独立演进：同一功能以先落地的端为准，另一端在后续版本对齐。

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