# 决策逻辑规范：观察 → 判断 → 点击 → 停顿 → 防循环

本文档描述 Windows v1.7.0 落地的判别逻辑，作为 Android 后续同步的蓝本。实现代码见：

- `windows/src/NovaPilot.Windows/Core/DecisionPolicy.cs`（纯逻辑，可单测）
- `windows/src/NovaPilot.Windows/Core/AgentEngine.cs`（主循环接线）
- `windows/src/NovaPilot.Windows/Core/DecisionParser.cs`（动作解析与参数归一化）
- `windows/src/NovaPilot.Windows/Core/PromptBuilder.cs`（系统提示词）
- `windows/src/NovaPilot.Windows/Platform/WindowInspector.cs`（控件树采集）
- `windows/src/NovaPilot.Windows/Platform/ObservationProvider.cs`（坐标缩放与中心坐标）
- `windows/src/NovaPilot.Windows/Platform/InputSimulator.cs`（`HoldKeysAndClick`）

核心思想：**先让模型看到可靠的信息，再用程序兜底减少低级错误，用反馈让模型自己纠正。** 纯靠提示词「请点准一点」效果有限，必须把控件中心、命中结果、校准动作变成数据和执行层行为。

## 1. 观察层：控件树怎么给

### 1.1 输出格式

每个控件一行：

```
[序号] 类型 "名称" @ (x,y,宽,高) 中心(cx,cy) [禁用]
```

- `中心` 缺失的旧式行也能解析（`DecisionPolicy.ParseUiRects` 容错，回退 `x + w/2, y + h/2`）。
- `[禁用]` 表示控件不可用：不参与点击吸附，并在落点命中时提示模型。
- 坐标与截图使用同一观察坐标空间；`ObservationProvider` 缩放了 `x/y/w/h` 后必须重新计算并写回 `中心(cx,cy)`。

### 1.2 采集策略（Windows）

- **BFS 广度优先**：旧版 DFS 会扎进左侧分支，屏幕主要按钮反而丢失；BFS 保证同层主要控件优先出现。
- 约束：最大深度 8、visited 上限 360、总耗时预算约 1100ms、每窗口最多 **60** 行。
- 打分优先级（高到低）：
  1. 交互控件：Button / MenuItem / TabItem / Hyperlink / SplitButton 再加权；
  2. Edit / Document / ComboBox 次之；
  3. 有 Name 的控件 +120，启用状态 +20；
  4. 禁用控件大幅降权；
  5. 再后是 Text / Image、普通控件；
  6. 容器最低，最多保留 8 个（名称含「输入」的容器例外，防止密码框/编辑区被裁掉）。
- 入队阈值：候选数达到 `maxCount * 4` 后停止扩张，避免树无限大拖慢每轮观察。

Android 对照：`AccessibilityNodeInfo` 遍历改为同层优先（BFS 队列），按 `isClickable` / `isEnabled` / `className` / `text` / `contentDescription` 映射同一套打分；`boundsInScreen` 输出中心坐标；只输出有信息量的节点，限制总条数与耗时。

## 2. 决策策略层 `DecisionPolicy`

### 2.1 点击自动校准 `OptimizeClick(decision, obs)`

仅处理 `click` / `multi_click`：

1. 没有 UI 控件信息 → 不改。
2. 落点在任一控件矩形内部（含禁用）→ **不改**。原因：滑块、画布、拖拽起点等需要精确点在控件内部指定位置，不能粗暴移到中心。
3. 落点在所有控件之外：找最近「已命名且未禁用」控件的边缘距离：
   - 距离 `<= 18` 坐标像素 → 改点该控件中心 `(x + w/2, y + h/2)`；
   - 返回 `ClickOptimization(Decision, Adjusted, Note)`，例如：
     `落点 (98, 112) 距控件「确定」边缘仅 2 像素，已自动校准到控件中心 (125, 115)`。
4. 禁用控件不吸附；距离超过 18 像素不吸附。

执行层把 `Note` 作为反馈告诉模型：「决策优化：…。请在下一步核对…」，避免模型误以为点击的是原本位置。

### 2.2 落点描述 `DescribeClickTarget(obs, x, y)`

- 命中：取包含落点的**最小面积**控件（嵌套控件里最具体的那一个）；若该控件禁用，附加禁用提示。
- 未命中：若 80 像素内存在最近可用控件，输出 `最近控件「发送」中心(130,215)，相距 N 像素；可优先用 click_text 或改点其中心`。
- 无控件信息：保持「当前观察没有控件信息」。
- 用途：每次点击后反馈「点到了什么」，让模型知道是否点错，而不是盲目继续。

