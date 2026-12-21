# Android 与 Windows 对齐状态

最后更新：2026-12-21

## 当前版本

| 平台 | 仓库内版本 | 说明 |
|---|---|---|
| Windows | v1.7.0 | 63 项回归测试全部通过，Release 包启动冒烟通过；实时互动尚未同步 |
| Android | **v1.8.0** | 已对齐 Windows v1.7.0 判别核心，并新增 Skydive 风格实时互动（连续语音/快速文字/双路线/HUD/标注）；**24 个测试类 / 260 项 JVM 单元测试全部通过、0 失败**；Lint 0 错误（1 个既有 `ObsoleteSdkInt` 警告）；debug/release APK 构建与签名校验通过（尚未真机验收） |

> 说明：Android v1.8.0 的 `versionCode` 为 12，`versionName` 为 1.8.0。本轮实际执行了 `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease`（Windows 主机 JDK 17 + Android SDK 34，BUILD SUCCESSFUL）。实时互动为 Android 先行，Windows 后续版本同步。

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

## Android v1.8.0 实时互动（Android 先行，Windows 待同步）

| 能力 | Android v1.8.0 | Windows v1.7.0 |
|---|---|---|
| 实时互动页面 + 底部「实时」标签 | ✅ `LiveScreen` + `NovaTab.LIVE` | ⬜ 后续同步 |
| 兼容极速路线（复用现有 OpenAI 兼容接口，步进 ≤140ms、不改桌面、无步数上限） | ✅ | ⬜ |
| 原生实时路线（独立 Realtime WebSocket URL/Key/模型；GA `gpt-realtime*` + beta `gpt-4o-realtime-preview`/中转双协议） | ✅ | ⬜ |
| 连续语音监听 + partial 稳定 620ms 先执行 + 最终差异打断重规划 + TTS 暂停收音 + 短句会话命令 | ✅（Android SpeechRecognizer / TTS） | ⬜（Windows 需换用桌面音频链路） |
| 快速文字指令实时打断 | ✅ | ⬜ |
| 可拖动悬浮 HUD + 通知栏/前台服务实时路由 | ✅（Accessibility Overlay） | ⬜（需桌面置顶窗/托盘） |
| 屏幕标注 `annotate`（point/circle/arrow/box + 文字，1.2–8s 自动消失） | ✅ | ⬜ |
| 实时提示词、设置卡片、独立 Realtime Key 加密槽位、测试 Realtime | ✅ | ⬜ |
| 单测覆盖 | ✅ `LiveRealtimeV180Test` 12 项 | ⬜ |

> 边界：Android v1.8.0 的「实时」是连续语音监听 + 快速文字打断 + 每轮流式决策（最新截图/控件观察），不是 30fps 连续视频或原生双向音频流；未在真机/真实 Realtime API Key 上做端到端验收。

## 后续同步时

1. 若继续对齐实时互动：先把上述 v1.8.0 清单逐项移植到 Windows（`ChatApiClient`/Realtime WebSocket、音频采集与播放、置顶 HUD 与标注窗），再补 Windows 单测与文档；
2. 更新 `android/app/build.gradle.kts` 的 `versionCode` / `versionName`；
3. 跑 `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease`；
4. 更新 `android/README.md`、`CHANGELOG.md`、根 README 版本表与本文件；
5. 在 GitHub Release 附上新 APK 与说明。