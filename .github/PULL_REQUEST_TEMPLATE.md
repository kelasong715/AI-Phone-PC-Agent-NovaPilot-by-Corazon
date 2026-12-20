## 改动概述

<!-- 说明这个 PR 解决什么问题、行为有什么变化。关联 Issue：Fixes #123 -->

## 涉及平台

- [ ] Windows（`windows/`）
- [ ] Android（`android/`）
- [ ] 文档 / CI / 仓库工程化

## 验证情况

- [ ] Windows：`dotnet run --project windows/tests/NovaPilot.Tests/NovaPilot.Tests.csproj -c Release` 通过（共 63 项或注明新增数量）
- [ ] Windows：Debug 构建通过
- [ ] Android：`./gradlew testDebugUnitTest` 通过（如未运行请说明原因，例如无 Android SDK）
- [ ] 涉及 UI 的改动已附截图或文字说明
- [ ] 涉及新动作/提示词/安全确认的改动已同步更新测试与文档

## 安全检查

- [ ] 没有提交 API Key、DPAPI/Keystore 密文、`local.properties`、签名密钥、本机截图/对话/日志
- [ ] 没有改变敏感操作的确认策略而未说明
- [ ] 没有伪造测试结果或夸大未验证的能力

## 备注

<!-- 需要维护者注意的兼容性、迁移或发布事项 -->