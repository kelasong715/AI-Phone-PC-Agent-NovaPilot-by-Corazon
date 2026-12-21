# Android 与 Windows 对齐状态

最后更新：2026-12-21

## 当前版本

| 平台 | 仓库内版本 | 说明 |
|---|---|---|
| Windows | v1.7.0 | 63 项回归测试全部通过，Release 包启动冒烟通过；实时互动尚未同步 |
| Android | **v1.8.9** | 已对齐 Windows v1.7.0 判别核心；实时互动为「只走正常 OpenAI 兼容 API」+ 精简提示词/上下文压缩/55ms 控件树自适应轮询/短退避思考闭环；**v1.8.5 做全应用前端减法，星轨悬浮球升级为星空质感（72dp，倾听呼吸+星轨慢转，思考快转），单击就地展开暂停/继续/停止小面板；新增豆包流式语音/屏幕纠错**；**v1.8.6 清空对话模式与工作模式顶层欢迎区**；**v1.8.7 重做播报期间语音打断（TTS onStart 后启动监听、MODIFY_AUDIO_SETTINGS、分位阈值+短窗口+预卷）**；**v1.8.8 新增「准备中 PREPARING」阶段：收到语音后取消旧任务/读屏/纠错/拼提示词期间星轨球保持呼吸并显示「已收到 · 准备中」「还没开始思考」，只有真正向大模型发请求才切快速旋转显示「大模型思考中」**；**v1.8.9 星轨球旁新增两行常驻阶段文字（阶段名 + 听到的半句/动作/错误/打断提示）、去掉半句临时结果提前执行改为整句识别定稿后提交、主界面消息区支持左右滑动切换对话/工作模式**；默认语音仍为内置离线中文（Vosk）；**32 个测试类 / 297 项 JVM 单元测试全部通过、0 失败**；Lint 0 错误（2 个说明性警告）；debug/release APK 构建与签名校验通过（尚未真机验收；豆包 Key 未提供未云端联调） |

> 说明：Android v1.8.9 的 `versionCode` 为 21，`versionName` 为 1.8.9。本轮实际执行了 `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease`（Windows 主机 JDK 17 + Android SDK 34，BUILD SUCCESSFUL）。实时互动为 Android 先行，Windows 后续版本同步。

## v1.7.0 判别能力对齐清单

| 能力 | 说明 | Windows v1.7.0 | Android v1.7.0 |
|---|---|:---:|:---:|
| 控件中心坐标输出 | 控件树每行带 `中心(cx,cy)` | ✅ | ✅ 已有并保留 |
| 禁用控件标记 | 行尾 `[禁用]`，不参与吸附 | ✅ | ✅ `ScreenElement.enabled` + 格式化标记 |
| BFS 控件采集 | 同层优先 + 交互控件加权 + 条数/深度预算 | ✅（60 条 / 深度 8 / visited 360 / 约 1100ms） | ✅（Android 适配：BFS + 交互优先；90 条 / 深度 40 / visited 900） |
| 点击自动校准（≤18px） | 未落在控件内但靠近已命名可用控件 → 点中心并反馈 | ✅ | ✅ `Tap` / `MultiTap` 对齐 |
| 落点命中/最近控件反馈 | 点击后说明命中最小控件或 80px 内最近可用控件 | ✅ | ✅ 含禁用控件提示 |
| 控件树+截图联合指纹 | 包名/应用名 + 控件树 + 截图 SHA-256；无控件树有截图也可检测变化 | ✅ | ✅ `DecisionPolicy.uiFingerprint` |
| 重复动作第 2 次提醒 / 第 3 次阻止 | 仅设备动作；A-B-A-B 两步循环提醒 | ✅ | ✅ `DecisionLoopGuard` + `AgentEngine` |
| 条件等待 `wait(until_text/until_window)` | 轻量轮询、成功即继续、超时提示 | ✅ | ✅ `wait(until_text/until_app)` + `timeout_ms` / `poll_ms` |
| 自适应最短停顿 | `max(设置值, 动作最短时间)` | ✅ | ✅ `DecisionPolicy.settleDelayMs` |
| 六步决策流程提示词 | 观察→完成判定→加载判断→可靠性排序→自检→核对 | ✅ | ✅ 并保留 Android 精度与节奏章节 |
| `hold_and_click` 键鼠同时动作 | Windows 键鼠语义 | ✅ | ➖ 平台不适用；Android 使用多指 `combo`「边跑边放技能」 |
| 多指组合手势 `combo` | Android 无障碍多指手势 | ➖ 桌面暂无 | ✅ 保留 |
| 21 动作别名兼容 | `right_click`/`middle_click`/`hold_click` 等 | ✅ | ➖ 鼠标键位不适用；Android 保留连点/组合/中文别名 |
| `DecisionPolicy` 纯逻辑单测 | Windows V170Tests 7 项 | ✅ | ✅ `DecisionLogicV170Test` 16 项 + 历史测试更新 |

