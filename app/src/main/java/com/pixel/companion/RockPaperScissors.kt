package com.pixel.companion

import kotlin.math.sqrt
import kotlin.random.Random

enum class RpsMove(val label: String, val emoji: String, val labelNe: String, val labelKo: String) {
    ROCK("Rock", "✊", "ढुङ्गा", "바위"),
    PAPER("Paper", "✋", "कागज", "보"),
    SCISSORS("Scissors", "✌️", "कैंची", "가위");

    companion object {
        fun fromTag(raw: String?): RpsMove? {
            val k = raw?.trim()?.lowercase() ?: return null
            return when {
                k == "rock" || k == "stone" || k == "ढुङ्गा" || k == "바위" -> ROCK
                k == "paper" || k == "कागज" || k == "보" -> PAPER
                k == "scissors" || k == "scissor" || k == "कैंची" || k == "가위" -> SCISSORS
                else -> null
            }
        }

        fun randomMove(): RpsMove = values()[Random.nextInt(values().size)]
    }
}

enum class RpsOutcome { USER_WIN, PIXEL_WIN, DRAW }

data class RpsScore(
    var userWins: Int = 0,
    var pixelWins: Int = 0,
    var draws: Int = 0,
    var currentStreak: Int = 0,
    var bestStreak: Int = 0,
    var lastWinner: String = "none"
) {
    fun record(outcome: RpsOutcome) {
        when (outcome) {
            RpsOutcome.USER_WIN -> {
                userWins++
                currentStreak = if (lastWinner == "user") currentStreak + 1 else 1
                if (currentStreak > bestStreak) bestStreak = currentStreak
                lastWinner = "user"
            }
            RpsOutcome.PIXEL_WIN -> {
                pixelWins++
                currentStreak = if (lastWinner == "pixel") currentStreak + 1 else 1
                lastWinner = "pixel"
            }
            RpsOutcome.DRAW -> {
                draws++
                lastWinner = "draw"
                currentStreak = 0
            }
        }
    }

    fun summary(): String {
        val streakStr = when {
            currentStreak >= 2 && lastWinner == "user" -> " • 🔥 ${currentStreak}W streak"
            currentStreak >= 2 && lastWinner == "pixel" -> " • 🤖 Pixel ${currentStreak}W streak"
            else -> ""
        }
        return "You $userWins - $pixelWins Pixel ($draws draws)$streakStr"
    }
}

/** 3D normalized hand landmark compatible with MediaPipe Hand Landmarker (21 points). */
data class HandLandmark(val x: Float, val y: Float, val z: Float = 0f)

data class HandClassification(
    val move: RpsMove?,             // null == UNKNOWN
    val confidence: Float,          // 0..1
    val palmNormalZ: Float,         // palm orientation normal Z component
    val extendedFingers: Int,       // 0..5
    val lowLight: Boolean = false
)

/**
 * Dependency-safe 21-landmark hand gesture classifier (MediaPipe-compatible).
 * Uses finger extension ratios (tip-to-wrist vs PIP-to-wrist) and palm-normal orientation
 * to handle tilted hands cleanly, with explicit confidence gating and lighting checks.
 */
