using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace NovaPilot.Platform;

public sealed record CaptureResult(bool Success, string? Base64, int Width, int Height, string? Error, long LatencyMs);

public static class DesktopCapture
{
    /// <summary>截取整个虚拟桌面（所有显示器），按比例缩小到 maxWidth 并编码为 JPEG Base64。</summary>
    public static CaptureResult CaptureVirtualScreen(int maxWidth = 1280, int jpegQuality = 68)
    {
        var sw = Stopwatch.StartNew();
        IntPtr srcDc = IntPtr.Zero, memDc = IntPtr.Zero, hBitmap = IntPtr.Zero, oldObj = IntPtr.Zero;
        try
        {
            var vx = Win32.GetVirtualLeft();
            var vy = Win32.GetVirtualTop();
            var width = Win32.GetVirtualWidth();
            var height = Win32.GetVirtualHeight();
            if (width <= 0 || height <= 0) return Fail("屏幕尺寸无效", sw);

            srcDc = Win32.GetDC(IntPtr.Zero);
            if (srcDc == IntPtr.Zero) return Fail("无法获取屏幕设备上下文（可能处于锁屏或安全桌面）", sw);
            memDc = Win32.CreateCompatibleDC(srcDc);
            hBitmap = Win32.CreateCompatibleBitmap(srcDc, width, height);
            if (memDc == IntPtr.Zero || hBitmap == IntPtr.Zero) return Fail("创建截图缓冲区失败", sw);
            oldObj = Win32.SelectObject(memDc, hBitmap);
            if (!Win32.BitBlt(memDc, 0, 0, width, height, srcDc, vx, vy, Win32.SRCCOPY | Win32.CAPTUREBLT))
            {
                var err = Marshal.GetLastWin32Error();
                return Fail($"BitBlt 截图失败（Win32 错误 {err}；在 UAC 安全桌面或锁屏界面无法截图）", sw);
            }

            var pixels = new byte[width * height * 4];
            var bmi = new Win32.BITMAPINFO
            {
                bmiHeader = new Win32.BITMAPINFOHEADER
                {
                    biSize = (uint)Marshal.SizeOf<Win32.BITMAPINFOHEADER>(),
                    biWidth = width,
                    biHeight = -height, // 负数表示自上而下
                    biPlanes = 1,
                    biBitCount = 32,
                    biCompression = Win32.BI_RGB,
                    biSizeImage = (uint)pixels.Length
                }
            };
            var lines = Win32.GetDIBits(memDc, hBitmap, 0, (uint)height, pixels, ref bmi, Win32.DIB_RGB_COLORS);
            if (lines == 0) return Fail("GetDIBits 读取截图像素失败", sw);

            BitmapSource source = BitmapSource.Create(width, height, 96, 96, PixelFormats.Bgr32, null, pixels, width * 4);
            source.Freeze();
            int outWidth = width, outHeight = height;
            if (maxWidth > 0 && width > maxWidth)
            {
                var scale = maxWidth / (double)width;
                outWidth = maxWidth;
                outHeight = Math.Max(1, (int)Math.Round(height * scale));
                var scaled = new TransformedBitmap(source, new ScaleTransform(scale, scale));
                scaled.Freeze();
                source = scaled;
            }

            var encoder = new JpegBitmapEncoder { QualityLevel = Math.Clamp(jpegQuality, 20, 95) };
            encoder.Frames.Add(BitmapFrame.Create(source));
            using var ms = new MemoryStream();
            encoder.Save(ms);
            var base64 = Convert.ToBase64String(ms.ToArray());
            sw.Stop();
            return new CaptureResult(true, base64, outWidth, outHeight, null, sw.ElapsedMilliseconds);
        }
        catch (Exception ex)
        {
            return Fail("截图失败：" + ex.Message, sw);
        }
        finally
        {
            if (oldObj != IntPtr.Zero && memDc != IntPtr.Zero) Win32.SelectObject(memDc, oldObj);
            if (hBitmap != IntPtr.Zero) Win32.DeleteObject(hBitmap);
            if (memDc != IntPtr.Zero) Win32.DeleteDC(memDc);
            if (srcDc != IntPtr.Zero) Win32.ReleaseDC(IntPtr.Zero, srcDc);
        }
    }

    private static CaptureResult Fail(string error, Stopwatch sw)
    {
        sw.Stop();
        return new CaptureResult(false, null, 0, 0, error, sw.ElapsedMilliseconds);
    }
}