图例：✅ 已有/已对齐；⬜ 计划/待办；➖ 不适用或平台独有。

## 两端已对齐的能力（截至 v1.7.0）

- 双模式（工作模式 / 对话模式）、任务总结报告与基于历史对话的追问；
- 图片附件发送、按图片名/资源库名识别、`view_image`；
- 个人资源库 CRUD、`@` 引用、备份导入导出；
- 官方 DeepSeek 默认配置、最多 6 套 API 配置+自定义备注+随时切换、`/models` 扫描选择；
- 默认无步数上限（0=无上限）、随时停止/暂停/补充指令；
- API `usage` 解析、用量统计与费用估算、失败自动切换；
- **v1.7.0 判别核心**：BFS 观察与 `[禁用]`、点击自动校准与落点反馈、控件树 + 截图联合指纹、重复/循环保护、条件等待、自适应停顿、六步决策提示词；
- 防打转（连续 3 步警告 / 6 步自动暂停、有交互控制时；仅控件树无截图时保持不误判）；
- 坐标空间统一与点击换算修复（v1.6.1）。

## 平台差异与已知边界

- Windows 有 `hold_and_click`（键鼠同时按住/点击）；Android 对应场景用多指 `combo` 手势，不直接映射鼠标右键/中键别名。
- Windows 观察预算为 60 条 / 深度 8 / visited 360 / 约 1100ms；Android 适配为 90 条 / 深度 40 / visited 900，排序策略同为 BFS + 交互控件优先，但未照搬 Windows 的容器上限与耗时预算。
- Android 自动校准覆盖 `Tap` 与 `MultiTap` 的每个落点；`Combo` 的 `holds` / `taps` 保持原始坐标，避免游戏摇杆/技能点被误吸附。
- Android 的 `wait` 条件使用 `until_app`（匹配 appLabel 或 packageName），对应 Windows 的 `until_window`（窗口标题）；解析器同时兼容 `until_window` / `until_title` 别名。
- Android release 侧载构建目前使用 debug 签名（见 `app/build.gradle.kts` 注释），上架商店前需替换正式签名；Windows 未签名，首次运行可能触发 SmartScreen 提示。
- Android v1.7.0 未在真机/模拟器上做端到端验收；真机验收建议见 `android/README.md`。

## Android v1.8.4 星轨星球悬浮 UI（Android 先行，Windows 待同步）

| 能力 | Android v1.8.4 | Windows v1.7.0 |
|---|---|---|
| 去对话框化悬浮 UI | ✅ `LiveHudOverlay` 改为 `64dp × 64dp` 全透明窗口，无背景框/文字/按钮；Canvas 自绘中心星球 + 3 条椭圆星轨 + 卫星/尾迹光点 | ⬜ |
| 左上角定位与拖动 | ✅ 默认 `TOP + START`，每次开始实时互动回到左上角（8dp / 40dp）；`onTouchEvent` 单指拖动并夹取屏幕内，窗外触摸不拦截 | ⬜ |
| 动画语义 | ✅ 倾听：星轨静止、整球呼吸缩放（1500ms，悬浮球幅度 1.9 倍到约 0.92～1.07；播报转紫 1150ms）；思考/干活：`ringRotationDegrees` 三条星轨 2s / 3s / 4s 正反交替相对旋转 + 极轻呼吸；暂停灰蓝静止/暂停条；出错红橙/待确认琥珀脉冲 + 感叹号 | ⬜ |
| 交互 | ✅ 单击 `performClick()` → `NovaAccessibilityService` 打开 `MainActivity` 并带 `EXTRA_OPEN_LIVE` → `NovaRoot` 切到「实时」页；控制按钮保留在实时页与通知栏 | ⬜ |
| 主界面同步 | ✅ `LiveScreen` 的 172dp/168dp `LiveOrb` 重绘为同款星球 + 三条椭圆星轨（Compose Canvas），呼吸/旋转语义一致 | ⬜ |
| 单测覆盖 | ✅ `StarOrbitV184Test` 3 项 + 全套 28 类 / 278 项 | ⬜ |