### 2.3 界面指纹 `UiFingerprint(obs)`

```
SHA-256( 前台窗口标题 + "\n" + 拼接后的 UI 控件树 + "\n" + 截图字节的 SHA-256 )
```

- 三者联合，而不是「有控件树就不看截图」。解决：网页滚动、视频/游戏画布、自绘 UI 在控件树不变时画面已变化，旧逻辑误判「界面无进展」。
- 无 UI 有截图也能生成指纹；两者都没有返回 `null`。
- 用于：连续无变化计数（第 3 步警告、第 6 步自动暂停，仅在可交互控制存在时启用）、重复动作判定中的 `lastScreenUnchanged`。

### 2.4 防重复与防循环 `DecisionLoopGuard`

- 动作签名 = 动作名 + 排序后的参数（**不含 thought**，因为同一动作换个想法仍是同一动作）。
- 仅对设备动作（`AgentActions.IsDeviceAction`）生效，`wait`/工具等不拦截。
- 输入：当前 decision、`lastAttemptBad = 上一动作失败 || 上一次观察后界面无变化`。
- 规则：
  1. 同一签名连续第 2 次且 `lastAttemptBad` → 返回警告【重复动作提醒】但**允许执行**一次；
  2. 同一签名连续第 3 次且 `lastAttemptBad` → `Blocked = true`，反馈含「已阻止重复执行 / 请立刻换一种做法」；引擎写一条 `ActionType = "decision_guard"` 的步骤并计入失败反馈，不真的动桌面，也不污染循环历史；
  3. 历史最近 4 个签名出现 `A-B-A-B` → 返回「两步循环」警告（允许执行）；
  4. 其他情况放行。
- `Record()` 仅记录实际执行的设备动作，内部 history 最多保留 8 个；`Reset()` 在新任务/用户补充指令后清零。
- 连续无变化的旧机制保留：3 步警告、6 步自动暂停（有 Control 时）。

### 2.5 自适应停顿 `SettleDelayMs(decision, configuredMinMs)`

```
实际延迟 = max(设置值, 动作最短稳定时间)
```

| 动作 | 最短稳定时间 |
|---|---:|
| open_app | 800 ms |
| open_url | 900 ms |
| click | 160 ms |
| multi_click | 180 ms |
| click_text | 180 ms |
| hold_and_click | 180 ms |
| key | 140 ms |
| type | 100 ms |
| scroll | 180 ms |
| drag | 80 ms |
| wait / 工具 / 其他 | 0 ms（wait 本身已等待） |

设置页默认 `StepDelayMs = 500`，允许用户调低到 0 追求速度；即便设 0，程序仍按上表保底，避免动作还没被系统处理就观察下一帧。老旧机器/慢网页可调高。

## 3. 动作集合与参数契约（21 个动作）

基础动作：`click`、`multi_click`、`click_text`、`right_click`、`middle_click`、`double_click`、`type`、`key`、`scroll`、`drag`、`open_app`、`open_url`、`wait`、`think`、`done`、`ask_user`、`view_image`、`web_search`、`web_fetch`、`hold_and_click` 及内部/工具块等（以 `AgentActions.All` 为准）。

### 3.1 新增 `hold_and_click`

用途：游戏/三维软件里边跑边放技能、按住 Shift 连选、按住修饰键点击等。

```json
{"action":"hold_and_click","keys":"W","x":960,"y":540,"button":"left","count":3,"interval_ms":120,"hold_ms":1200,"thought":"按住前进并连点技能"}
```

- `keys` 必填（别名 `key` / `combo` / `hold` / `hold_keys` / `text` / `value`），支持 `Ctrl+Shift` 这类组合，`+` 归一化；
- `x`、`y` 必填；`button` 默认 `left`，支持 `right` / `middle`；
- `count`：1~10，默认 1（越界 clamp）；
- `interval_ms`：50~2000，默认 100（clamp）；
- `hold_ms`：100~15000，默认 **500**，兼容 `duration_ms`（clamp）；
- 执行顺序：按下修饰键 → 按下主键 → 移动鼠标 → 等 30ms → 按下/松开鼠标 count 次（每次间隔 ≥40ms）→ 补足剩余 `hold_ms`（可被取消）→ `finally` 逆序释放主键、修饰键。
- 至少要求一个非修饰主键，否则报参数错误；取消或异常不得卡键。
- 摘要示例：`按住 W 并左键点击 (x,y) n 次（按住 500 ms）`。
- 别名为 `hold_click` / `key_click` / `combo_click` / `move_while_click`。安全确认列表包含该动作。

