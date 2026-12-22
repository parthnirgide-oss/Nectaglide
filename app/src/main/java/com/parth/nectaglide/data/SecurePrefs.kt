package com.parth.nectaglide.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecurePrefs(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "nectaglide_secure_prefs"
        private const val KEY_ALIAS = "nectaglide_api_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private const val KEY_API_CIPHERTEXT = "api_key_ct"
        private const val KEY_API_IV = "api_key_iv"
        private const val KEY_AUTO_ROUTER = "auto_router"
        private const val KEY_MANUAL_REST = "manual_rest_model"
        private const val KEY_MANUAL_LIVE = "manual_live_model"
        private const val KEY_CURSOR_STYLE = "cursor_style"
        private const val KEY_CURSOR_TRAIL = "cursor_trail"
        private const val KEY_SENSITIVE_CONFIRM = "sensitive_confirm"
        private const val KEY_VOICE_FEEDBACK = "voice_feedback"
        private const val KEY_BLOCKLIST = "app_blocklist"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"

        val DEFAULT_BLOCKLIST = setOf(
            "com.google.android.apps.nbu.paisa.user", // Google Pay
            "com.phonepe.app",                        // PhonePe
            "net.one97.paytm",                        // Paytm
            "in.org.npci.upiapp",                     // BHIM UPI
            "com.sbi.lotusintouch",                   // YONO SBI
            "com.snapwork.hdfc",                      // HDFC Bank
            "com.csam.icici.bank.imobile",            // iMobile Pay
            "com.axis.mobile",                        // Axis Mobile
            "com.x8bit.bitwarden",                    // Bitwarden
            "com.onepassword.android",                // 1Password
            "com.android.settings"                    // Protect critical system settings optionally
        )
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    fun setApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            prefs.edit().remove(KEY_API_CIPHERTEXT).remove(KEY_API_IV).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(cleaned.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        prefs.edit()
            .putString(KEY_API_CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(KEY_API_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .apply()
    }

    fun getApiKey(): String {
        val ctStr = prefs.getString(KEY_API_CIPHERTEXT, null) ?: return ""
        val ivStr = prefs.getString(KEY_API_IV, null) ?: return ""
        return try {
            val ct = Base64.decode(ctStr, Base64.NO_WRAP)
            val iv = Base64.decode(ivStr, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    fun isAutoRouterEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_ROUTER, true)
    fun setAutoRouterEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_ROUTER, enabled).apply()
    }

    fun getManualRestModel(): String =
        prefs.getString(KEY_MANUAL_REST, "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"

    fun setManualRestModel(modelId: String) {
        prefs.edit().putString(KEY_MANUAL_REST, modelId).apply()
    }

    fun getManualLiveModel(): String =
        prefs.getString(KEY_MANUAL_LIVE, "gemini-4-live") ?: "gemini-4-live"

    fun setManualLiveModel(modelId: String) {
        prefs.edit().putString(KEY_MANUAL_LIVE, modelId).apply()
    }

    fun getCursorStyle(): CursorStyle {
        val raw = prefs.getString(KEY_CURSOR_STYLE, CursorStyle.CYBER_NEON.name)
        return runCatching { CursorStyle.valueOf(raw ?: CursorStyle.CYBER_NEON.name) }
            .getOrDefault(CursorStyle.CYBER_NEON)
    }

    fun setCursorStyle(style: CursorStyle) {
        prefs.edit().putString(KEY_CURSOR_STYLE, style.name).apply()
    }

    fun isCursorTrailEnabled(): Boolean = prefs.getBoolean(KEY_CURSOR_TRAIL, true)
    fun setCursorTrailEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CURSOR_TRAIL, enabled).apply()
    }

    fun isSensitiveConfirmEnabled(): Boolean = prefs.getBoolean(KEY_SENSITIVE_CONFIRM, true)
    fun setSensitiveConfirmEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SENSITIVE_CONFIRM, enabled).apply()
    }

    fun isVoiceFeedbackEnabled(): Boolean = prefs.getBoolean(KEY_VOICE_FEEDBACK, true)
    fun setVoiceFeedbackEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_FEEDBACK, enabled).apply()
    }

    fun getBlocklist(): Set<String> {
        val stored = prefs.getStringSet(KEY_BLOCKLIST, null)
        return stored?.toSet() ?: DEFAULT_BLOCKLIST
    }

    fun setBlocklist(packages: Set<String>) {
        prefs.edit().putStringSet(KEY_BLOCKLIST, packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()).apply()
    }

    fun isOnboardingComplete(): Boolean = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
    fun setOnboardingComplete(done: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, done).apply()
    }

    /** Exports non-secret settings as JSON backup (API key is never exported). */
    fun exportSettingsJson(): String {
        val obj = JSONObject()
        obj.put("autoRouter", isAutoRouterEnabled())
        obj.put("manualRestModel", getManualRestModel())
        obj.put("manualLiveModel", getManualLiveModel())
        obj.put("cursorStyle", getCursorStyle().name)
        obj.put("cursorTrail", isCursorTrailEnabled())
        obj.put("sensitiveConfirm", isSensitiveConfirmEnabled())
        obj.put("voiceFeedback", isVoiceFeedbackEnabled())
        val arr = JSONArray()
        getBlocklist().sorted().forEach { arr.put(it) }
        obj.put("blocklist", arr)
        return obj.toString(2)
    }

    fun importSettingsJson(json: String): Boolean {
        return try {
            val obj = JSONObject(json)
            if (obj.has("autoRouter")) setAutoRouterEnabled(obj.getBoolean("autoRouter"))
            if (obj.has("manualRestModel")) setManualRestModel(obj.getString("manualRestModel"))
            if (obj.has("manualLiveModel")) setManualLiveModel(obj.getString("manualLiveModel"))
            if (obj.has("cursorStyle")) {
                runCatching { CursorStyle.valueOf(obj.getString("cursorStyle")) }
                    .onSuccess { setCursorStyle(it) }
            }
            if (obj.has("cursorTrail")) setCursorTrailEnabled(obj.getBoolean("cursorTrail"))
            if (obj.has("sensitiveConfirm")) setSensitiveConfirmEnabled(obj.getBoolean("sensitiveConfirm"))
            if (obj.has("voiceFeedback")) setVoiceFeedbackEnabled(obj.getBoolean("voiceFeedback"))
            if (obj.has("blocklist")) {
                val arr = obj.getJSONArray("blocklist")
                val set = mutableSetOf<String>()
                for (i in 0 until arr.length()) set.add(arr.getString(i))
                setBlocklist(set)
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}
