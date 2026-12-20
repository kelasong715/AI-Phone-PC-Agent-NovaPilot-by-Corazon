using System.Runtime.InteropServices;

namespace NovaPilot.Platform;

/// <summary>Win32 剪贴板读写（不依赖 WPF STA 线程，可在任务线程里安全调用）。</summary>
public static class ClipboardHelper
{
    private const uint CF_UNICODETEXT = 13;
    private const uint GMEM_MOVEABLE = 0x0002;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool OpenClipboard(IntPtr hWndNewOwner);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool CloseClipboard();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool EmptyClipboard();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr GetClipboardData(uint uFormat);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr SetClipboardData(uint uFormat, IntPtr hMem);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool IsClipboardFormatAvailable(uint format);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalAlloc(uint uFlags, UIntPtr dwBytes);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalLock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GlobalUnlock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalFree(IntPtr hMem);

    public static bool TryGetText(out string text, out string error)
    {
        text = "";
        error = "";
        try
        {
            if (!IsClipboardFormatAvailable(CF_UNICODETEXT))
            {
                error = "剪贴板中没有文本内容";
                return false;
            }
            if (!OpenWithRetry())
            {
                error = "无法打开剪贴板（可能被其它程序占用）";
                return false;
            }
            try
            {
                var handle = GetClipboardData(CF_UNICODETEXT);
                if (handle == IntPtr.Zero)
                {
                    error = "剪贴板中没有可读取的文本";
                    return false;
                }
                var ptr = GlobalLock(handle);
                if (ptr == IntPtr.Zero)
                {
                    error = "锁定剪贴板内存失败";
                    return false;
                }
                try
                {
                    text = Marshal.PtrToStringUni(ptr) ?? "";
                    return true;
                }
                finally
                {
                    GlobalUnlock(handle);
                }
            }
            finally
            {
                CloseClipboard();
            }
        }
        catch (Exception ex)
        {
            error = "读取剪贴板失败：" + ex.Message;
            return false;
        }
    }

    public static bool TrySetText(string text, out string error)
    {
        error = "";
        var value = text ?? "";
        try
        {
            if (!OpenWithRetry())
            {
                error = "无法打开剪贴板（可能被其它程序占用）";
                return false;
            }
            try
            {
                if (!EmptyClipboard())
                {
                    error = "清空剪贴板失败";
                    return false;
                }
                var bytes = (UIntPtr)((value.Length + 1) * 2);
                var hGlobal = GlobalAlloc(GMEM_MOVEABLE, bytes);
                if (hGlobal == IntPtr.Zero)
                {
                    error = "分配剪贴板内存失败";
                    return false;
                }
                var ptr = GlobalLock(hGlobal);
                if (ptr == IntPtr.Zero)
                {
                    GlobalFree(hGlobal);
                    error = "锁定剪贴板内存失败";
                    return false;
                }
                try
                {
                    if (value.Length > 0) Marshal.Copy(value.ToCharArray(), 0, ptr, value.Length);
                    Marshal.WriteInt16(ptr, value.Length * 2, 0);
                }
                finally
                {
                    GlobalUnlock(hGlobal);
                }
                if (SetClipboardData(CF_UNICODETEXT, hGlobal) == IntPtr.Zero)
                {
                    GlobalFree(hGlobal);
                    error = "写入剪贴板失败";
                    return false;
                }
                return true;
            }
            finally
            {
                CloseClipboard();
            }
        }
        catch (Exception ex)
        {
            error = "写入剪贴板失败：" + ex.Message;
            return false;
        }
    }

    private static bool OpenWithRetry()
    {
        for (var i = 0; i < 6; i++)
        {
            if (OpenClipboard(IntPtr.Zero)) return true;
            Thread.Sleep(35);
        }
        return false;
    }
}