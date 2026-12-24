package com.pixel.companion

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates conversation turn lifecycles, active RPS game state, temporal consensus,
 * and backend mode transitions outside of [PixelCore].
 */
class SessionCoordinator(private val db: Db, private val prefs: Prefs, private val pc: PcLink, private val esp32: Esp32Bridge) {
    private val turnId = AtomicInteger()
    @Volatile var lastInteractionMs: Long = SystemClock.uptimeMillis()
    @Volatile var rpsActive: Boolean = false
    val rpsScore: RpsScore = try { db.loadRpsScore() } catch (_: Exception) { RpsScore() }
    val consensus = ConsensusWindow(windowSize = 7, requiredVotes = 5)

    fun nextTurn(): Int {
        lastInteractionMs = SystemClock.uptimeMillis()
        return turnId.incrementAndGet()
    }

    fun currentTurn(): Int = turnId.get()
    fun isCurrent(turn: Int): Boolean = turnId.get() == turn
    fun touchInteraction() { lastInteractionMs = SystemClock.uptimeMillis() }

    fun beginRps() {
        rpsActive = true
        consensus.reset()
        touchInteraction()
    }

    fun endRps() {
        rpsActive = false
        consensus.reset()
        touchInteraction()
    }

    fun recordRps(userMove: RpsMove, pixelMove: RpsMove, outcome: RpsOutcome, source: String) {
        rpsScore.record(outcome)
        try { db.recordRpsMatch(userMove, pixelMove, outcome, source, rpsScore) } catch (_: Exception) {}
    }

    fun resolveBackendMode(): BackendMode = when {
        pc.configured && pc.reachable -> BackendMode.PC_HYBRID
        prefs.esp32Enabled && esp32.connected -> BackendMode.ESP32_BRIDGE
        else -> BackendMode.LOCAL_TABLET
    }
}
