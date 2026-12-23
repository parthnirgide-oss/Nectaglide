package com.parth.nectaglide.data

import android.content.Context
import android.content.SharedPreferences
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

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("nectaglide_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_ALIAS = "nectaglide_master_key"
        private const val KEY_API_ENC = "api_key_enc"
        private const val KEY_API_IV = "api_key_iv"
        private const val KEY_ONBOARDING_COMPLETE = "onboarding_complete"
        private const val KEY_AUTO_ROUTER = "auto_router"
        private const val KEY_MANUAL_REST = "manual_rest_model"
        private const val KEY_MANUAL_LIVE = "manual_live_model"
        private const val KEY_CURSOR_STYLE = "cursor_style"
        private const val KEY_CURSOR_TRAIL = "cursor_trail"
        private const val KEY_SENSITIVE_CONFIRM = "sensitive_confirm"
        private const val KEY_VOICE_FEEDBACK = "voice_feedback"
        private const val KEY_BLOCKLIST_CSV = "blocklist_csv"
        private const val KEY_MIC_SENSITIVITY = "mic_sensitivity"

        private val DEFAULT_BLOCKLIST = emptySet<String>()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    fun setApiKey(rawKey: String) = saveApiKey(rawKey)

    fun saveApiKey(rawKey: String) {
        val clean = rawKey.trim()
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_API_ENC).remove(KEY_API_IV).apply()
            return
        }
        runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val enc = cipher.doFinal(clean.toByteArray(Charsets.UTF_8))
            prefs.edit()
                .putString(KEY_API_ENC, Base64.encodeToString(enc, Base64.NO_WRAP))
                .putString(KEY_API_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        }
    }

    fun getApiKey(): String {
        val encB64 = prefs.getString(KEY_API_ENC, null) ?: return ""
        val ivB64 = prefs.getString(KEY_API_IV, null) ?: return ""
        return runCatching {
            val enc = Base64.decode(encB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(enc), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun isOnboardingComplete(): Boolean = prefs.getBoolean(KEY_ONBOARDING_COMPLETE, false)
    fun setOnboardingComplete(v: Boolean) = prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETE, v).apply()

    fun isAutoRouterEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_ROUTER, true)
    fun setAutoRouterEnabled(v: Boolean) = prefs.edit().putBoolean(KEY_AUTO_ROUTER, v).apply()
    fun isAutoRouter(): Boolean = isAutoRouterEnabled()
    fun setAutoRouter(v: Boolean) = setAutoRouterEnabled(v)

    fun getManualRestModel(): String = prefs.getString(KEY_MANUAL_REST, "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
    fun setManualRestModel(id: String) = prefs.edit().putString(KEY_MANUAL_REST, id).apply()

    fun getManualLiveModel(): String = prefs.getString(KEY_MANUAL_LIVE, "gemini-4-live") ?: "gemini-4-live"
    fun setManualLiveModel(id: String) = prefs.edit().putString(KEY_MANUAL_LIVE, id).apply()

    fun getCursorStyle(): CursorStyle {
        val name = prefs.getString(KEY_CURSOR_STYLE, CursorStyle.CYBER_NEON.name)
        return runCatching { CursorStyle.valueOf(name ?: "") }.getOrDefault(CursorStyle.CYBER_NEON)
    }
    fun setCursorStyle(style: CursorStyle) = prefs.edit().putString(KEY_CURSOR_STYLE, style.name).apply()

    fun isCursorTrailEnabled(): Boolean = prefs.getBoolean(KEY_CURSOR_TRAIL, true)
    fun setCursorTrailEnabled(v: Boolean) = prefs.edit().putBoolean(KEY_CURSOR_TRAIL, v).apply()

    fun isSensitiveConfirmEnabled(): Boolean = prefs.getBoolean(KEY_SENSITIVE_CONFIRM, true)
    fun setSensitiveConfirmEnabled(v: Boolean) = prefs.edit().putBoolean(KEY_SENSITIVE_CONFIRM, v).apply()

    fun isVoiceFeedbackEnabled(): Boolean = prefs.getBoolean(KEY_VOICE_FEEDBACK, true)
    fun setVoiceFeedbackEnabled(v: Boolean) = prefs.edit().putBoolean(KEY_VOICE_FEEDBACK, v).apply()

    /** RMS threshold for interrupting Skydive Live speech (lower = more sensitive). Default: 1400f */
    fun getMicSensitivityThreshold(): Float = prefs.getFloat(KEY_MIC_SENSITIVITY, 1400f)
    fun setMicSensitivityThreshold(v: Float) = prefs.edit().putFloat(KEY_MIC_SENSITIVITY, v.coerceIn(400f, 5000f)).apply()

    fun getBlocklist(): Set<String> {
        if (!prefs.contains(KEY_BLOCKLIST_CSV)) return DEFAULT_BLOCKLIST
        val csv = prefs.getString(KEY_BLOCKLIST_CSV, "").orEmpty()
        if (csv.isBlank()) return emptySet()
        return csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun setBlocklist(pkgs: Set<String>) {
        val csv = pkgs.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")
        prefs.edit().putString(KEY_BLOCKLIST_CSV, csv).commit()
    }

    fun exportSettingsJson(): String {
        val obj = JSONObject().apply {
            put("autoRouter", isAutoRouterEnabled())
            put("manualRestModel", getManualRestModel())
            put("manualLiveModel", getManualLiveModel())
            put("cursorStyle", getCursorStyle().name)
            put("cursorTrail", isCursorTrailEnabled())
            put("sensitiveConfirm", isSensitiveConfirmEnabled())
            put("voiceFeedback", isVoiceFeedbackEnabled())
            put("micSensitivityThreshold", getMicSensitivityThreshold().toDouble())
            put("blocklist", JSONArray(getBlocklist().toList()))
        }
        return obj.toString(2)
    }

    fun importSettingsJson(json: String): Boolean {
        return runCatching {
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
            if (obj.has("micSensitivityThreshold")) setMicSensitivityThreshold(obj.getDouble("micSensitivityThreshold").toFloat())
            if (obj.has("blocklist")) {
                val arr = obj.getJSONArray("blocklist")
                val set = mutableSetOf<String>()
                for (i in 0 until arr.length()) set.add(arr.getString(i))
                setBlocklist(set)
            }
            true
        }.getOrDefault(false)
    }
}
