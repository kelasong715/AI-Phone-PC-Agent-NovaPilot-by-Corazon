namespace NovaPilot.Core;

/// <summary>
/// 运行中的任务控制：支持手动暂停 / 继续、暂停期间追加补充指令，
/// 以及防打转时由引擎触发的自动暂停。线程安全，停止任务时通过取消令牌打断等待。
/// </summary>
public sealed class EngineControl
{
    private readonly object _gate = new();
    private bool _paused;
    private TaskCompletionSource<bool>? _resumeTcs;
    private readonly List<string> _steering = new();

    public bool IsPaused
    {
        get { lock (_gate) return _paused; }
    }

    public void Pause()
    {
        lock (_gate)
        {
            if (_paused) return;
            _paused = true;
            _resumeTcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        }
    }

    /// <summary>继续执行；若提供了补充指令，会在下一轮提示词中交给模型优先遵守。</summary>
    public void Resume(string? instruction = null)
    {
        TaskCompletionSource<bool>? tcs;
        lock (_gate)
        {
            var text = (instruction ?? "").Trim();
            if (text.Length > 0)
            {
                if (text.Length > 800) text = text[..800];
                _steering.Add(text);
            }
            _paused = false;
            tcs = _resumeTcs;
            _resumeTcs = null;
        }
        tcs?.TrySetResult(true);
    }

    public string? ConsumeSteering()
    {
        lock (_gate)
        {
            if (_steering.Count == 0) return null;
            var joined = string.Join("\n", _steering);
            _steering.Clear();
            return joined.Length <= 800 ? joined : joined[..800];
        }
    }

    public async Task WaitIfPausedAsync(CancellationToken ct)
    {
        Task? wait;
        lock (_gate)
        {
            wait = _paused ? _resumeTcs?.Task : null;
        }
        if (wait != null) await wait.WaitAsync(ct).ConfigureAwait(false);
    }

    /// <summary>任务被强制停止时解除暂停等待，避免任务卡在 WaitAsync。</summary>
    public void Cancel()
    {
        TaskCompletionSource<bool>? tcs;
        lock (_gate)
        {
            _paused = false;
            tcs = _resumeTcs;
            _resumeTcs = null;
        }
        tcs?.TrySetCanceled();
    }
}