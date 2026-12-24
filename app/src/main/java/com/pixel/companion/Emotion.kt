package com.pixel.companion

/** All faces Pixel can make. NEUTRAL is the resting face between interactions. */
enum class Emotion(val tag: String) {
    NEUTRAL("neutral"), HAPPY("happy"), SAD("sad"), ANGRY("angry"), SLEEPY("sleepy"),
    EXCITED("excited"), SURPRISED("surprised"), CONFUSED("confused"), CURIOUS("curious"),
    THINKING("thinking"), LISTENING("listening"), SPEAKING("speaking"),
    EMBARRASSED("embarrassed"), PLAYFUL("playful"), ANNOYED("annoyed"), LOVE("love"), DIZZY("dizzy"),
    // Expanded micro-emotions (v2)
    FOCUSED("focused"), PROUD("proud"), ALERT("alert"), WARM("warm"), RETRY_ERROR("retry_error"),
    // PIXEL v3 expressive RPS & emo-robot emotions
    SMUG("smug"), SHOCKED("shocked"), SULKING("sulking"), HYPED("hyped");

    companion object {
        fun fromTag(t: String?): Emotion? {
            val k = t?.trim()?.lowercase()?.replace('-', '_') ?: return null
            return values().firstOrNull { it.tag == k }
        }

        /** Tags the language model may choose for a reply. */
        val modelTags: String = values()
            .filter {
                it != LISTENING && it != SPEAKING && it != THINKING &&
                    it != SLEEPY && it != DIZZY && it != RETRY_ERROR
            }
            .joinToString(", ") { it.tag }
    }
}

/**
 * Emotion state machine. A face is chosen from (a) a base emotion driven by the
 * conversation state and (b) a temporary reaction with an expiry. Nothing here ever
 * picks an emotion at random: every change comes from a named cause.
 */
class EmotionManager {
    @Volatile private var base = Emotion.NEUTRAL
    @Volatile private var reaction: Emotion? = null
    @Volatile private var until = 0L
    @Volatile var lastCause: String = "init"; private set

    fun setBase(e: Emotion, cause: String = "state") { base = e; lastCause = cause }
    fun react(e: Emotion, ms: Long, cause: String = "reaction") {
        reaction = e
        until = System.currentTimeMillis() + ms
        lastCause = cause
    }
    fun hold(e: Emotion, cause: String = "hold") = react(e, 120_000, cause)
    fun clearReaction() { reaction = null }
    fun current(): Emotion {
        val r = reaction
        return if (r != null && System.currentTimeMillis() < until) r else base
    }
}

/** What the face view needs to know each frame. Implemented by [PixelCore]. */
interface FaceState {
    val emotion: Emotion
    val talking: Boolean
    val asleep: Boolean
    val level: Float
    val backendMode: BackendMode get() = BackendMode.LOCAL_TABLET
    val cameraActive: Boolean get() = false
    val gazeBiasX: Float get() = 0f
    val gazeBiasY: Float get() = 0f
    val ambientSquint: Float get() = 0f
}
