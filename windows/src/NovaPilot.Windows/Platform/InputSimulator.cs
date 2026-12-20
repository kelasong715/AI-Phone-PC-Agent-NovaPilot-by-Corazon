using System.ComponentModel;
using System.Runtime.InteropServices;

namespace NovaPilot.Platform;

public static class InputSimulator
{
    private static readonly object Gate = new();

    private static int VirtualLeft => Win32.GetVirtualLeft();
    private static int VirtualTop => Win32.GetVirtualTop();
    private static int VirtualWidth => Win32.GetVirtualWidth();
    private static int VirtualHeight => Win32.GetVirtualHeight();

    public static void MoveTo(int physicalX, int physicalY)
    {
        var dx = (int)Math.Round((physicalX - VirtualLeft) * 65535.0 / Math.Max(1, VirtualWidth - 1));
        var dy = (int)Math.Round((physicalY - VirtualTop) * 65535.0 / Math.Max(1, VirtualHeight - 1));
        dx = Math.Clamp(dx, 0, 65535);
        dy = Math.Clamp(dy, 0, 65535);
        SendMouse(Win32.MOUSEEVENTF_MOVE | Win32.MOUSEEVENTF_ABSOLUTE | Win32.MOUSEEVENTF_VIRTUALDESK, dx, dy, 0);
    }

    public static void Click(int physicalX, int physicalY, string button, int count, int intervalMs, CancellationToken ct = default)
    {
        lock (Gate)
        {
            ct.ThrowIfCancellationRequested();
            MoveTo(physicalX, physicalY);
            if (ct.WaitHandle.WaitOne(20)) ct.ThrowIfCancellationRequested();
            var (down, up) = ButtonFlags(button);
            for (var i = 0; i < count; i++)
            {
                ct.ThrowIfCancellationRequested();
                SendMouse(down, 0, 0, 0);
                var canceledDuringPress = ct.WaitHandle.WaitOne(20);
                SendMouse(up, 0, 0, 0);
                if (canceledDuringPress) ct.ThrowIfCancellationRequested();
                if (i < count - 1 && ct.WaitHandle.WaitOne(Math.Max(40, intervalMs - 40)))
                {
                    ct.ThrowIfCancellationRequested();
                }
            }
        }
    }

    public static void Drag(int fromX, int fromY, int toX, int toY, int durationMs, CancellationToken ct = default)
    {
        lock (Gate)
        {
            ct.ThrowIfCancellationRequested();
            MoveTo(fromX, fromY);
            if (ct.WaitHandle.WaitOne(60)) ct.ThrowIfCancellationRequested();
            SendMouse(Win32.MOUSEEVENTF_LEFTDOWN, 0, 0, 0);
            try
            {
                if (ct.WaitHandle.WaitOne(40)) ct.ThrowIfCancellationRequested();
                var steps = Math.Clamp(durationMs / 12, 8, 240);
                var stepDelay = Math.Max(4, durationMs / steps);
                for (var i = 1; i <= steps; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    var t = i / (double)steps;
                    var x = (int)Math.Round(fromX + (toX - fromX) * t);
                    var y = (int)Math.Round(fromY + (toY - fromY) * t);
                    MoveTo(x, y);
                    if (ct.WaitHandle.WaitOne(stepDelay)) ct.ThrowIfCancellationRequested();
                }
                if (ct.WaitHandle.WaitOne(80)) ct.ThrowIfCancellationRequested();
            }
            finally
            {
                // 即使中途停止或出错也要松开左键，避免鼠标一直处于按下状态
                SendMouse(Win32.MOUSEEVENTF_LEFTUP, 0, 0, 0);
            }
        }
    }

    public static void Scroll(int physicalX, int physicalY, int clicks)
    {
        lock (Gate)
        {
            MoveTo(physicalX, physicalY);
            Thread.Sleep(30);
            var delta = unchecked((uint)(clicks * 120));
            SendMouse(Win32.MOUSEEVENTF_WHEEL, 0, 0, delta);
        }
    }

    private sealed record ParsedChord(List<(ushort vk, bool extended)> Modifiers, List<(ushort vk, bool extended)> MainKeys);

