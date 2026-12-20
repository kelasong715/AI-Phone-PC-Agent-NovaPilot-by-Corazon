package com.novapilot.agent

import com.novapilot.agent.core.ApiProfile
import com.novapilot.agent.core.AppSettings
import com.novapilot.agent.core.ConfirmMode
import com.novapilot.agent.core.ProviderPresets
import com.novapilot.agent.core.TaskUiState
import com.novapilot.agent.data.SettingsMigrations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultsAndMigrationTest {

    @Test
    fun defaultSettings_areOfficialDeepSeekFlash1214WithUnlimitedSteps() {
        val settings = AppSettings()

        assertEquals("deepseek", settings.providerId)
        assertEquals("https://api.deepseek.com/v1", settings.baseUrl)
        assertEquals("deepseek-flash", settings.model)
        assertEquals("https://api.deepseek.com/v1/chat/completions", settings.endpoint)
        assertEquals(AppSettings.UNLIMITED_STEPS, settings.maxSteps)
        assertTrue(settings.visionEnabled)
        assertFalse(settings.isConfigured) // 还没有输入官方 API Key
    }

    @Test
    fun providerPresets_deepSeekOfficialIsFirstAndUsesCurrentOfficialModelIds() {
        val first = ProviderPresets.all.first()

        assertEquals("deepseek", first.id)
        assertEquals("DeepSeek 官方", first.name)
        assertEquals("https://api.deepseek.com/v1", first.baseUrl)
        assertEquals("deepseek-flash", first.defaultModels.first())
        assertTrue(first.defaultModels.contains("deepseek-v4-pro"))
        assertFalse(first.defaultModels.any { it.contains("deepseek-chat") || it.contains("reasoner") })
        assertFalse(first.baseUrl.contains("mz.rqez.cn"))
    }

    @Test
    fun defaultSettings_hasSingleOfficialProfileWithoutPresetRemark() {
        val settings = AppSettings()

        assertEquals(0, settings.activeSlot)
        assertEquals(1, settings.apiProfiles.size)
        val first = settings.profile(0)
        assertEquals("deepseek", first.providerId)
        assertEquals("deepseek-flash", first.model)
        assertTrue(first.visionEnabled)
        assertEquals("", first.remark)
        assertEquals("接口 1", first.displayName(0))
        assertEquals("接口 6", ApiProfile.blankCustom().displayName(5))

        val blank = ApiProfile.blankCustom()
        assertEquals(ProviderPresets.CUSTOM_ID, blank.providerId)
        assertEquals("", blank.baseUrl)
        assertEquals("", blank.apiKey)
        assertEquals("", blank.model)
        assertEquals("", blank.remark)
        assertFalse(blank.isConfigured)
    }

    @Test
    fun addingProfiles_supportsSixCustomRemarksAndRejectsSeventh() {
        var settings = AppSettings(
            apiProfiles = listOf(ApiProfile(apiKey = "sk-official", remark = "我的官方"))
        )
        for (index in 2..6) {
            settings = settings.addProfile(ApiProfile.blankCustom().copy(remark = "备用 $index"))
        }

        assertEquals(AppSettings.MAX_PROFILES, settings.apiProfiles.size)
        assertEquals("我的官方", settings.profile(0).displayName(0))
        assertEquals("备用 6", settings.profile(5).displayName(5))
        assertEquals("", settings.profile(5).apiKey)
        assertEquals(ProviderPresets.CUSTOM_ID, settings.profile(5).providerId)

        val full = settings.addProfile(ApiProfile.blankCustom().copy(remark = "第七套"))
        assertEquals(AppSettings.MAX_PROFILES, full.apiProfiles.size)
        assertEquals("备用 6", full.profile(5).displayName(5))
    }

    @Test
    fun editingAndSwitchingProfiles_keepsConfigsKeysAndRemarksIndependent() {
        val officialProfile = ApiProfile(apiKey = "sk-official", remark = "官方主力")
        val relayProfile = ApiProfile(
            providerId = ProviderPresets.CUSTOM_ID,
            baseUrl = "https://relay.example/v1",
            apiKey = "sk-relay",
            model = "relay-deepseek-flash",
            visionEnabled = false,
            remark = "便宜备用"
        )
        val both = AppSettings(apiProfiles = listOf(officialProfile)).addProfile(relayProfile)

        // 新增第二套非生效接口，不影响当前生效的官方接口
        assertEquals(0, both.activeSlot)
        assertEquals("sk-official", both.apiKey)
        assertEquals("deepseek-flash", both.model)
        assertTrue(both.visionEnabled)
        assertEquals("官方主力", both.profile(0).displayName(0))
        assertEquals(relayProfile, both.profile(1))
        assertEquals("便宜备用", both.profile(1).displayName(1))

        // 切到第二套后顶层配置变成中转站，第一套保持原样
        val switched = both.switchToSlot(1)
        assertEquals(1, switched.activeSlot)
        assertEquals("sk-relay", switched.apiKey)
        assertEquals("https://relay.example/v1", switched.baseUrl)
        assertEquals("relay-deepseek-flash", switched.model)
        assertFalse(switched.visionEnabled)
        assertEquals("便宜备用", switched.activeProfile.displayName(1))
        assertEquals("sk-official", switched.profile(0).apiKey)
        assertEquals("https://api.deepseek.com/v1", switched.profile(0).baseUrl)
        assertEquals("deepseek-flash", switched.profile(0).model)
        assertTrue(switched.profile(0).visionEnabled)
        assertEquals("官方主力", switched.profile(0).remark)

        // 修改当前生效的第二套，不污染第一套
        val updatedB = switched.withSlot(
            1,
            relayProfile.copy(model = "relay-v2", visionEnabled = true, remark = "续费便宜的备用")
        )
        assertEquals("relay-v2", updatedB.model)
        assertTrue(updatedB.visionEnabled)
        assertEquals("续费便宜的备用", updatedB.activeProfile.displayName(1))
        assertEquals("deepseek-flash", updatedB.profile(0).model)
        assertEquals("sk-official", updatedB.profile(0).apiKey)

        // 再切回第一套，两套配置与各自备注均完整保留
        val back = updatedB.switchToSlot(0)
        assertEquals(0, back.activeSlot)
        assertEquals("sk-official", back.apiKey)
        assertEquals("deepseek-flash", back.model)
        assertEquals("官方主力", back.activeProfile.displayName(0))
        assertTrue(back.visionEnabled)
        assertEquals("relay-v2", back.profile(1).model)
        assertEquals("sk-relay", back.profile(1).apiKey)
        assertTrue(back.profile(1).visionEnabled)
        assertEquals("续费便宜的备用", back.profile(1).remark)
    }

    @Test
    fun removingProfiles_keepsAtLeastOneAndMovesActiveSlotSafely() {
        val settings = AppSettings(
            apiProfiles = listOf(
                ApiProfile(remark = "第一套", apiKey = "k1"),
                ApiProfile(remark = "第二套", apiKey = "k2"),
                ApiProfile(remark = "第三套", apiKey = "k3")
            ),
            activeSlot = 2
        )

        // 删除生效接口前面的那一套，生效下标随之前移
        val afterFirst = settings.removeProfile(0)
        assertEquals(2, afterFirst.apiProfiles.size)
        assertEquals(1, afterFirst.activeSlot)
        assertEquals("第三套", afterFirst.activeProfile.remark)
        assertEquals("k3", afterFirst.apiKey)

        // 删除当前生效接口，自动把相邻一套设为生效
        val afterActive = afterFirst.removeProfile(1)
        assertEquals(1, afterActive.apiProfiles.size)
        assertEquals(0, afterActive.activeSlot)
        assertEquals("第二套", afterActive.activeProfile.remark)
        assertEquals("k2", afterActive.apiKey)

        // 只有一套时拒绝继续删除
        val last = afterActive.removeProfile(0)
        assertEquals(1, last.apiProfiles.size)
        assertEquals("第二套", last.activeProfile.remark)
    }

    @Test
    fun sanitize_normalizesAllProfilesTrimsRemarkClampsLimitAndActiveSlot() {
        val profiles = (0..6).map { index ->
            ApiProfile(
                providerId = "not-a-real-provider",
                baseUrl = "  https://relay.example/v1  ",
                apiKey = "  sk-$index  ",
                model = "  model-$index  ",
                remark = "  备注$index  "
            )
        }
        val dirty = AppSettings(apiProfiles = profiles, activeSlot = 9).sanitized()

        assertEquals(AppSettings.MAX_PROFILES, dirty.apiProfiles.size)
        assertEquals(AppSettings.MAX_PROFILES - 1, dirty.activeSlot)
        assertEquals("sk-0", dirty.profile(0).apiKey)
        assertEquals(ProviderPresets.CUSTOM_ID, dirty.profile(0).providerId)
        assertEquals("https://relay.example/v1", dirty.profile(0).baseUrl)
        assertEquals("model-0", dirty.profile(0).model)
        assertEquals("备注0", dirty.profile(0).remark)
        assertEquals("sk-5", dirty.apiKey)
        assertEquals("备注5", dirty.activeProfile.remark)

        val negative = AppSettings(activeSlot = -5).sanitized()
        assertEquals(0, negative.activeSlot)

        val empty = AppSettings(apiProfiles = emptyList(), activeSlot = 3).sanitized()
        assertEquals(1, empty.apiProfiles.size)
        assertEquals(0, empty.activeSlot)
        assertEquals("deepseek", empty.providerId)

        val tooLongRemark = AppSettings(
            apiProfiles = listOf(ApiProfile(remark = "超".repeat(60)))
        ).sanitized()
        assertEquals(ApiProfile.MAX_REMARK_LENGTH, tooLongRemark.profile(0).remark.length)
    }

    @Test
    fun migrateToV4FromV2_preservesSingleProfileAndClearsOldRemark() {
        val legacy = ApiProfile(
            providerId = ProviderPresets.DEEPSEEK_ID,
            baseUrl = ProviderPresets.DEEPSEEK_BASE_URL,
            apiKey = "sk-official-v2",
            model = "deepseek-flash",
            visionEnabled = true,
            remark = "旧版不存在的备注"
        )
        val migrated = SettingsMigrations.migrateToV4FromV2(legacy)

        assertEquals(1, migrated.size)
        assertEquals("sk-official-v2", migrated[0].apiKey)
        assertEquals("deepseek-flash", migrated[0].model)
        assertEquals("https://api.deepseek.com/v1", migrated[0].baseUrl)
        assertEquals("", migrated[0].remark)
        assertTrue(migrated[0].isConfigured)
    }

    @Test
    fun migrateToV4FromV3_mapsTwoProfilesInOrderKeepsActiveAtSameIndexAndClearsOldRemarks() {
        val active = ApiProfile(
            providerId = ProviderPresets.CUSTOM_ID,
            baseUrl = "https://relay.example/v1",
            apiKey = "sk-active",
            model = "relay-model",
            visionEnabled = false,
            remark = "旧 A 备注"
        )
        val secondary = ApiProfile(
            providerId = ProviderPresets.DEEPSEEK_ID,
            baseUrl = ProviderPresets.DEEPSEEK_BASE_URL,
            apiKey = "sk-secondary",
            model = "deepseek-flash",
            visionEnabled = true,
            remark = "旧 B 备注"
        )

        // 旧 activeSlot=0：生效接口在列表第 0 位，第二套排第 1 位
        val activeZero = SettingsMigrations.migrateToV4FromV3(active, secondary, 0)
        assertEquals(listOf(active.copy(remark = ""), secondary.copy(remark = "")), activeZero)

        // 旧 activeSlot=1：原列表第二套（secondaryProfile）排第 0 位，生效接口排第 1 位
        val activeOne = SettingsMigrations.migrateToV4FromV3(active, secondary, 1)
        assertEquals(listOf(secondary.copy(remark = ""), active.copy(remark = "")), activeOne)
        assertEquals(1, activeOne.indexOfFirst { it.apiKey == "sk-active" })
        assertTrue(activeOne.all { it.remark.isEmpty() })
    }

    @Test
    fun sanitized_maxStepsZeroOrNegativeMeansUnlimitedAndPositiveClampsToFiveToSixty() {
        assertEquals(0, AppSettings(maxSteps = 0).sanitized().maxSteps)
        assertEquals(0, AppSettings(maxSteps = -10).sanitized().maxSteps)
        assertEquals(5, AppSettings(maxSteps = 3).sanitized().maxSteps)
        assertEquals(25, AppSettings(maxSteps = 25).sanitized().maxSteps)
        assertEquals(60, AppSettings(maxSteps = 100).sanitized().maxSteps)
    }

    @Test
    fun taskUiState_stepProgressTextHandlesLimitedAndUnlimited() {
        assertEquals("第 3/25 步", TaskUiState(currentStep = 3, maxSteps = 25).stepProgressText())
        assertEquals("第 3 步 · 无上限", TaskUiState(currentStep = 3, maxSteps = 0).stepProgressText())
        assertEquals("第 1 步 · 无上限", TaskUiState(currentStep = 0, maxSteps = 0).stepProgressText())
    }

    @Test
    fun migrateToV2_fromThirdPartyConfig_resetsOfficialDefaultsAndClearsThirdPartyKey() {
        val migrated = SettingsMigrations.migrateToV2(
            oldBaseUrl = "https://mz.rqez.cn/v1",
            oldApiKey = "sk-third-party-secret",
            oldConfirmModeName = ConfirmMode.STRICT.name,
            oldStepDelayMs = 800L,
            oldGuardianEnabled = false,
            oldKeepAwake = false,
            oldRequestTimeoutSec = 120,
            oldTemperature = 0.7
        )

        assertEquals(1, migrated.apiProfiles.size)
        assertEquals("deepseek", migrated.providerId)
        assertEquals("https://api.deepseek.com/v1", migrated.baseUrl)
        assertEquals("deepseek-flash", migrated.model)
        assertEquals("", migrated.apiKey) // 旧 Key 属于第三方，必须清空
        assertEquals("", migrated.profile(0).remark)
        assertEquals(AppSettings.UNLIMITED_STEPS, migrated.maxSteps)
        assertTrue(migrated.visionEnabled)
        // 其它个性化偏好保留
        assertEquals(ConfirmMode.STRICT, migrated.confirmMode)
        assertEquals(800L, migrated.stepDelayMs)
        assertFalse(migrated.guardianEnabled)
        assertFalse(migrated.keepAwake)
        assertEquals(120, migrated.requestTimeoutSec)
        assertEquals(0.7, migrated.temperature, 0.0001)
    }

    @Test
    fun migrateToV2_fromOldDeepSeekOfficialConfig_keepsOfficialKeyAndUpgradesModel() {
        val migrated = SettingsMigrations.migrateToV2(
            oldBaseUrl = "https://api.deepseek.com/v1/",
            oldApiKey = "  sk-official-key  ",
            oldConfirmModeName = ConfirmMode.AUTO.name,
            oldStepDelayMs = 600L,
            oldGuardianEnabled = true,
            oldKeepAwake = true,
            oldRequestTimeoutSec = 90,
            oldTemperature = 0.2
        )

        assertEquals(1, migrated.apiProfiles.size)
        assertEquals("sk-official-key", migrated.apiKey)
        assertEquals("https://api.deepseek.com/v1", migrated.baseUrl)
        assertEquals("deepseek-flash", migrated.model)
        assertEquals(AppSettings.UNLIMITED_STEPS, migrated.maxSteps)
        assertEquals(ConfirmMode.AUTO, migrated.confirmMode)
        assertTrue(migrated.visionEnabled)
    }

    @Test
    fun migrateToV2_rejectsLookalikeOrInsecureDeepSeekHostsForKeyRetention() {
        val variants = listOf(
            "https://mz.rqez.cn/v1",
            "http://api.deepseek.com/v1",
            "https://api.deepseek.com.evil.example/v1",
            "https://evil.example/api.deepseek.com/v1",
            ""
        )
        variants.forEach { oldBase ->
            val migrated = SettingsMigrations.migrateToV2(
                oldBaseUrl = oldBase,
                oldApiKey = "sk-maybe-secret",
                oldConfirmModeName = "INVALID_MODE",
                oldStepDelayMs = 99999L,
                oldGuardianEnabled = true,
                oldKeepAwake = true,
                oldRequestTimeoutSec = 5,
                oldTemperature = 9.0
            )
            assertEquals("旧地址 $oldBase 不应保留 Key", "", migrated.apiKey)
            assertEquals("https://api.deepseek.com/v1", migrated.baseUrl)
            assertEquals("deepseek-flash", migrated.model)
            assertEquals(AppSettings.UNLIMITED_STEPS, migrated.maxSteps)
            assertEquals(ConfirmMode.SMART, migrated.confirmMode)
            // 越界旧偏好仍会被 sanitized 收敛到安全范围
            assertEquals(3000L, migrated.stepDelayMs)
            assertEquals(15, migrated.requestTimeoutSec)
            assertEquals(1.0, migrated.temperature, 0.0001)
        }
    }
}