object HandLandmarkClassifier {
    private fun dist(a: HandLandmark, b: HandLandmark): Float {
        val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** Palm normal Z computed from cross product (indexMCP - wrist) x (pinkyMCP - wrist). */
    fun palmNormalZ(lm: List<HandLandmark>): Float {
        if (lm.size < 21) return 0f
        val w = lm[0]; val idx = lm[5]; val pnk = lm[17]
        val ax = idx.x - w.x; val ay = idx.y - w.y
        val bx = pnk.x - w.x; val by = pnk.y - w.y
        return ax * by - ay * bx
    }

    /** Finger extension ratio = dist(tip, wrist) / dist(pip, wrist). > ~1.18 means extended. */
    private fun fingerRatio(lm: List<HandLandmark>, tip: Int, pip: Int): Float {
        val base = dist(lm[pip], lm[0]).coerceAtLeast(1e-4f)
        return dist(lm[tip], lm[0]) / base
    }

    fun classify(
        lm: List<HandLandmark>?,
        handednessConfidence: Float = 1f,
        ambientLuminance: Float = 0.5f,
        minConfidence: Float = 0.55f
    ): HandClassification {
        val lowLight = ambientLuminance < 0.16f
        if (lm == null || lm.size < 21 || handednessConfidence < minConfidence) {
            return HandClassification(null, 0f, 0f, 0, lowLight)
        }
        val nz = palmNormalZ(lm)
        val indexExt = fingerRatio(lm, 8, 6) > 1.18f
        val middleExt = fingerRatio(lm, 12, 10) > 1.18f
        val ringExt = fingerRatio(lm, 16, 14) > 1.18f
        val pinkyExt = fingerRatio(lm, 20, 18) > 1.18f
        val thumbExt = dist(lm[4], lm[17]) > dist(lm[3], lm[17]) * 1.15f

        val extCount = (if (thumbExt) 1 else 0) + (if (indexExt) 1 else 0) +
            (if (middleExt) 1 else 0) + (if (ringExt) 1 else 0) + (if (pinkyExt) 1 else 0)

        val (move, baseConf) = when {
            !indexExt && !middleExt && !ringExt && !pinkyExt -> RpsMove.ROCK to 0.90f
            indexExt && middleExt && ringExt && pinkyExt -> RpsMove.PAPER to 0.92f
            indexExt && middleExt && !ringExt && !pinkyExt -> RpsMove.SCISSORS to 0.89f
            else -> null to 0.30f
        }
        val tiltPenalty = if (kotlin.math.abs(nz) < 0.002f) 0.90f else 1.0f
        val lightPenalty = if (lowLight) 0.78f else 1.0f
        val conf = (baseConf * handednessConfidence * tiltPenalty * lightPenalty).coerceIn(0f, 1f)
        return HandClassification(if (conf >= minConfidence) move else null, conf, nz, extCount, lowLight)
    }
}

/** 5-of-7 multi-frame temporal consensus window eliminating single-frame gesture flicker. */
class ConsensusWindow(private val windowSize: Int = 7, private val requiredVotes: Int = 5) {
    private val history = ArrayDeque<RpsMove?>()

    fun reset() { history.clear() }

    /** Adds a frame classification and returns the stabilized move once consensus is reached. */
    fun push(move: RpsMove?): RpsMove? {
        if (history.size >= windowSize) history.removeFirst()
        history.addLast(move)
        if (history.size < requiredVotes) return null
        val counts = HashMap<RpsMove, Int>()
        for (m in history) {
            if (m != null) counts[m] = (counts[m] ?: 0) + 1
        }
        val best = counts.maxByOrNull { it.value } ?: return null
        return if (best.value >= requiredVotes) best.key else null
    }
}

/** Pure game rules, offline banter, and fallback gesture heuristic for Rock-Paper-Scissors. */
object RpsJudge {
    fun decide(user: RpsMove, pixel: RpsMove): RpsOutcome = when {
        user == pixel -> RpsOutcome.DRAW
        (user == RpsMove.ROCK && pixel == RpsMove.SCISSORS) ||
            (user == RpsMove.PAPER && pixel == RpsMove.ROCK) ||
            (user == RpsMove.SCISSORS && pixel == RpsMove.PAPER) -> RpsOutcome.USER_WIN
        else -> RpsOutcome.PIXEL_WIN
    }

