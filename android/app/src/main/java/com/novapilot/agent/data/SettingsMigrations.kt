package com.novapilot.agent.data

import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.ProviderPresets
import com.novapilot.agent.core.UrlNormalizer
import java.net.URI

/**
 * 纯 Kotlin 的设置迁移逻辑，便于在 JVM 单元测试中直接验证。
 *
 * v2 迁移目标：
 * 1. 默认服务商切回 DeepSeek 官方，模型预填 deepseek-flash（官方 DeepSeek-V4.1-Flash-1214）；
 * 2. 执行步数默认改为无上限（maxSteps = 0），随时可以手动停止；
 * 3. 视觉模式默认开启（官方 1214 模型支持图片输入）；
 * 4. 如果旧配置的 Base URL 不是 DeepSeek 官方地址，旧 Key 属于第三方服务，必须清空，
 *    避免把第三方 Key 发给官方接口，也避免把官方 Key 发给未知第三方地址。
 */
internal object SettingsMigrations {

    fun migrateToV2(
        oldBaseUrl: String?,
        oldApiKey: String,
        oldConfirmModeName: String?,
        oldStepDelayMs: Long,
        oldGuardianEnabled: Boolean,
        oldKeepAwake: Boolean,
        oldRequestTimeoutSec: Int,
        oldTemperature: Double
    ): AppSettings {
        val keepOldKey = isOfficialDeepSeekBase(oldBaseUrl) && oldApiKey.isNotBlank()
        return AppSettings(
            apiProfiles = listOf(
                ApiProfile(
                    providerId = ProviderPresets.DEEPSEEK_ID,
                    baseUrl = ProviderPresets.DEEPSEEK_BASE_URL,
                    apiKey = if (keepOldKey) oldApiKey.trim() else "",
                    model = ProviderPresets.DEEPSEEK_DEFAULT_MODEL,
                    visionEnabled = true,
                    remark = ""
                )
            ),
            activeSlot = 0,
            confirmMode = oldConfirmModeName
                ?.let { name -> runCatching { ConfirmMode.valueOf(name) }.getOrNull() }
                ?: ConfirmMode.SMART,
            maxSteps = AppSettings.UNLIMITED_STEPS,
            stepDelayMs = oldStepDelayMs,
            guardianEnabled = oldGuardianEnabled,
            keepAwake = oldKeepAwake,
            requestTimeoutSec = oldRequestTimeoutSec,
            temperature = oldTemperature
        ).sanitized()
    }

    /**
     * v2（单套配置）→ v4：原有的单套接口原样保留为列表第 0 套，不替用户预设备注。
     */
    fun migrateToV4FromV2(legacyProfile: ApiProfile): List<ApiProfile> =
        listOf(legacyProfile.copy(remark = "").sanitized())

    /**
     * v3（固定方案 A / 方案 B）→ v4（有序多套列表）：
     * 两套接口转成列表，清空旧版没有的自定义备注（由用户之后自己起名），
     * 并把原来当前生效的那套放回 activeSlot 指向的位置，保持生效接口不变。
     */
    fun migrateToV4FromV3(
        activeProfile: ApiProfile,
        secondaryProfile: ApiProfile,
        activeSlot: Int
    ): List<ApiProfile> {
        val active = activeProfile.copy(remark = "").sanitized()
        val other = secondaryProfile.copy(remark = "").sanitized()
        return if (activeSlot.coerceIn(0, 1) == 0) {
            listOf(active, other)
        } else {
            listOf(other, active)
        }
    }

    fun isOfficialDeepSeekBase(rawBase: String?): Boolean {
        val normalized = UrlNormalizer.normalizeBase(rawBase.orEmpty())
        if (normalized.isBlank()) return false
        val uri = runCatching { URI(normalized) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && host == "api.deepseek.com"
    }
}