> 边界：未在真机验收悬浮球实际大小/位置、触摸拖动、单击跳转、各状态动画与视觉观感；X/Y 默认值按常见状态栏以下左上角设计，不同挖孔/状态栏高度 ROM 可能略有差异，可拖动微调。Windows 端仍为 v1.7.0，实时互动待后续同步。

## Android v1.8.3 内置离线中文语音（Vosk，Android 先行，Windows 待同步）

| 能力 | Android v1.8.3 | Windows v1.7.0 |
|---|---|---|
| 语音引擎可配置 | ✅ `LiveVoiceEngine.OFFLINE`（默认）/ `SYSTEM`，`AppSettings` + `SettingsStore` 持久化，设置页双卡片选择 | ⬜ |
| 内置离线中文识别（Vosk 0.3.75 + `vosk-model-small-cn-0.22`） | ✅ `VoskVoiceRecognizer`：assets 首次解压约 68MB → 私有目录，内存复用 `Model`；16kHz 单声道 PCM 100ms 分块流式识别，partial 边说边做 + 自动断句 final；`pause/resume` 真正释放/重占 `AudioRecord`；失败自动重试；generation 校验 | ⬜ |
| 不依赖系统语音服务 | ✅ 离线模式只需麦克风权限；`LiveController.start()` / `enableVoice()` 仅在 `SYSTEM` 模式检查 `SpeechRecognizer.isRecognitionAvailable`，不再因错误码 8/11 判“无语音服务” | ⬜ |
| 文本整理 | ✅ `VoskTextNormalizer`：中文词间去空格、中英混排整理、标点收紧、partial/final JSON 容错 | ⬜ |
| 系统语音保留 | ✅ `ContinuousVoiceRecognizer` 实现统一 `LiveVoiceInput`，设置切到 `SYSTEM` 时仍走原重建/看门狗/麦克风前台服务逻辑 | ⬜ |
| 体积与 ABI | ✅ APK 约 60.5MB（含 42MB 模型、`arm64-v8a` / `armeabi-v7a` 的 `libvosk.so` 与 `libjnidispatch.so`，`useLegacyPackaging=true`） | ➖ |
| 单测覆盖 | ✅ `LocalVoiceV183Test` 4 项 + v1.8.2 及历史测试，全套 27 类 / 275 项 | ⬜ |

> 边界：Vosk 小模型是离线轻量模型，中文准确率有限（WER 约 23%，专有名词/长指令易错）；未在荣耀真机/真实 API Key 上做端到端验收，首次解压耗时、后台切 App 收音、TTS pause/resume 需真机实测。许可证见 `android/THIRD_PARTY_NOTICES.md`（Vosk / JNA / 模型均 Apache-2.0）。

## Android v1.8.2 实时互动（语音修复 + Skydive 云朵核心，Android 先行，Windows 待同步）

