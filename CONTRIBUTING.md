# 参与贡献

欢迎 Issue、文档修正和 Pull Request！这是一个个人维护的双端项目，提交前请先阅读本说明。

## 开始之前

1. 搜索已有 Issue，避免重复。
2. 涉及安全漏洞请走 [SECURITY.md](SECURITY.md)，不要公开提 Issue。
3. 大的功能改动建议先开 Issue 讨论方案，尤其是新增动作、改变默认模型配置或安全确认策略。

## 开发环境

- **Windows**：.NET 8 SDK（x64），Windows 10/11。在 `windows/` 目录构建、测试。
- **Android**：JDK 17、Android SDK 34、Gradle Wrapper 8.7。在 `android/` 目录运行 `./gradlew testDebugUnitTest`。
- 提交前请确保不包含任何密钥、`local.properties`、签名文件、构建产物或调试日志。

## 代码与测试约定

- **决策逻辑优先写成纯函数/纯类**（参考 `windows/src/NovaPilot.Windows/Core/DecisionPolicy.cs`），把坐标、字符串解析、指纹、循环保护从 Win32/UIA 中分离，便于单测和向 Android 移植。
- 新增或修改动作解析时同步更新：解析器、提示词动作表、`SafetyPolicy`（如涉及敏感操作）、摘要文本和测试。
- 修复 bug 请附回归测试；Windows 测试为新测试文件或追加到 `V170Tests.cs` 并在 `tests/NovaPilot.Tests/Program.cs` 注册；Android 测试放 `android/app/src/test/java/com/novapilot/agent/`。
- 不提交 `bin/`、`obj/`、`build/`、`.gradle/`、`*.log`、截图临时目录等；`git status` 应保持干净。
- 注释与用户可见文案以中文为主，代码标识符用英文；不要夸大未验证的能力。

## 提交信息

推荐使用 Conventional Commits 风格：

```
feat(windows): 增加条件等待 until_window
fix(android): 修正无障碍坐标换算
docs: 补充决策逻辑说明
test(windows): 覆盖 hold_and_click 参数校验
```

## Pull Request 检查清单

- [ ] 改动聚焦，描述中说明动机与行为变化
- [ ] Windows `dotnet run --project windows/tests/NovaPilot.Tests/NovaPilot.Tests.csproj -c Release` 通过（如触及 Windows）
- [ ] Android `./gradlew testDebugUnitTest` 通过（如触及 Android；若本机无 SDK 请在 PR 中说明）
- [ ] 涉及界面改动请附截图或说明
- [ ] 没有提交任何 API Key、密钥、签名材料、本机配置或构建产物
- [ ] 更新了相关 README / CHANGELOG（如面向用户的行为改变）