### 3.2 条件等待 `wait`

两种模式：

1. **旧固定等待**：未提供 `until_text` / `until_window` 时按 `ms` 延时，完全兼容旧行为。
2. **条件等待**：至少一个 until 非空时：
   - `until_text`（别名 `until_text` / `until` / `expect_text` / `expect` / `text`）：前台窗口标题、可见窗口、UI 行任一出现该文字（忽略大小写）即满足；
   - `until_window`（别名 `until_window` / `window` / `until_title` / `title`）：前台标题或可见窗口匹配即满足；
   - `timeout_ms`（别名 `timeout`）：默认 8000，范围 200~15000；
   - `poll_ms`：默认/非法回落 250，范围 100~1500；
   - 输出参数同时带 `ms = timeout_ms` 兼容旧字段；
   - 轮询优先使用 `PeekObservation`（`Capture(false)`，不触发界面「正在观察屏幕/等待模型决策」状态闪烁，不抢占 Control 暂停状态）；
   - 成功反馈：`等待成功：… 已出现（耗时 N 毫秒）`；超时反馈：`等待超时（N 毫秒）：界面仍未出现…不要原样重复…`。
   - 例外/异常按条件未满足处理；取消正常向上抛出。

### 3.3 别名兼容

| 别名 | 归一化 |
|---|---|
| `right_click` / `rightclick` | 动作 `click`，`button` 强制 `right`（覆盖缺省或错误值） |
| `middle_click` / `middleclick` | 动作 `click`，`button` 强制 `middle` |
| `hold_click` / `key_click` / `combo_click` / `move_while_click` | `hold_and_click` |
| `wait_for` / `wait_until` | `wait` |

`key` 与 `hold_and_click` 共用 `NormalizeKeyChord` 做组合键规范化。

## 4. 主循环接线（伪代码）

```
for each step (0 = unlimited):
    obs = capture()                      # 标题、窗口、UI 行、截图、坐标
    fp = UiFingerprint(obs)              # 关闭 Control 也计算
    if fp != null && fp == lastFp: unchangedCount++; else unchangedCount = 0
    lastFp = fp

    prompt = BuildObservationPrompt(obs) + reminders(stagnation, policyWarning, snapNote)
    decision = Parse(model(prompt))

    if IsDeviceAction(decision):
        decision, snapNote = OptimizeClick(decision, obs)     # 执行前校准
        inspect = loopGuard.Inspect(decision, lastActionFailed || lastScreenUnchanged)
        if inspect.Blocked:
            record step ActionType="decision_guard"; executedActions++
            policyWarning = inspect.Message
            feedback = inspect.Message
            delay 180ms; continue                              # 不执行、不 Record
        policyWarning = inspect.Warning

        if decision.Action != wait: lastScreenUnchanged = false   # 设备动作可能改变画面
        result = Execute(decision)
        lastActionFailed = result.Failed
        loopGuard.Record(decision)                             # 只记录实际执行
        if result includes "落点": append 核对提示
        if snapNote != "": prepend "决策优化：{snapNote}…"
        delay(SettleDelayMs(decision, settings.StepDelayMs))
    else if decision.Action == wait:
        result = ExecuteWaitAsync(decision)                    # 条件轮询或固定延迟
    else:
        execute tool / think / done / ask_user as usual
```

要点：

- 拦截重复时 `executedActions++` 让任务达到步数上限后也能正确结束，不会无限卡在 guard；但不调用 `Record`，历史不被重复签名填满。
- 解析失败、视觉降级、用户拒绝确认都同步维护 `lastActionFailed` 与 `lastScreenUnchanged`，避免旧状态误导下一步。
- 点击结果文本含「落点」时，反馈追加核对提示（v1.6.1 起）；v1.7.0 的 `snapNote` 进一步告知已自动移动到哪个中心。

## 5. 提示词决策框架（摘要）

系统提示词 `PromptBuilder.SystemPrompt` 的骨架：

1. **核心原则**：灵活、善用外部工具/豆包/搜索、失败复盘换方法、不编造结果。
2. **每轮六步**：
   1. 任务是否已完成（是 → done）；
   2. 看现场：弹窗/对话框/菜单是否遮挡、焦点在哪；
   3. 判断加载状态（加载中 → 条件 wait，不盲点）；
   4. 选择最可靠动作：`click_text` > `key`/`type` > `open_app`/`open_url` > 控件中心坐标 > 截图估算；
   5. 动手前自检：坐标是否落在控件内、按钮是否禁用、是否可能误触；
   6. 动手后核对落点与界面变化，错了立刻纠正（Esc、Alt+Left、换控件）。
