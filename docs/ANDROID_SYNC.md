# Android 与 Windows 对齐状态

最后更新：2026-12-20

## 当前版本

| 平台 | 仓库内版本 | 说明 |
|---|---|---|
| Windows | v1.7.0 | 本轮完成决策逻辑优化；63 项回归测试全部通过，Release 包启动冒烟通过 |
| Android | v1.6.1 | 上一稳定版，本轮**未改动功能代码**；源码与 Gradle 工程已整理进单仓库，仓库副本已离线重新运行 `testDebugUnitTest --rerun-tasks`：**232 项测试 / 22 个测试类全部通过、0 失败** |

> 说明：Android v1.6.1 的功能代码保持上一版本；本次单仓库整理时已从仓库目录强制重跑 JVM 单元测试（`./gradlew testDebugUnitTest --offline --no-daemon --rerun-tasks`，BUILD SUCCESSFUL）。同步 v1.7 时应再次跑全套并更新本文件。

## v1.7.0 判别能力对齐清单

| 能力 | 说明 | Windows v1.7.0 | Android 计划 |
|---|---|:---:|:---:|
| 控件中心坐标输出 | 控件树每行带 `中心(cx,cy)` | ✅ | ⬜ v1.7 待移植 |
| 禁用控件标记 | 行尾 `[禁用]`，不参与吸附 | ✅ | ⬜ v1.7 待移植 |
| BFS 控件采集 | 同层优先 + 交互控件加权 + 条数/深度/耗时预算 | ✅ | ⬜ v1.7 待移植 |
| 点击自动校准（≤18px） | 未落在控件内但靠近已命名可用控件 → 点中心并反馈 | ✅ | ⬜ v1.7 待移植 |
| 落点命中/最近控件反馈 | 点击后说明命中最小控件或 80px 内最近可用控件 | ✅ | ⬜ v1.7 待移植 |
| 标题+控件树+截图联合指纹 | 防止静态控件树忽略画面变化 | ✅ | ⬜ v1.7 待移植 |
| 重复动作第 2 次提醒 / 第 3 次阻止 | 仅设备动作；A-B-A-B 两步循环提醒 | ✅ | ⬜ v1.7 待移植 |
| 条件等待 `wait(until_text/until_window)` | 轻量轮询、成功即继续、超时提示 | ✅ | ⬜ v1.7 待移植 |
| 自适应最短停顿 | `max(设置值, 动作最短时间)` | ✅ | ⬜ v1.7 待移植 |
| 六步决策流程提示词 | 观察→完成判定→加载判断→可靠性排序→自检→核对 | ✅ | ⬜ v1.7 待移植 |
| `hold_and_click` 键鼠同时动作 | Windows 键鼠语义；Android 多指 `combo` 不等同 | ✅ | ➖ 不直接移植；改成平台说明 |
| 多指组合手势 `combo` | Android 无障碍多指手势 | ➖ 桌面暂无 | ✅ 已有 |
| 21 动作别名兼容 | `right_click`/`middle_click`/`hold_click` 等 | ✅ | ⬜ v1.7 待移植（平台可映射部分） |
| `DecisionPolicy` 纯逻辑单测 | 7 项 V170Tests | ✅ | ⬜ 同步时新增 Kotlin 对照测试 |

图例：✅ 已有；⬜ 计划/待办；➖ 不适用或平台独有。

## 两端已对齐的能力（截至 v1.6.1）

- 双模式（工作模式 / 对话模式）、任务总结报告与基于历史对话的追问；
- 图片附件发送、按图片名/资源库名识别、`view_image`；
- 个人资源库 CRUD、`@` 引用、备份导入导出；
- 官方 DeepSeek 默认配置、最多 6 套 API 配置+自定义备注+随时切换、`/models` 扫描选择；
- 默认无步数上限（0=无上限）、随时停止/暂停/补充指令；
- API `usage` 解析、用量统计与费用估算、失败自动切换；
- 防打转（连续 3 步警告 / 6 步自动暂停、有交互控制时）；
- 精确点击提示词与点击反馈（落点命中/未命中/最近控件提示）；
- 坐标空间统一与点击换算修复（v1.6.1）。

## 移植时注意

1. 先读 [DECISION_LOGIC.md](DECISION_LOGIC.md) 和 Windows `Core/DecisionPolicy.cs`；纯函数优先 1:1 移植并配对照测试。
2. Android 观察采集位于 `app/src/main/java/com/novapilot/agent/accessibility/ObservationBuilder.kt`；引擎与解析位于 `core/`；现有测试约 21 个文件，包含 `ClickPrecisionV161Test`、`GesturePlannerTest` 等。
3. `hold_and_click` 是 Windows 键鼠动作；Android 已有 `combo` 多指手势，提示词中不要混用语义，若映射成「按住某点同时点击别处」需先确认无障碍手势是否支持并发派发。
4. 条件等待轮询应避免反复拉起无障碍事件广播导致界面/日志抖动，Windows 用 `PeekObservation`（`Capture(false)`）的思路可映射为轻量快照。
5. 移植完成后：
   - 更新 `android/app/build.gradle.kts` 的 `versionCode` / `versionName`；
   - 跑 `./gradlew testDebugUnitTest` 与 `./gradlew assembleDebug`；
   - 更新 `android/README.md`、`CHANGELOG.md`、根 README 版本表与本文件勾选项；
   - 在 GitHub Release 附上新 APK 与说明。

## 已知差异

- Windows v1.7.0 有 `hold_and_click`、条件等待、自动校准与联合指纹；Android 暂未具备。
- Android 有全局无障碍服务与多指 `combo` 手势；Windows 无对应移动端语义。
- Android release 侧载构建目前使用 debug 签名（见 `app/build.gradle.kts` 注释），上架商店前需替换正式签名；Windows 未签名，首次运行可能触发 SmartScreen 提示。