| 能力 | Android v1.8.2 | Windows v1.7.0 |
|---|---|---|
| 实时互动页面 + 底部「实时」标签（单条「当前接口 · 正常 API 极速循环」信息卡） | ✅ `LiveScreen` + `NovaTab.LIVE` | ⬜ 后续同步 |
| **只走正常 OpenAI 兼容 API**：复用当前生效接口的 Base URL / Key / 模型 / 视觉，无需 Realtime Key，随快速/便宜两套 API 切换而切换；OkHttp 与 Realtime 客户端/协议已删除 | ✅ | ⬜ |
| 旧 Realtime 设置兼容：`sanitized()` 强制 `liveTransport=COMPAT`，旧字段仅保留读取、不再使用 | ✅ | ➖（Windows 尚未有实时字段） |
| **Skydive 云朵核心动效**：8 瓣浅蓝渐变云朵 + 深蓝圆角播放核心 + 双层高光描边 + 柔光外晕；`LiveOrb` 倾听 1500ms 呼吸（0.96–1.035，不旋转）、干活 2400ms 整朵旋转，播报转紫且呼吸 1150ms（0.97–1.055），待机/暂停/出错呈静态或轻呼吸变体；HUD `LivePulseDotView`（30dp）同步 | ✅（`LiveOrbMotion` 纯逻辑 + `LiveOrb` / `LivePulseDotView`） | ⬜ |
| 状态胶囊：倾听中 / 干活中 / 已暂停 / 需处理 / 待机 | ✅ | ⬜ |
| **后台麦克风收音**：清单新增 `FOREGROUND_SERVICE_MICROPHONE`；`AgentForegroundService` 动态 `specialUse` ↔ `specialUse|microphone`（实时开麦且已授权时升级，静音/停止降级） | ✅ | ⬜（Windows 独立进程无此限制） |
| **语音识别器恢复策略**：固定 `zh-CN`；`CLIENT/BUSY/AUDIO/网络/未知` 销毁重建并退避；`NO_MATCH/SPEECH_TIMEOUT` 140ms 续听；`pause` 释放 / `resume` 重建；generation 拦截迟到回调；启动 4.5s / 收音 9–12s / 出结果 4.5s 看门狗 | ✅ `ContinuousVoiceRecognizer` + `VoiceRecoveryPolicy` | ⬜ |
| **语音状态与 TTS 兜底**：`LiveUiState.micListening` / `micError` 独立于任务 `error`；语音按钮覆盖开启/开麦/重连/静音；TTS utteranceId 校验 + 8–20s 超时看门狗 | ✅ `LiveController` | ⬜ |
| 运行思考优化：实时精简系统提示词（约 1400 字）+ 最近 8 条单行动作 + ≤2600 字压缩反馈；禁止无谓 `think`；`thought ≤20 字` | ✅ `LIVE_SYSTEM_PROMPT` / `LiveStepOptimizer` | ⬜ |
| 动作后稳定等待：先短等，再每 55ms `observe(false)` 比仅控件树指纹，变化后 45ms 尾停顿立即返回（点击 360ms、滑动/输入 380ms、系统键 420ms、打开应用/网页 720ms 封顶）；无可读控件树只做起始短等待 | ✅ `AgentEngine.settleAfterAction` | ⬜ |
| 实时短退避：350→700→1400ms（封顶 1800ms，最多 2 次重试）；普通任务仍 1200ms 起 | ✅ `callModelWithRetry(..., liveMode)` | ⬜ |
| 实时参数：无步数上限、步进间隔 ≤120ms、不自动回桌面、不自动切换备用接口、强制视觉 | ✅ | ⬜ |
| 连续语音监听 + partial 稳定 480ms 先执行 + 最终差异打断重规划 + TTS 暂停收音 + 短句会话命令 | ✅（Android SpeechRecognizer / TTS） | ⬜（Windows 需换用桌面音频链路） |
| 快速文字指令实时打断 | ✅ | ⬜ |
| 可拖动悬浮 HUD + 通知栏/前台服务实时路由 | ✅（Accessibility Overlay） | ⬜（需桌面置顶窗/托盘） |
| 屏幕标注 `annotate`（point/circle/arrow/box + 文字，1.2–8s 自动消失） | ✅ | ⬜ |
| 设置页实时卡片：只读接口/模型/视觉状态 + 运行逻辑说明 + 持续语音/语音播报/屏幕标注 3 开关（无 Realtime 配置入口） | ✅ `LiveSettingsCard` | ⬜ |
| 单测覆盖 | ✅ `LiveVoiceV182Test` 6 项 + `LiveOptV181Test` 10 项 + `LiveRealtimeV180Test` 7 项，全套 26 类 / 271 项 | ⬜ |

> 边界：Android v1.8.2 的「实时」是连续语音监听 + 快速文字打断 + 每轮发送最新截图/控件观察的正常 API 极速闭环，不是 30fps 连续视频或双向音频流；未在真机/真实 API Key 上做端到端验收；云朵动效、语音恢复策略、55ms 轮询与短退避仅通过编译、单测与静态审查。

## 后续同步时

1. 若继续对齐实时互动：先把上述 v1.8.1 / v1.8.2 清单逐项移植到 Windows（复用当前 OpenAI 兼容接口、云朵双态 HUD/窗口动效、语音连续监听与恢复策略、精简实时提示词、控件树/窗口树自适应轮询与短退避），再补 Windows 单测与文档；
2. 更新 `android/app/build.gradle.kts` 的 `versionCode` / `versionName`；
3. 跑 `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease`；
4. 更新 `android/README.md`、`CHANGELOG.md`、根 README 版本表与本文件；
5. 在 GitHub Release 附上新 APK 与说明。