using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;

namespace NovaPilot.Data;

public interface ISecretProtector
{
    /// <summary>把明文密钥加密成可写入磁盘的字符串。</summary>
    string Protect(string plain);

    /// <summary>尝试解密；失败时返回 false 并给出原因。</summary>
    bool TryUnprotect(string stored, out string plain, out string? error);
}

/// <summary>
/// 使用 Windows DPAPI（CryptProtectData / CryptUnprotectData，CurrentUser 范围）加密 API Key。
/// 只保存在本机、只允许当前 Windows 用户解密；不依赖任何 NuGet 包。
/// </summary>
public sealed class DpapiSecretProtector : ISecretProtector
{
    private const string Prefix = "dpapi:";
    private const int CryptProtectUiForbidden = 0x1;
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("NovaPilot.Windows.ApiKey.v1");

    [StructLayout(LayoutKind.Sequential)]
    private struct DataBlob
    {
        public int cbData;
        public IntPtr pbData;
    }

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CryptProtectData(
        ref DataBlob pDataIn,
        string? szDataDescr,
        ref DataBlob pOptionalEntropy,
        IntPtr pvReserved,
        IntPtr pPromptStruct,
        int dwFlags,
        out DataBlob pDataOut);

    [DllImport("crypt32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CryptUnprotectData(
        ref DataBlob pDataIn,
        IntPtr ppszDataDescr,
        ref DataBlob pOptionalEntropy,
        IntPtr pvReserved,
        IntPtr pPromptStruct,
        int dwFlags,
        out DataBlob pDataOut);

    [DllImport("kernel32.dll")]
    private static extern IntPtr LocalFree(IntPtr hMem);

    public string Protect(string plain)
    {
        if (string.IsNullOrEmpty(plain)) return "";
        var bytes = Encoding.UTF8.GetBytes(plain);
        var inBlob = AllocBlob(bytes);
        var entropyBlob = AllocBlob(Entropy);
        DataBlob outBlob = default;
        try
        {
            if (!CryptProtectData(ref inBlob, "NovaPilot API Key", ref entropyBlob, IntPtr.Zero, IntPtr.Zero, CryptProtectUiForbidden, out outBlob))
            {
                throw new Win32Exception(Marshal.GetLastWin32Error(), "DPAPI 加密失败");
            }
            try
            {
                var result = new byte[outBlob.cbData];
                Marshal.Copy(outBlob.pbData, result, 0, outBlob.cbData);
                return Prefix + Convert.ToBase64String(result);
            }
            finally
            {
                if (outBlob.pbData != IntPtr.Zero) LocalFree(outBlob.pbData);
            }
        }
        finally
        {
            FreeBlob(ref inBlob);
            FreeBlob(ref entropyBlob);
        }
    }

    public bool TryUnprotect(string stored, out string plain, out string? error)
    {
        plain = "";
        error = null;
        if (string.IsNullOrEmpty(stored)) return true;
        if (!stored.StartsWith(Prefix, StringComparison.Ordinal))
        {
            error = "密钥数据格式无法识别";
            return false;
        }
        byte[] bytes;
        try
        {
            bytes = Convert.FromBase64String(stored[Prefix.Length..]);
        }
        catch (FormatException)
        {
            error = "密钥数据不是合法的 Base64";
            return false;
        }

        var inBlob = AllocBlob(bytes);
        var entropyBlob = AllocBlob(Entropy);
        DataBlob outBlob = default;
        try
        {
            if (!CryptUnprotectData(ref inBlob, IntPtr.Zero, ref entropyBlob, IntPtr.Zero, IntPtr.Zero, CryptProtectUiForbidden, out outBlob))
            {
                error = "DPAPI 解密失败（可能更换了 Windows 用户或电脑）";
                return false;
            }
            try
            {
                var result = new byte[outBlob.cbData];
                Marshal.Copy(outBlob.pbData, result, 0, outBlob.cbData);
                plain = Encoding.UTF8.GetString(result);
                return true;
            }
            finally
            {
                if (outBlob.pbData != IntPtr.Zero) LocalFree(outBlob.pbData);
            }
        }
        finally
        {
            FreeBlob(ref inBlob);
            FreeBlob(ref entropyBlob);
        }
    }

    private static DataBlob AllocBlob(byte[] bytes)
    {
        var blob = new DataBlob { cbData = bytes.Length, pbData = Marshal.AllocHGlobal(Math.Max(1, bytes.Length)) };
        if (bytes.Length > 0) Marshal.Copy(bytes, 0, blob.pbData, bytes.Length);
        return blob;
    }

    private static void FreeBlob(ref DataBlob blob)
    {
        if (blob.pbData != IntPtr.Zero)
        {
            Marshal.FreeHGlobal(blob.pbData);
            blob.pbData = IntPtr.Zero;
        }
        blob.cbData = 0;
    }
}