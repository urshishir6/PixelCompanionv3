package com.pixel.companion

/** Active inference / hardware execution backend. */
enum class BackendMode(val code: String, val label: String) {
    LOCAL_TABLET("LOCAL_TABLET", "Local"),
    PC_HYBRID("PC_HYBRID", "PC Hybrid"),
    ESP32_BRIDGE("ESP32_BRIDGE", "ESP32 Bridge");

    companion object {
        fun fromCode(code: String?): BackendMode =
            values().firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: LOCAL_TABLET
    }
}

/** Snapshot of device memory and thermal headroom for throttling heavy background work. */
data class ThermalBudget(
    val lowMemory: Boolean = false,
    val freeMemMb: Long = 512,
    val maxVisionFps: Int = 2,
    val maxContextTurns: Int = 8,
    val note: String = "normal"
)

/**
 * Computes conservative RAM/thermal limits so low-RAM tablets throttle background vision FPS
 * or LLM context length instead of OOM-killing PixelService.
 */
object ThermalGuard {
    fun evaluate(freeMemMb: Long, lowMemoryFlag: Boolean, configuredVisionFps: Int, configuredTurns: Int): ThermalBudget {
        return when {
            lowMemoryFlag || freeMemMb < 160 -> ThermalBudget(
                lowMemory = true,
                freeMemMb = freeMemMb,
                maxVisionFps = 0, // pause continuous vision under memory pressure
                maxContextTurns = configuredTurns.coerceAtMost(2),
                note = "low_ram_throttled"
            )
            freeMemMb < 320 -> ThermalBudget(
                lowMemory = false,
                freeMemMb = freeMemMb,
                maxVisionFps = configuredVisionFps.coerceIn(0, 1),
                maxContextTurns = configuredTurns.coerceAtMost(4),
                note = "moderate_ram"
            )
            else -> ThermalBudget(
                lowMemory = false,
                freeMemMb = freeMemMb,
                maxVisionFps = configuredVisionFps.coerceIn(0, 5),
                maxContextTurns = configuredTurns.coerceIn(0, 16),
                note = "normal"
            )
        }
    }

    fun currentFreeMemMb(): Long {
        val rt = Runtime.getRuntime()
        val max = rt.maxMemory()
        val used = rt.totalMemory() - rt.freeMemory()
        return ((max - used).coerceAtLeast(0L)) / (1024L * 1024L)
    }
}
