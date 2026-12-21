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
> 当前仓库状态：**Windows v1.7.0 与 Android v1.7.0** 均已完成决策逻辑重写并互相对齐；**Android v1.8.1** 新增并打磨 Skydive 风格「实时互动」模式（连续语音边说边做、随时打断、快速文字实时追踪、悬浮 HUD 与屏幕标注；倾听/干活双态动效；只走正常 OpenAI 兼容 API，无需 Realtime Key，并优化了精简提示词、上下文压缩、55ms 控件树自适应轮询与短退避思考闭环）。Windows 63 项自动化测试与启动冒烟通过；Android 25 个测试类 / 265 项 JVM 单元测试全部通过，debug/release APK 已构建并通过版本与签名校验。通用判别规范见 [docs/DECISION_LOGIC.md](docs/DECISION_LOGIC.md)，双端同步状态见 [docs/ANDROID_SYNC.md](docs/ANDROID_SYNC.md)。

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
- **实时互动（Android v1.8.1，Skydive 风格双态动效）**：底部「实时」标签，连续语音边说边做并随时打断、快速文字指令实时追踪、可拖动悬浮 HUD 与屏幕标注（圆圈/方框/箭头/标点 + 文字）。**只走正常 OpenAI 兼容 API**（复用当前生效接口，无需 Realtime Key），快速/便宜两套 API 切换后实时互动随之切换；**倾听**为蓝色慢速涟漪 + 声波柱，**干活**为高速彗尾星环 + 雷达扫描 + 菱形核心，HUD 状态灯同步切换；运行思考链路精简为专用短提示词 + 末 8 条动作/压缩反馈、动作后 55ms 控件树自适应轮询与 45ms 尾停顿、350ms 起短退避，无步数上限。

## 双端版本一览

| 平台 | 最新版本 | 技术栈 | 状态 |
|---|---|---|---|
| Windows 10/11 x64 | **v1.7.0** | .NET 8 / WPF | 63 项测试通过，Release 冒烟通过；[说明](windows/README.md) · [核查报告](windows/质量核查报告.md) |
| Android 8.0+（API 26+） | **v1.8.1** | Kotlin / Jetpack Compose / 无障碍服务 / 系统 HttpURLConnection | 25 个测试类 / 265 项 JVM 单元测试通过；Lint 0 错误（1 个既有警告）；debug/release APK 构建与签名校验通过；[说明](android/README.md) |

Android v1.8.1 在 v1.7.0 判别核心之上完善「实时互动（Skydive 风格）」：连续语音边说边做与打断、快速文字实时追踪、可拖动 HUD 与屏幕标注（`annotate` 动作）、倾听/干活双态动效；移除 Realtime Key / WebSocket 路线，实时互动只走正常 OpenAI 兼容 API（复用当前生效接口与视觉模型，不需额外配置），并重写运行思考闭环（精简实时系统提示词、最近 8 条动作与压缩反馈、55ms 控件树自适应轮询 + 45ms 尾停顿、350ms 起短退避、步进间隔 ≤120ms、无步数上限）；原有安全确认与循环保护在实时模式中继续生效。Windows 端暂未同步实时互动，后续版本对齐。

Android v1.7.0 已同步 Windows v1.7.0 的判别核心：BFS + 交互优先的控件观察、`[禁用]` 标记、点击自动校准（≤18 像素）、最近控件反馈、控件树 + 截图 SHA-256 联合指纹、重复动作第 2 次提醒 / 第 3 次阻止、A-B-A-B 循环提醒、按动作自适应停顿、`wait` 条件等待（`until_text` / `until_app`）和六步决策提示词。平台差异保留：Windows 用 `hold_and_click` 模拟键鼠同时操作，Android 用多指 `combo` 模拟「边跑边放技能」。

## 快速开始

### 普通用户

1. 在仓库的 [Releases](https://github.com/kelasong715/AI-Phone-PC-Agent-NovaPilot-by-Corazon/releases) 页面下载 Windows 压缩包 `NovaPilot-Windows-1.7.0-win-x64.zip`；校验值见 `SHA256SUMS.txt`。
2. Windows 需要先安装 [.NET 8 Desktop Runtime](https://dotnet.microsoft.com/download/dotnet/8.0)（x64，框架依赖发布，未内置运行时）。
3. 解压后运行 `NovaPilot.exe`（应用内暂沿用「星控 Nova」显示名）；安卓端在 Releases 下载最新 Android v1.8.1 APK，安装后开启无障碍服务、麦克风与悬浮窗权限（实时互动需要麦克风；在「设置 → 实时互动」为当前接口打开视觉即可，不需要另填 Realtime Key）。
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
├─ android/                      # Android v1.8.1 完整源码与 Gradle 工程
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

## 作者与许可证

**柯拉松（Corazon）** — 独立开发者，项目创建者与维护者。

[MIT](LICENSE) © 2026 柯拉松（Corazon）