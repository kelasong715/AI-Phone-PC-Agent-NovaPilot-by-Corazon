# 总体架构

AI 手机 / 电脑操控助手（NovaPilot，作者：柯拉松 / Corazon）的 Windows 与 Android 端共享同一套产品模型：**用户任务 → 观察设备 → 模型决策 → 动作解析与安全校验 → 执行动作 → 反馈结果 → 再观察**。两端用不同语言实现平台能力，但概念和提示词结构保持一致，便于功能同步与问题对照。

## 1. 分层与模块映射

| 能力 | Windows（C# / WPF，`windows/src/NovaPilot.Windows`） | Android（Kotlin / Compose，`android/app/src/main/java/com/novapilot/agent`） |
|---|---|---|
| 应用壳与界面 | `MainWindow.xaml(.cs)`、`Views/ChatView`、`Views/AssetsView`、`Views/SettingsView`、`Views/ControlCenterView`、`Windows/TaskOverlayWindow`、`Windows/ModelPickerWindow`、`Windows/HistoryWindow` | `ui/`（Compose 页面、悬浮胶囊服务、主题）、`MainActivity` 等 |
| 应用状态与任务编排 | `Services/AppController.cs` | 控制器 / ViewModel / Service 层 |
| 观察采集 | `Platform/ObservationProvider.cs`、`Platform/DesktopCapture.cs`、`Platform/WindowInspector.cs` | `accessibility/ObservationBuilder.kt`、无障碍服务、截屏 |
| 决策引擎 | `Core/AgentEngine.cs`、`Core/DecisionPolicy.cs`、`Core/DecisionParser.cs`、`Core/PromptBuilder.cs` | `core/AgentEngine.kt`、`core/DecisionParser.kt`、`core/PromptBuilder.kt`、`core/ObservationFormatter.kt` |
| 模型 API | `Core/ChatApiClient.cs`、`Core/ApiResponseParser.cs`、`Core/ProfileFailover.cs` | `core/` 中的 API 客户端、响应解析、配置故障转移 |
| 对话与总结 | `Core/ChatPromptBuilder.cs`、`Services/AppController.cs`（对话模式） | `core/` 对话提示词与控制器 |
| 设备动作执行 | `Platform/WindowsDesktopController.cs`、`Platform/InputSimulator.cs`、`Platform/Win32.cs`、`Platform/ClipboardHelper.cs` | 无障碍手势分发、`GesturePlanner`、多指 `combo`、输入/全局操作 |
| 本地存储与加密 | `Data/`（`AppPaths`、`SettingsStore`、`ConversationStore`、`AssetStore`、`UsageStore`、`DpapiVault`） | 本地存储 / 偏好设置 / Keystore 加密 |
| 安全与确认 | `Core/SafetyPolicy.cs`、`EngineControl.cs`（暂停/停止/补充） | 对应安全策略与控制器 |
| 工具与资源 | `Core/ImageSupport.cs`、`ImageReferenceResolver.cs`、`WebToolService.cs`、`Data/AssetStore.cs` | 图片/资源库/工具调用对应模块 |
| 测试 | `tests/NovaPilot.Tests`（自写断言控制台运行器，63 项） | `app/src/test/java/com/novapilot/agent`（JUnit + coroutines-test + org.json） |

> 以上目录名来自两端工程；不同端的类名/文件名可能略有差异，以源码为准。新增跨端能力时，请同时更新本表。

## 2. 执行数据流

```
用户输入任务 / 对话
        │
        ▼
 AppController：解析附件、@资源引用、模式（Work / Chat）
        │
        ├─ Chat 模式 ──► ChatPromptBuilder（历史消息 + 记忆摘要 + 设备信息）──► 模型回复
        │
        └─ Work 模式
               │
               ▼
      观察观察上下文 ObservationProvider / ObservationBuilder
      （前台窗口/包名、可见窗口、控件树/节点树、截图（按需缩放）、坐标空间）
               │
               ▼
      PromptBuilder + 历史步骤 + 提醒（防打转/重复/失败反馈）
               │
               ▼
      ChatApiClient（OpenAI 兼容 /chat/completions；可故障转移；usage 记录）
               │
               ▼
      DecisionParser（JSON 容错解析、别名归一化、参数范围约束）
               │
               ▼
      DecisionPolicy（仅 v1.7.0 Windows：点击校准、重复拦截、自适应停顿）
               │
        ┌──────┴───────┐
        │ 需用户确认？  │──► 等待确认（ask_user / 敏感动作）
        └──────┬───────┘
               ▼
      WindowsDesktopController / Android 无障碍执行器
               │
               ▼
      动作结果反馈（含落点命中控件、窗口标题、错误原因）
               │
               ▼
      下一轮观察……直到 done / 用户停止 / 达到上限（默认 0=无上限）
```

