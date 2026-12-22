package com.parth.nectaglide.data

import android.content.Context
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks local daily request counts (resetting at midnight Pacific Time,
 * matching Google AI Studio's RPD reset) plus per-minute RPM and 429 cooldowns.
 */
class QuotaTracker(context: Context) {

    private val prefs = context.getSharedPreferences("nectaglide_quota_v1", Context.MODE_PRIVATE)
    private val recentMinuteCalls = ConcurrentHashMap<String, MutableList<Long>>()
    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val dailyExhausted = ConcurrentHashMap<String, Boolean>()

    private fun currentPacificDay(): String {
        return LocalDate.now(ZoneId.of("America/Los_Angeles")).toString()
    }

    @Synchronized
    private fun ensureCurrentDay() {
        val today = currentPacificDay()
        val savedDay = prefs.getString("pt_day", "")
        if (savedDay != today) {
            prefs.edit().clear().putString("pt_day", today).apply()
            dailyExhausted.clear()
            cooldownUntilMs.clear()
        }
    }

    @Synchronized
    fun recordRequest(modelId: String) {
        ensureCurrentDay()
        val key = "rpd_$modelId"
        val next = prefs.getInt(key, 0) + 1
        prefs.edit().putInt(key, next).apply()

        val now = System.currentTimeMillis()
        val list = recentMinuteCalls.getOrPut(modelId) { mutableListOf() }
        list.removeAll { now - it > 60_000L }
        list.add(now)
    }

    fun markRateLimited(modelId: String, cooldownSec: Long = 65L) {
        cooldownUntilMs[modelId] = System.currentTimeMillis() + cooldownSec * 1000L
    }

    fun markDailyExhausted(modelId: String) {
        ensureCurrentDay()
        dailyExhausted[modelId] = true
    }

    fun getUsedToday(modelId: String): Int {
        ensureCurrentDay()
        return prefs.getInt("rpd_$modelId", 0)
    }

    fun getRemainingCooldownSec(modelId: String): Long {
        val until = cooldownUntilMs[modelId] ?: return 0L
        val diff = (until - System.currentTimeMillis()) / 1000L
        return if (diff > 0) diff else 0L
    }

    fun isAvailable(spec: ModelSpec): Boolean {
        ensureCurrentDay()
        if (dailyExhausted[spec.id] == true) return false
        if (getRemainingCooldownSec(spec.id) > 0L) return false

        val usedToday = getUsedToday(spec.id)
        if (spec.rpdLimit != Int.MAX_VALUE && usedToday >= spec.rpdLimit) {
            return false
        }

        val now = System.currentTimeMillis()
        val list = recentMinuteCalls[spec.id]
        if (list != null && spec.rpmLimit != Int.MAX_VALUE) {
            synchronized(list) {
                list.removeAll { now - it > 60_000L }
                if (list.size >= spec.rpmLimit) return false
            }
        }
        return true
    }

    fun getAllUsageSnapshot(specs: List<ModelSpec>): Map<String, Int> {
        ensureCurrentDay()
        return specs.associate { it.id to getUsedToday(it.id) }
    }

    @Synchronized
    fun resetAll() {
        prefs.edit().clear().putString("pt_day", currentPacificDay()).apply()
        recentMinuteCalls.clear()
        cooldownUntilMs.clear()
        dailyExhausted.clear()
    }
}
