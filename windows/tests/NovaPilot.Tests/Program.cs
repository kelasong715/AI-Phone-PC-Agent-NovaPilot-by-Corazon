using System.Text;

namespace NovaPilot.Tests;

internal static class Assert
{
    public static void True(bool condition, string message)
    {
        if (!condition) throw new Exception("断言失败（应为真）：" + message);
    }

    public static void False(bool condition, string message)
    {
        if (condition) throw new Exception("断言失败（应为假）：" + message);
    }

    public static void Equal<T>(T expected, T actual, string message)
    {
        if (!EqualityComparer<T>.Default.Equals(expected, actual))
            throw new Exception($"断言失败（{message}）：期望 [{expected}]，实际 [{actual}]");
    }

    public static void NotEqual<T>(T notExpected, T actual, string message)
    {
        if (EqualityComparer<T>.Default.Equals(notExpected, actual))
            throw new Exception($"断言失败（{message}）：不应等于 [{notExpected}]");
    }

    public static void Contains(string expectedPart, string actual, string message)
    {
        if (actual == null || !actual.Contains(expectedPart, StringComparison.Ordinal))
            throw new Exception($"断言失败（{message}）：期望包含 [{expectedPart}]，实际为 [{actual}]");
    }

    public static void NotContains(string unexpectedPart, string actual, string message)
    {
        if (actual != null && actual.Contains(unexpectedPart, StringComparison.Ordinal))
            throw new Exception($"断言失败（{message}）：不应包含 [{unexpectedPart}]，实际为 [{actual}]");
    }

    public static TException Throws<TException>(Action action, string message) where TException : Exception
    {
        try
        {
            action();
        }
        catch (TException ex)
        {
            return ex;
        }
        throw new Exception($"断言失败（{message}）：未抛出 {typeof(TException).Name}");
    }

    public static async Task<TException> ThrowsAsync<TException>(Func<Task> action, string message) where TException : Exception
    {
        try
        {
            await action();
        }
        catch (TException ex)
        {
            return ex;
        }
        throw new Exception($"断言失败（{message}）：未抛出 {typeof(TException).Name}");
    }
}

internal static class TestUtil
{
    public static string NewTempDir(string prefix)
    {
        var dir = Path.Combine(Path.GetTempPath(), "novapilot-tests", prefix + "-" + Guid.NewGuid().ToString("N")[..8]);
        Directory.CreateDirectory(dir);
        return dir;
    }

    public static void CleanDir(string dir)
    {
        try
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
        catch
        {
            // 清理失败不影响测试结果
        }
    }

    public static string ReadUtf8(string path) => File.ReadAllText(path, Encoding.UTF8);

    // 1×1 透明 PNG，用于图片输入/资源库/工具链测试
    public static byte[] TinyPngBytes() => Convert.FromBase64String(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M/wHwAF/gL+Xq8WAAAAAElFTkSuQmCC");

    public static string WriteTinyPng(string dir, string fileName = "test.png")
    {
        Directory.CreateDirectory(dir);
        var path = Path.Combine(dir, fileName);
        File.WriteAllBytes(path, TinyPngBytes());
        return path;
    }
}

internal sealed record TestCase(string Name, Func<Task> Run);

internal static class Program
{
    private static async Task<int> Main(string[] args)
    {
        Console.OutputEncoding = Encoding.UTF8;
        var filter = args.Length > 0 ? args[0] : null;
        var tests = new List<TestCase>();
        tests.AddRange(CoreTests.All());
        tests.AddRange(StorageTests.All());
        tests.AddRange(EngineTests.All());
        tests.AddRange(V161Tests.All());
        tests.AddRange(V170Tests.All());

        if (!string.IsNullOrWhiteSpace(filter))
        {
            tests = tests.Where(t => t.Name.Contains(filter, StringComparison.OrdinalIgnoreCase)).ToList();
        }

        var passed = 0;
        var failed = 0;
        foreach (var test in tests)
        {
            try
            {
                await test.Run();
                passed++;
                Console.WriteLine($"PASS  {test.Name}");
            }
            catch (Exception ex)
            {
                failed++;
                Console.WriteLine($"FAIL  {test.Name}");
                Console.WriteLine("      " + ex.Message.Replace("\r", " ").Replace("\n", " | "));
                if (ex.GetType() != typeof(Exception))
                {
                    Console.WriteLine("      " + ex.GetType().Name + ": " + ex.StackTrace?.Split('\n').FirstOrDefault()?.Trim());
                }
            }
        }

        Console.WriteLine();
        Console.WriteLine($"测试完成：通过 {passed}，失败 {failed}，共 {tests.Count} 项。");
        return failed == 0 ? 0 : 1;
    }
}