## 3. 工作模式与对话模式

- **工作模式（Work）**：可调用观察与设备动作，按步执行任务并记录步骤。每步可暂停、停止、补充指令；完成后可把过程与结果沉淀为记忆摘要，供对话模式报告引用。
- **对话模式（Chat）**：不触发真实点击/输入，基于当前与历史对话、任务总结、记忆摘要和设备概况回答、复盘、提建议。用户可从历史任务发起「生成总结报告」或继续追问。
- 两种模式共享会话存储与 API 配置，但在 `AppController` 中走不同的提示词与执行路径，避免对话时误触设备（v1.6.0 起在两端落地）。

## 4. 观察与坐标空间

- 截图可能被缩放以控制 Token；所有坐标统一到「观察坐标空间」。动作执行前由平台层换算到物理屏幕坐标（`ToPhysical` / 缩放系数）。
- 控件树/节点树每个控件提供屏幕坐标与尺寸，Windows v1.7.0 起追加 `中心(cx,cy)` 与 `[禁用]`，并经过与截图一致的缩放。
- Android 使用无障碍 `boundsInScreen`；根节点/窗口坐标与截图（全屏或按应用）换算需遵循同样的一套缩放规则（v1.6.1 已统一坐标空间）。

## 5. 模型接入

- 默认配置指向 **DeepSeek 官方 API**：`https://api.deepseek.com/v1`，内置官方常用模型快捷项；用户填入自己的 API Key。
- 支持最多 6 套 OpenAI 兼容配置，自定义备注，随时切换；`/models` 扫描后由用户点选模型；配置切换不丢失当前会话。
- 支持 `usage` 统计与估算费用；开启故障转移时，遇到额度/限流/服务错误按顺序切换备用配置（`ProfileFailover`）。
- 若模型不支持视觉（`vision=false`），提示词与观察会走无截图降级路径。

## 6. 存储与隐私

- 数据目录不存放于源码仓库：Windows 通过 `AppPaths.ResolveDataDirectory()`（支持 `NOVAPILOT_DATA_DIR` 隔离，用于冒烟测试）；Android 使用应用私有存储。
- API Key：Windows 使用 DPAPI（`DpapiVault`）加密保存；Android 使用 Keystore 加密。日志与错误信息不得打印 Key。
- 仓库 `.gitignore` 排除 `bin/`、`obj/`、`build/`、`.gradle/`、`local.properties`、日志、临时目录、`data/`、`secrets/`、签名文件等。
- 测试可使用隔离数据目录，不接触用户真实配置。

## 7. 构建、测试与发布

- Windows：`dotnet build` → `dotnet run --project tests/... -c Release`（63 项）→ `dotnet publish -r win-x64 --self-contained false` → 删除 `.pdb` → 启动冒烟 `--smoke-test`（独立数据目录）→ 生成 ZIP 与 SHA-256。
- Android：`./gradlew testDebugUnitTest` → `./gradlew assembleDebug` / `assembleRelease`（个人侧载当前 release 用 debug 签名，正式发布前替换正式签名）。
- CI：GitHub Actions 在 push/PR 时分别运行 Windows（windows-latest，.NET 8）和 Android（ubuntu-latest，JDK 17）测试工作流；CI 不接触用户真实 API Key，也不调用真实模型 API。

## 8. 版本策略

- Windows 与 Android 版本号独立演进；根 README 的「双端版本一览」为唯一状态入口。
- 功能先在一端落地并通过测试后，在 CHANGELOG 记录；另一端同步后更新 `docs/ANDROID_SYNC.md` 的勾选项。
- 不把未在另一端实现的功能写成「双端已支持」；发布包与源码包由维护者手动制作并在 GitHub Releases 上传。