    /** Crisp offline banter when PC LLM is unreachable. */
    fun offlineBanter(outcome: RpsOutcome, streak: Int, lang: String): String {
        val isNe = lang.startsWith("ne", ignoreCase = true)
        val isKo = lang.startsWith("ko", ignoreCase = true)
        return when {
            isNe -> when (outcome) {
                RpsOutcome.PIXEL_WIN -> if (streak >= 2) "वाह! लगातार $streak जित! फेरि खेल्ने?" else "म जितेँ! अर्को राउन्ड खेल्ने?"
                RpsOutcome.USER_WIN -> if (streak >= 2) "ओह, तपाईं लगातार $streak पटक जित्नुभयो!" else "हम्फ, म हारेँ... फेरि खेलौं!"
                RpsOutcome.DRAW -> "बराबरी भयो! रिम्याच?"
            }
            isKo -> when (outcome) {
                RpsOutcome.PIXEL_WIN -> if (streak >= 2) "${streak}연승! 한 판 더 할까요?" else "제가 이겼어요! 다시 할래요?"
                RpsOutcome.USER_WIN -> if (streak >= 2) "우와, ${streak}연승이네요!" else "으앙, 졌어요... 리매치!"
                RpsOutcome.DRAW -> "비겼어요! 다시 해봐요."
            }
            else -> when (outcome) {
                RpsOutcome.PIXEL_WIN -> if (streak >= 2) "Smug mode engaged: $streak wins in a row! Rematch?" else "Boom! I win that one. Play again?"
                RpsOutcome.USER_WIN -> if (streak >= 2) "Okay okay, $streak in a row? My circuits are sulking." else "Ugh, you got me... rematch?"
                RpsOutcome.DRAW -> "Same move! Great minds think alike—rematch?"
            }
        }
    }

    /**
     * Lightweight offline fallback gesture estimate from a tiny luma/edge snapshot
     * when 21-point landmarks aren't available.
     */
    fun estimateFromLumaGrid(grid: ByteArray?, width: Int = 16, height: Int = 12): RpsMove? {
        if (grid == null || grid.size < width * height) return null
        var active = 0
        var edgeHits = 0
        var minX = width; var maxX = -1
        var minY = height; var maxY = -1
        var sum = 0L
        for (i in 0 until width * height) sum += (grid[i].toInt() and 0xFF)
        val mean = (sum.toFloat() / (width * height))
        for (y in 0 until height) {
            for (x in 0 until width) {
                val v = grid[y * width + x].toInt() and 0xFF
                if (v > mean + 12f) {
                    active++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                if (x + 1 < width) {
                    val vr = grid[y * width + x + 1].toInt() and 0xFF
                    if (kotlin.math.abs(v - vr) > 22) edgeHits++
                }
            }
        }
        val total = (width * height).toFloat()
        val coverage = active / total
        if (coverage < 0.08f || maxX < minX || maxY < minY) return null
        val bboxArea = ((maxX - minX + 1) * (maxY - minY + 1)).toFloat().coerceAtLeast(1f)
        val compactness = active / bboxArea
        val edgeRatio = edgeHits / total
        return when {
            edgeRatio > 0.24f || coverage > 0.42f -> RpsMove.PAPER
            compactness < 0.58f -> RpsMove.SCISSORS
            else -> RpsMove.ROCK
        }
    }

    fun formatSpoken(user: RpsMove, pixel: RpsMove, outcome: RpsOutcome, lang: String): String {
        val isNe = lang.startsWith("ne", ignoreCase = true)
        val isKo = lang.startsWith("ko", ignoreCase = true)
        return when {
            isNe -> when (outcome) {
                RpsOutcome.USER_WIN -> "तपाईंले ${user.labelNe} र मैले ${pixel.labelNe}। तपाईं जित्नुभयो!"
                RpsOutcome.PIXEL_WIN -> "तपाईंले ${user.labelNe} र मैले ${pixel.labelNe}। म जितेँ!"
                RpsOutcome.DRAW -> "हामी दुवैको ${user.labelNe}! बराबरी भयो।"
            }
            isKo -> when (outcome) {
                RpsOutcome.USER_WIN -> "당신은 ${user.labelKo}, 저는 ${pixel.labelKo}. 당신이 이겼어요!"
                RpsOutcome.PIXEL_WIN -> "당신은 ${user.labelKo}, 저는 ${pixel.labelKo}. 제가 이겼어요!"
                RpsOutcome.DRAW -> "둘 다 ${user.labelKo}! 비겼어요."
            }
            else -> when (outcome) {
                RpsOutcome.USER_WIN -> "You picked ${user.label} and I picked ${pixel.label}. You win!"
                RpsOutcome.PIXEL_WIN -> "You picked ${user.label} and I picked ${pixel.label}. I win!"
                RpsOutcome.DRAW -> "We both picked ${user.label}! It's a draw."
            }
        }
    }
}
