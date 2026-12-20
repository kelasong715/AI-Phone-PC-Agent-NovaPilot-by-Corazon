package com.novapilot.agent.core

/** 接口故障转移的纯逻辑：哪些错误值得切换备用接口、按什么顺序切换。 */
object ProfileFailover {
    /**
     * 只在「这套接口很可能已经不能再用」时切换：
     * 401 Key 无效、402 余额不足/需付费、403 无权限、429 频率/额度受限。
     * 网络超时、5xx、格式错误仍交给引擎自身重试。
     */
    fun isEligible(error: ApiException): Boolean {
        if (error.kind != ApiException.Kind.API) return false
        return error.statusCode == 401 || error.statusCode == 402 ||
            error.statusCode == 403 || error.statusCode == 429
    }

    /** 返回除当前槽位外、已填写 Key 和模型且地址合法的备用槽位，从当前槽位的下一套开始循环。 */
    fun candidateSlots(settings: AppSettings): List<Int> {
        val clean = settings.sanitized()
        val count = clean.apiProfiles.size
        if (count <= 1) return emptyList()
        val current = clean.safeActiveSlot
        val result = ArrayList<Int>(count - 1)
        for (offset in 1 until count) {
            val slot = (current + offset) % count
            val profile = clean.apiProfiles.getOrNull(slot) ?: continue
            if (profile.apiKey.isBlank() || profile.model.isBlank()) continue
            if (UrlNormalizer.validate(profile.baseUrl) != null) continue
            result.add(slot)
        }
        return result
    }

    fun switchTo(settings: AppSettings, slot: Int): AppSettings =
        settings.switchToSlot(slot).sanitized()
}