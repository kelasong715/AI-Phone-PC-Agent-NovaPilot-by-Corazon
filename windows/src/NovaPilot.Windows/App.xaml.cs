using System.Windows;
using System.Windows.Threading;
using NovaPilot.Data;

namespace NovaPilot;

public partial class App : Application
{
    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        ShutdownMode = ShutdownMode.OnMainWindowClose;
        DispatcherUnhandledException += OnDispatcherUnhandledException;

        var smokeTest = e.Args.Any(a => a.Equals("--smoke-test", StringComparison.OrdinalIgnoreCase));
        var smokeOutput = e.Args
            .FirstOrDefault(a => a.StartsWith("--smoke-output=", StringComparison.OrdinalIgnoreCase))?
            .Substring("--smoke-output=".Length);

        var window = new MainWindow(smokeTest, smokeOutput);
        MainWindow = window;
        window.Show();
    }

    private void OnDispatcherUnhandledException(object sender, DispatcherUnhandledExceptionEventArgs e)
    {
        try
        {
            var dir = AppPaths.ResolveDataDirectory();
            var logPath = Path.Combine(dir, "error.log");
            File.AppendAllText(logPath,
                $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss}] {e.Exception}\n\n");
        }
        catch
        {
            // 日志写入失败不影响后续提示
        }
        if (MainWindow is MainWindow mw && mw.IsSmokeTest)
        {
            e.Handled = true;
            mw.FailSmokeTest(e.Exception);
            return;
        }
        e.Handled = true;
        MessageBox.Show(
            "星控 Nova 遇到了一个未处理的错误：\n\n" + e.Exception.Message + "\n\n错误详情已写入数据目录的 error.log。",
            "星控 Nova",
            MessageBoxButton.OK,
            MessageBoxImage.Warning);
    }
}