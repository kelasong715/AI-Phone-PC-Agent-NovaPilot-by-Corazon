package com.novapilot.agent.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 使用 Android Keystore 的 AES-GCM 加密保存 API Key。
 * 如果设备 Keystore 不可用（极少数定制系统/模拟器），降级为应用私有目录中的明文标记存储，
 * 不会崩溃，也不会把密钥写到日志或外部存储。
 */
class SecretVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun save(plain: String) = saveKey(KEY_SECRET, plain)

    @Synchronized
    fun load(): String = loadKey(KEY_SECRET)

    /** 兼容旧版的第二槽位访问方法。 */
    @Synchronized
    fun saveSecondary(plain: String) = saveKey(KEY_SECONDARY_SECRET, plain)

    @Synchronized
    fun loadSecondary(): String = loadKey(KEY_SECONDARY_SECRET)

    /** 第 slot 套接口（0～MAX_PROFILES-1）的独立 API Key 槽位。 */
    @Synchronized
    fun saveSlot(slot: Int, plain: String) {
        val safeSlot = slot.coerceIn(0, MAX_SLOTS - 1)
        saveKey(slotKey(safeSlot), plain)
    }

    @Synchronized
    fun loadSlot(slot: Int): String = loadKey(slotKey(slot.coerceIn(0, MAX_SLOTS - 1)))

    /** 实时互动模式（Realtime WebSocket）独立 API Key 槽位。 */
    @Synchronized
    fun saveRealtime(plain: String) = saveKey(KEY_REALTIME_SECRET, plain)

    @Synchronized
    fun loadRealtime(): String = loadKey(KEY_REALTIME_SECRET)

    /** 豆包流式语音识别 API Key 独立加密槽位。 */
    @Synchronized
    fun saveSpeech(plain: String) = saveKey(KEY_SPEECH_SECRET, plain)

    @Synchronized
    fun loadSpeech(): String = loadKey(KEY_SPEECH_SECRET)

    private fun slotKey(slot: Int): String = when (slot) {
        0 -> KEY_SECRET
        1 -> KEY_SECONDARY_SECRET
        else -> "$KEY_SLOT_PREFIX$slot"
    }

    private fun saveKey(prefKey: String, plain: String) {
        if (plain.isEmpty()) {
            prefs.edit().remove(prefKey).apply()
            return
        }
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val payload = "v1:" +
                Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(encrypted, Base64.NO_WRAP)
            prefs.edit().putString(prefKey, payload).apply()
        } catch (_: Throwable) {
            val payload = "p1:" + Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            prefs.edit().putString(prefKey, payload).apply()
        }
    }

    private fun loadKey(prefKey: String): String {
        val stored = runCatching { prefs.getString(prefKey, null) }.getOrNull() ?: return ""
        return try {
            when {
                stored.startsWith("v1:") -> {
                    val parts = stored.split(":")
                    if (parts.size != 3) return ""
                    val iv = Base64.decode(parts[1], Base64.NO_WRAP)
                    val encrypted = Base64.decode(parts[2], Base64.NO_WRAP)
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                    String(cipher.doFinal(encrypted), Charsets.UTF_8)
                }
                stored.startsWith("p1:") -> {
                    val decoded = Base64.decode(stored.removePrefix("p1:"), Base64.NO_WRAP)
                    String(decoded, Charsets.UTF_8)
                }
                else -> ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "nova_secrets"
        private const val KEY_SECRET = "api_key"
        private const val KEY_SECONDARY_SECRET = "api_key_secondary"
        private const val KEY_SLOT_PREFIX = "api_key_slot_"
        private const val KEY_REALTIME_SECRET = "api_key_realtime"
        private const val KEY_SPEECH_SECRET = "api_key_doubao_speech"
        private const val MAX_SLOTS = 6
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "nova_api_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}