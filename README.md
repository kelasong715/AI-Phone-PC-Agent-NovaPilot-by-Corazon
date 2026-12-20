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
> 当前仓库状态：**Windows v1.7.0** 已完成决策逻辑重写、63 项自动化测试与启动冒烟；**Android v1.6.1** 保持上一稳定版。v1.7.0 的通用判别策略已整理在 [docs/DECISION_LOGIC.md](docs/DECISION_LOGIC.md)，供 Android 后续同步。详见 [CHANGELOG.md](CHANGELOG.md) 与 [docs/ANDROID_SYNC.md](docs/ANDROID_SYNC.md)。

## 功能亮点

- **双模式协作**：`工作模式`直接操控桌面/手机完成任务；`对话模式`基于历史对话与任务记录总结、分析、给建议，不误触设备。
- **会观察、会判断**：每轮采集窗口标题、可见窗口、控件树与截图；优先按控件名称点击，其次控件中心坐标，最后才用截图估算。
- **点击更准**：控件树直接输出 `中心(cx,cy)` 与 `[禁用]`；落点偏离命名控件边缘 18 像素内会自动校准到中心，并把命中结果反馈给模型核对（Windows v1.7.0）。
- **防打转、防烧 Token**：重复无效动作先提醒、第 3 次直接阻止；A-B-A-B 两步循环提醒；无进展自动暂停；多套 API 可开启失败自动切换。
- **条件等待**：`wait` 可等待指定文字或窗口出现，默认最长 8 秒，出现即继续，超时提示换方法（Windows v1.7.0）。
- **边跑边放技能**：`hold_and_click` 支持按住方向键的同时在鼠标位置连点，取消或异常也会释放按键（Windows v1.7.0；Android 使用多指 `combo` 手势）。
- **图片输入与图片名识别**：可发图让助手理解并操作；文字里提到已附图/资源库图片的名字也能自动匹配。
- **个人资源库**：保存常用提示词、资料、参考图与工作流模板，在对话中用 `@` 或名字引用。
- **模型与 API 灵活管理**：官方 DeepSeek 预填 DeepSeek 官方接口与模型；支持最多 6 套配置自定义备注、一键切换、扫描 `/models` 选择模型；支持用量与费用估算。
- **安全确认**：删除文件、支付、发送消息等敏感动作按策略确认；每个任务可随时停止或暂停补充指令。

## 双端版本一览

| 平台 | 最新版本 | 技术栈 | 状态 |
|---|---|---|---|
| Windows 10/11 x64 | **v1.7.0** | .NET 8 / WPF | 63 项测试通过，Release 冒烟通过；[说明](windows/README.md) · [核查报告](windows/质量核查报告.md) |
| Android 8.0+（API 26+） | **v1.6.1** | Kotlin / Jetpack Compose / 无障碍服务 | 232 项 JVM 单元测试重新执行通过；APK 构建与使用说明见 [android/README.md](android/README.md) |

Windows v1.7.0 新增能力（自动校准、重复动作阻止、联合界面指纹、条件等待、`hold_and_click`、观察预算与 BFS 控件树）**尚未移植到 Android**；Android 当前仍具备双模式、图片输入、资源库、多套 API、模型扫描、多指组合手势、防打转、精确点击反馈等能力。

## 快速开始

### 普通用户

1. 在仓库的 [Releases](https://github.com/kelasong715/AI-Phone-PC-Agent-NovaPilot-by-Corazon/releases) 页面下载 Windows 压缩包 `NovaPilot-Windows-1.7.0-win-x64.zip`；校验值见 `SHA256SUMS.txt`。
2. Windows 需要先安装 [.NET 8 Desktop Runtime](https://dotnet.microsoft.com/download/dotnet/8.0)（x64，框架依赖发布，未内置运行时）。
3. 解压后运行 `NovaPilot.exe`（应用内暂沿用「星控 Nova」显示名）；安卓端安装 APK 并开启无障碍服务与悬浮窗权限。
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
├─ android/                      # Android v1.6.1 完整源码与 Gradle 工程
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

### Windows v1.7.0 · 判别逻辑重写

- 控件树 **BFS 广度优先 + 交互控件加权**，最多 60 条、深度 ≤8、约 1.1 秒预算；每行输出 `中心(cx,cy)` 与禁用标记。
- 新增 `DecisionPolicy` 纯逻辑模块：点击自动校准、最近控件提示、标题+控件树+截图 SHA-256 联合指纹、重复/循环保护、按动作自适应的最短停顿。
- 动作从 20 个扩展到 21 个：新增 `hold_and_click`，支持 `right_click`/`middle_click`/`hold_click`/`key_click`/`wait_until` 等别名，`wait` 支持条件等待。
- 重写系统提示词为明确的「观察 → 判断加载/弹窗 → 选最可靠动作 → 动手前自检 → 动手后核对 → 失败复盘」框架。
- 7 项新测试，全套 **63 项通过 / 0 失败**。

完整说明与真机验收建议见 [windows/README.md](windows/README.md)。

### Android v1.6.1（当前稳定版）

- 与 Windows 双端同步至 v1.6.1 的功能面：双模式、图片附件、图片名匹配、资源库、多套 API 与备注、扫描模型、无步数上限、失败自动切换、用量统计、精确点击反馈。
- 后续将按 [docs/ANDROID_SYNC.md](docs/ANDROID_SYNC.md) 移植 Windows v1.7.0 的判别策略。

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
- [x] 建立 Release：`windows-v1.7.0`，上传 Windows 应用包/源码包与 SHA-256 校验值

## 作者与许可证

**柯拉松（Corazon）** — 独立开发者，项目创建者与维护者。

[MIT](LICENSE) © 2026 柯拉松（Corazon）