    private static ParsedChord ParseChord(string keys)
    {
        var tokens = keys.Split('+', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Where(t => t.Length > 0)
            .ToList();
        if (tokens.Count == 0) throw new ArgumentException("按键不能为空");

        var modifiers = new List<(ushort vk, bool extended)>();
        var extraModifiers = new List<ushort>();
        var mainKeys = new List<(ushort vk, bool extended)>();

        foreach (var token in tokens)
        {
            var lower = token.ToLowerInvariant();
            switch (lower)
            {
                case "ctrl":
                case "control":
                    modifiers.Add((0x11, false));
                    continue;
                case "shift":
                    modifiers.Add((0x10, false));
                    continue;
                case "alt":
                case "option":
                    modifiers.Add((0x12, false));
                    continue;
                case "win":
                case "meta":
                case "super":
                case "cmd":
                case "command":
                case "lwin":
                    modifiers.Add((0x5B, true));
                    continue;
                case "rwin":
                    modifiers.Add((0x5C, true));
                    continue;
            }
            var resolved = ResolveKey(token, extraModifiers);
            mainKeys.Add(resolved);
        }

        // 额外修饰键（例如单字符符号需要 Shift）放在修饰键之前按下、最后释放
        foreach (var vk in extraModifiers.Distinct())
        {
            modifiers.Insert(0, (vk, false));
        }
        if (modifiers.Count == 0 && mainKeys.Count == 0)
        {
            throw new ArgumentException($"无法识别的按键组合：{keys}");
        }
        return new ParsedChord(modifiers, mainKeys);
    }

    public static void SendKeyChord(string keys)
    {
        lock (Gate)
        {
            var parsed = ParseChord(keys);
            var modifiers = parsed.Modifiers;
            var mainKeys = parsed.MainKeys;
            try
            {
                foreach (var mod in modifiers)
                {
                    SendKeyEvent(mod.vk, keyUp: false, extended: mod.extended);
                    Thread.Sleep(12);
                }
                foreach (var key in mainKeys)
                {
                    SendKeyEvent(key.vk, keyUp: false, extended: key.extended);
                    Thread.Sleep(15);
                    SendKeyEvent(key.vk, keyUp: true, extended: key.extended);
                    Thread.Sleep(12);
                }
            }
            finally
            {
                for (var i = modifiers.Count - 1; i >= 0; i--)
                {
                    SendKeyEvent(modifiers[i].vk, keyUp: true, extended: modifiers[i].extended);
                    Thread.Sleep(10);
                }
            }
        }
    }

    /// <summary>
    /// 按住一组按键不放，同时移动鼠标并点击（可连点），在 holdMs 内保持按键按下，最后无论成功、取消或异常都释放所有按键。
    /// 典型用途：游戏里按住 W 向前跑的同时按技能键，或按住 Shift 连点选择。
    /// </summary>
    public static void HoldKeysAndClick(
        string keys, int physicalX, int physicalY, string button, int count, int intervalMs, int holdMs, CancellationToken ct = default)
    {
        lock (Gate)
        {
            var parsed = ParseChord(keys);
            if (parsed.MainKeys.Count == 0)
                throw new ArgumentException("hold_and_click 的 keys 需要包含至少一个非修饰键，例如 W 或 Space");
            var modifiers = parsed.Modifiers;
            var mainKeys = parsed.MainKeys;
            var pressedMods = new List<(ushort vk, bool extended)>();
            var pressedKeys = new List<(ushort vk, bool extended)>();
            ct.ThrowIfCancellationRequested();
            try
            {
                foreach (var mod in modifiers)
                {
                    ct.ThrowIfCancellationRequested();
                    SendKeyEvent(mod.vk, keyUp: false, extended: mod.extended);
                    pressedMods.Add(mod);
                    Thread.Sleep(12);
                }
                foreach (var key in mainKeys)
                {
                    ct.ThrowIfCancellationRequested();
                    SendKeyEvent(key.vk, keyUp: false, extended: key.extended);
                    pressedKeys.Add(key);
                    Thread.Sleep(15);
                }

                // 先按下方向键/技能键，再把鼠标移到目标并点击；每次点击之间保持移动键按下
                MoveTo(physicalX, physicalY);
                if (ct.WaitHandle.WaitOne(30)) ct.ThrowIfCancellationRequested();
                var (down, up) = ButtonFlags(button);
                var started = Environment.TickCount64;
                for (var i = 0; i < Math.Max(1, count); i++)
                {
                    ct.ThrowIfCancellationRequested();
                    SendMouse(down, 0, 0, 0);
                    var canceledDuringPress = ct.WaitHandle.WaitOne(20);
                    SendMouse(up, 0, 0, 0);
                    if (canceledDuringPress) ct.ThrowIfCancellationRequested();
                    if (i < count - 1)
                    {
                        var rest = Math.Max(40, intervalMs - 40);
                        if (ct.WaitHandle.WaitOne(rest)) ct.ThrowIfCancellationRequested();
                    }
                }
                var elapsed = Environment.TickCount64 - started;
                var remaining = holdMs - elapsed;
                if (remaining > 0 && ct.WaitHandle.WaitOne((int)Math.Min(remaining, int.MaxValue)))
                    ct.ThrowIfCancellationRequested();
            }
            finally
            {
                // 必须逆序释放按键，尤其是先松开方向键再松开修饰键，避免角色一直移动或 Shift 卡住
                for (var i = pressedKeys.Count - 1; i >= 0; i--)
                {
                    SendKeyEvent(pressedKeys[i].vk, keyUp: true, extended: pressedKeys[i].extended);
                }
                for (var i = pressedMods.Count - 1; i >= 0; i--)
                {
                    SendKeyEvent(pressedMods[i].vk, keyUp: true, extended: pressedMods[i].extended);
                }
            }
        }
    }

    public static void TypeText(string text)
    {
        lock (Gate)
        {
            var i = 0;
            while (i < text.Length)
            {
                var c = text[i];
                if (c == '\r')
                {
                    i++;
                    continue;
                }
                if (c == '\n')
                {
                    if (i > 0)
                    {
                        // 不释放已发送的 Unicode 键（Unicode 模式是 down/up 独立发送）
                    }
                    SendKeyChord("Enter");
                    i++;
                    continue;
                }
                if (c == '\t')
                {
                    SendKeyChord("Tab");
                    i++;
                    continue;
                }

                // 批量发送 Unicode 字符，避免长文本触发过多系统调用
                var chunk = new List<Win32.INPUT>(64);
                while (i < text.Length)
                {
                    var ch = text[i];
                    if (ch is '\r' or '\n' or '\t') break;
                    chunk.Add(CreateUnicodeInput(ch, keyUp: false));
                    chunk.Add(CreateUnicodeInput(ch, keyUp: true));
                    i++;
                    if (chunk.Count >= 64) break;
                }
                if (chunk.Count > 0)
                {
                    SendInputs(chunk.ToArray());
                    Thread.Sleep(12);
                }
            }
        }
    }

    private static (ushort vk, bool extended) ResolveKey(string token, List<ushort> extraModifiers)
    {
        var lower = token.ToLowerInvariant();
        (int vk, bool ext)? mapped = lower switch
        {
            "enter" or "return" => (0x0D, false),
            "esc" or "escape" => (0x1B, false),
            "tab" => (0x09, false),
            "space" or "spacebar" => (0x20, false),
            "backspace" or "back" or "bksp" => (0x08, false),
            "delete" or "del" => (0x2E, true),
            "insert" or "ins" => (0x2D, true),
            "home" => (0x24, true),
            "end" => (0x23, true),
            "pageup" or "pgup" or "prior" => (0x21, true),
            "pagedown" or "pgdn" or "next" => (0x22, true),
            "up" or "arrowup" => (0x26, true),
            "down" or "arrowdown" => (0x28, true),
            "left" or "arrowleft" => (0x25, true),
            "right" or "arrowright" => (0x27, true),
            "printscreen" or "prtsc" or "snapshot" => (0x2C, true),
            "pause" or "break" => (0x13, false),
            "capslock" or "caps" => (0x14, false),
            "numlock" => (0x90, true),
            "scrolllock" => (0x91, false),
            "apps" or "contextmenu" or "menu" => (0x5D, true),
            "plus" => (0xBB, false),
            "minus" or "subtract" => (0xBD, false),
            "comma" => (0xBC, false),
            "period" or "dot" => (0xBE, false),
            "slash" => (0xBF, false),
            "backtick" or "grave" => (0xC0, false),
            "backslash" => (0xDC, false),
            "semicolon" => (0xBA, false),
            "quote" or "apostrophe" => (0xDE, false),
            "bracketleft" or "lbracket" => (0xDB, false),
            "bracketright" or "rbracket" => (0xDD, false),
            "win" or "lwin" => (0x5B, true),
            "rwin" => (0x5C, true),
            "volumeup" or "volup" => (0xAF, true),
            "volumedown" or "voldown" => (0xAE, true),
            "volumemute" or "mute" => (0xAD, true),
            "medianext" => (0xB0, true),
            "mediaprev" or "mediaprevious" => (0xB1, true),
            "mediastop" => (0xB2, true),
            "mediaplaypause" => (0xB3, true),
            _ => null
        };
        if (mapped != null) return (unchecked((ushort)mapped.Value.vk), mapped.Value.ext);

        if (lower.Length >= 2 && lower[0] == 'f' && int.TryParse(lower[1..], out var fnum) && fnum >= 1 && fnum <= 24)
        {
            return ((ushort)(0x70 + fnum - 1), false);
        }
        if (lower.Length == 1)
        {
            var ch = lower[0];
            if (ch >= 'a' && ch <= 'z') return ((ushort)(0x41 + (ch - 'a')), false);
            if (ch >= '0' && ch <= '9') return ((ushort)(0x30 + (ch - '0')), false);
            if (ch == '+') return (0xBB, false);
            if (ch == '-') return (0xBD, false);
        }
        if (token.Length == 1)
        {
            var vkScan = Win32.VkKeyScanW(token[0]);
            if (vkScan != -1)
            {
                var vk = (ushort)(vkScan & 0xFF);
                var shiftState = (vkScan >> 8) & 0xFF;
                if ((shiftState & 0x01) != 0) extraModifiers.Add(0x10);
                if ((shiftState & 0x02) != 0) extraModifiers.Add(0x11);
                if ((shiftState & 0x04) != 0) extraModifiers.Add(0x12);
                return (vk, false);
            }
        }
        throw new ArgumentException($"无法识别的按键：{token}");
    }

    private static (uint down, uint up) ButtonFlags(string button) => button switch
    {
        "right" => (Win32.MOUSEEVENTF_RIGHTDOWN, Win32.MOUSEEVENTF_RIGHTUP),
        "middle" => (Win32.MOUSEEVENTF_MIDDLEDOWN, Win32.MOUSEEVENTF_MIDDLEUP),
        _ => (Win32.MOUSEEVENTF_LEFTDOWN, Win32.MOUSEEVENTF_LEFTUP)
    };

    private static void SendMouse(uint flags, int dx, int dy, uint mouseData)
    {
        var input = new Win32.INPUT
        {
            type = Win32.INPUT_MOUSE,
            U = new Win32.INPUTUNION
            {
                mi = new Win32.MOUSEINPUT
                {
                    dx = dx,
                    dy = dy,
                    mouseData = mouseData,
                    dwFlags = flags,
                    time = 0,
                    dwExtraInfo = IntPtr.Zero
                }
            }
        };
        SendInputs(new[] { input });
    }

    private static void SendKeyEvent(ushort vk, bool keyUp, bool extended = false)
    {
        var flags = 0u;
        if (keyUp) flags |= Win32.KEYEVENTF_KEYUP;
        if (extended) flags |= Win32.KEYEVENTF_EXTENDEDKEY;
        var input = new Win32.INPUT
        {
            type = Win32.INPUT_KEYBOARD,
            U = new Win32.INPUTUNION
            {
                ki = new Win32.KEYBDINPUT
                {
                    wVk = vk,
                    wScan = 0,
                    dwFlags = flags,
                    time = 0,
                    dwExtraInfo = IntPtr.Zero
                }
            }
        };
        SendInputs(new[] { input });
    }

    private static Win32.INPUT CreateUnicodeInput(char ch, bool keyUp)
    {
        var flags = Win32.KEYEVENTF_UNICODE;
        if (keyUp) flags |= Win32.KEYEVENTF_KEYUP;
        return new Win32.INPUT
        {
            type = Win32.INPUT_KEYBOARD,
            U = new Win32.INPUTUNION
            {
                ki = new Win32.KEYBDINPUT
                {
                    wVk = 0,
                    wScan = ch,
                    dwFlags = flags,
                    time = 0,
                    dwExtraInfo = IntPtr.Zero
                }
            }
        };
    }

    private static void SendInputs(Win32.INPUT[] inputs)
    {
        var size = Marshal.SizeOf<Win32.INPUT>();
        var sent = Win32.SendInput((uint)inputs.Length, inputs, size);
        if (sent != inputs.Length)
        {
            var err = Marshal.GetLastWin32Error();
            throw new InvalidOperationException(
                $"系统拒绝了模拟输入（SendInput 返回 {sent}/{inputs.Length}，Win32 错误 {err}）。目标窗口可能以管理员权限运行，或当前处于锁屏/安全桌面。");
        }
    }
}