namespace NovaPilot.Core;

/// <summary>额度 / 限流类错误时，自动切换到下一套已配置且适合当前输入的备用接口。</summary>
public static class ProfileFailover
{
    public static bool IsEligible(ApiException ex) =>
        ex.Kind == ApiErrorKind.Api && ex.StatusCode is 401 or 402 or 403 or 429;

    public static bool IsEligibleStatus(int? status) => status is 401 or 402 or 403 or 429;

    /// <summary>从 failedSlot 之后按顺序循环查找下一套可用接口；图片任务跳过关闭视觉的接口。</summary>
    public static int? PickNextSlot(AppSettings settings, int failedSlot, bool hasImages)
    {
        var profiles = settings.ApiProfiles ?? new List<ApiProfile>();
        if (profiles.Count <= 1) return null;
        for (var offset = 1; offset < profiles.Count; offset++)
        {
            var index = ((failedSlot + offset) % profiles.Count + profiles.Count) % profiles.Count;
            if (index == failedSlot) continue;
            var profile = profiles[index];
            if (profile == null || !profile.IsConfigured) continue;
            if (hasImages && !profile.VisionEnabled) continue;
            return index;
        }
        return null;
    }
}