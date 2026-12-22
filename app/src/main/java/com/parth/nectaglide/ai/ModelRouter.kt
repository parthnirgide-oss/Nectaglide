package com.parth.nectaglide.ai

import com.parth.nectaglide.data.ModelCategory
import com.parth.nectaglide.data.ModelSpec
import com.parth.nectaglide.data.QuotaTracker
import com.parth.nectaglide.data.SecurePrefs

/**
 * Free-tier Auto-Router mapped directly to Google AI Studio free quotas:
 *  - High-RPD vision workhorses first (500 RPD Flash-Lite tiers)
 *  - Massive-RPD Gemma 4 tiers for compact/text fallback (14.4K RPD)
 *  - Tighter 20-RPD flagship Flash / Hydrogen tiers saved for stuck loops
 *  - Unlimited-RPD Live API models first for Skydive Interactive Mode
 */
class ModelRouter(
    private val prefs: SecurePrefs,
    private val quota: QuotaTracker
) {

    companion object {
        val REST_MODELS = listOf(
            // Tier 1: High-quota multimodal workhorses (500 RPD, 250K TPM)
            ModelSpec("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", ModelCategory.TEXT_VISION, 15, 250_000, 500, true, 1),
            ModelSpec("gemini-3.1-flash-lite", "Gemini 3.1 Flash-Lite", ModelCategory.TEXT_VISION, 15, 250_000, 500, true, 2),

            // Tier 2: Massive daily quota open models (14.4K RPD, 16K TPM)
            ModelSpec("gemma-4-26b-a4b-it", "Gemma 4 26B", ModelCategory.TEXT_VISION, 30, 16_000, 14_400, true, 3),
            ModelSpec("gemma-4-31b-it", "Gemma 4 31B", ModelCategory.TEXT_VISION, 30, 16_000, 14_400, true, 4),

            // Tier 3: Stronger reasoning fallbacks (20 RPD each — saved for stuck loops / exhaustion)
            ModelSpec("gemini-3.8-flash", "Gemini 3.8 Flash", ModelCategory.TEXT_VISION, 5, 250_000, 20, true, 5),
            ModelSpec("gemini-3.6-flash", "Gemini 3.6 Flash", ModelCategory.TEXT_VISION, 5, 250_000, 20, true, 6),
            ModelSpec("gemini-3-flash", "Gemini 3 Flash", ModelCategory.TEXT_VISION, 5, 250_000, 20, true, 7),
            ModelSpec("gemini-4-hydrogen", "Gemini 4 Hydrogen", ModelCategory.TEXT_VISION, 5, 250_000, 20, true, 8),
            ModelSpec("gemini-2.5-flash-lite", "Gemini 2.5 Flash-Lite", ModelCategory.TEXT_VISION, 10, 250_000, 20, true, 9)
        )

        val LIVE_MODELS = listOf(
            // Unlimited RPD Live WebSocket models
            ModelSpec("gemini-4-live", "Gemini 4 Live", ModelCategory.LIVE, Int.MAX_VALUE, 65_000, Int.MAX_VALUE, true, 1),
            ModelSpec("gemini-3.8-live", "Gemini 3.8 Live", ModelCategory.LIVE, Int.MAX_VALUE, 65_000, Int.MAX_VALUE, true, 2),
            ModelSpec("gemini-3-flash-live", "Gemini 3 Flash Live", ModelCategory.LIVE, Int.MAX_VALUE, 65_000, Int.MAX_VALUE, true, 3),
            // Capped Live fallback
            ModelSpec("gemini-live-1", "Gemini Live 1", ModelCategory.LIVE, 5, 65_000, 20, true, 4)
        )

        val ALL_MODELS = REST_MODELS + LIVE_MODELS
    }

    fun pickRestModel(
        preferStronger: Boolean = false,
        excludeIds: Set<String> = emptySet()
    ): ModelSpec {
        if (!prefs.isAutoRouterEnabled() && !preferStronger) {
            val manualId = prefs.getManualRestModel()
            val manual = REST_MODELS.firstOrNull { it.id == manualId }
            if (manual != null && manual.id !in excludeIds) return manual
        }

        val candidates = REST_MODELS.filter { it.id !in excludeIds }

        // On stuck loops, try a stronger reasoning model first if available
        if (preferStronger) {
            val strongerOrder = listOf(
                "gemini-3.8-flash",
                "gemini-3.6-flash",
                "gemini-4-hydrogen",
                "gemini-3-flash"
            )
            for (id in strongerOrder) {
                val spec = candidates.firstOrNull { it.id == id }
                if (spec != null && quota.isAvailable(spec)) return spec
            }
        }

        // Standard quota-first selection
        val available = candidates.sortedBy { it.priority }.firstOrNull { quota.isAvailable(it) }
        return available ?: candidates.firstOrNull() ?: REST_MODELS.first()
    }

    fun pickLiveModel(excludeIds: Set<String> = emptySet()): ModelSpec {
        if (!prefs.isAutoRouterEnabled()) {
            val manualId = prefs.getManualLiveModel()
            val manual = LIVE_MODELS.firstOrNull { it.id == manualId }
            if (manual != null && manual.id !in excludeIds) return manual
        }

        val candidates = LIVE_MODELS.filter { it.id !in excludeIds }
        return candidates.sortedBy { it.priority }.firstOrNull { quota.isAvailable(it) }
            ?: candidates.firstOrNull()
            ?: LIVE_MODELS.first()
    }

    fun onHttpResult(modelId: String, httpCode: Int, errorBody: String?) {
        if (httpCode == 429) {
            val lower = errorBody.orEmpty().lowercase()
            if (lower.contains("day") || lower.contains("daily") || lower.contains("rpd")) {
                quota.markDailyExhausted(modelId)
            } else {
                quota.markRateLimited(modelId, 65L)
            }
        } else if (httpCode == 404 || httpCode == 403) {
            // Model unavailable for this key/project — cool down so router skips it
            quota.markRateLimited(modelId, 300L)
        }
    }
}
