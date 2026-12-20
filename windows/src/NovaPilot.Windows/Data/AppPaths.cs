namespace NovaPilot.Data;

public static class AppPaths
{
    /// <summary>
    /// 数据目录优先级：
    ///  1. 显式传入目录（测试用）；
    ///  2. 环境变量 NOVAPILOT_DATA_DIR；
    ///  3. exe 同级 data 目录（便携模式，需可写）；
    ///  4. %LOCALAPPDATA%\NovaPilot\data。
    /// </summary>
    public static string ResolveDataDirectory(string? overrideDir = null)
    {
        if (!string.IsNullOrWhiteSpace(overrideDir))
        {
            var dir = Path.GetFullPath(overrideDir!);
            Directory.CreateDirectory(dir);
            return dir;
        }
        var env = Environment.GetEnvironmentVariable("NOVAPILOT_DATA_DIR");
        if (!string.IsNullOrWhiteSpace(env))
        {
            var dir = Path.GetFullPath(env!);
            Directory.CreateDirectory(dir);
            return dir;
        }
        try
        {
            var portable = Path.Combine(AppContext.BaseDirectory, "data");
            Directory.CreateDirectory(portable);
            var probe = Path.Combine(portable, ".write-test-" + Guid.NewGuid().ToString("N"));
            File.WriteAllText(probe, "ok");
            File.Delete(probe);
            return portable;
        }
        catch
        {
            // 安装目录不可写时回退到用户目录
        }
        var fallback = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData) ?? "",
            "NovaPilot",
            "data");
        Directory.CreateDirectory(fallback);
        return fallback;
    }
}