3. **JSON 输出格式** + 21 个动作参数说明（含 `hold_and_click`、条件 `wait`）。
4. **坐标与点击精度**：优先抄 `中心(cx,cy)`；禁用控件不点；理解 18 像素自动校准；截图估算需说明依据。
5. **思考/停顿/验证节奏**：简单任务直接做；复杂任务先规划一次；连续 `think` ≤2；加载才 `wait`；点击后程序自动停顿；重复动作第 2 次提醒第 3 次阻止；能用 `multi_click` / `hold_and_click` / 剪贴板批量完成就别拆成十步。
6. **15 条执行规则**：保留安全确认、UAC、`ask_user`、外部工具、资源库、图片引用等约束。

Android 同步时，动作表、别名、条件与顺序保持一致；涉及 Android 特有手势（多指 `combo`）的说明单独保留在提示词平台差异段。

## 6. 反馈文案约定

| 场景 | 反馈/提醒示例 |
|---|---|
| 自动校准 | `决策优化：落点 (98, 112) 距控件「确定」边缘仅 2 像素，已自动校准到控件中心 (125, 115)。请在下一步核对…` |
| 点击命中 | `…落点 (125,115) 命中控件「确定」…` |
| 点击未命中但附近有控件 | `…落点未命中控件（最近控件「发送」中心(130,215)，相距 12 像素；可优先用 click_text 或改点其中心）…` |
| click_text 找不到 | `未找到文字「…」…当前窗口可见控件示例：「…」「…」…` |
| 重复警告 | `【重复动作提醒】…`（允许本次，要求下次换方法） |
| 重复阻止 | `已阻止重复执行…请立刻换一种做法…` |
| 条件等待成功/超时 | `等待成功：… 已出现（耗时 N 毫秒）` / `等待超时（N 毫秒）：界面仍未出现…不要原样重复…` |
| 防打转暂停 | 连续 6 步界面无变化（有交互控制时）自动暂停并提示用户/模型 |

## 7. 测试覆盖（Windows v1.7.0）

`tests/NovaPilot.Tests/V170Tests.cs` 7 项：

1. `Policy_ClickSnapAndDescribe`：中心解析、18 像素内吸附、禁用不吸附、超过不吸附、落点命中/最近控件描述。
2. `Parser_HoldAndClickAndConditionalWait`：`hold_and_click` 默认值/clamp/别名、`right_click`/`middle_click` 强制按钮、条件 wait 参数与摘要。
3. `Policy_LoopGuard`：第 2 次警告、第 3 次阻止、A-B-A-B 警告、成功/非设备动作不误拦、Reset。
4. `Engine_AutoSnapAndRepeatGuard`：引擎对话/动作流下自动校准生效并反馈、重复第 3 次阻止写 `decision_guard`。
5. `Engine_ConditionalWait`：`until_text` 轮询成功即返回、超时消息。
6. `Policy_UiFingerprint`：标题/控件树相同但截图变化 → 指纹不同；缺 UI 有截图仍可计算。
7. `Policy_PromptSafetyAndPacing`：系统提示词包含 21 动作和新流程、自适停顿表、敏感确认包含 `hold_and_click`。

## 8. Android 移植清单（建议顺序）

1. 在 `core/` 新增 `DecisionPolicy.kt`，先原样复刻常量与纯函数（`parseUiRects`、`optimizeClick`、`describeClickTarget`、`uiFingerprint`、`settleDelayMs`、`DecisionLoopGuard`），补 JUnit 对照测试；
2. 改 `ObservationBuilder.kt`：BFS + 加权 + 上限 + 输出中心坐标/禁用标记；截图缩放后同步缩放中心；
3. 改 `AgentEngine.kt`：接入联合指纹（含截图字节哈希）、校准、guard、自适应停顿、条件等待（轮询轻量观察，不闪烁悬浮胶囊/不抢暂停控制）；
4. 改 `DecisionParser.kt` / `PromptBuilder.kt`：同步动作与别名（Android 已有 `combo` 多指手势，不要把 `hold_and_click` 的键盘语义硬套给 Android，如无对应能力应在提示词说明或映射到长按/组合手势）；
5. 更新 `SafetyPolicy` 等确认逻辑并补测试；由 Gradle 跑全套回归；
6. 在 `docs/ANDROID_SYNC.md` 勾选进度并更新版本号、CHANGELOG 与根 README 版本表。

> 注意：自动校准依赖「已命名且未禁用控件矩形」。Android 无障碍树若无名称但可点击的按钮，可按 `contentDescription` / 子节点文本补全名称；未命名控件不应被吸附，以免误点。