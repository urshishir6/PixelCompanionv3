package com.pixel.companion

import java.util.Calendar

/**
 * A set of continuous parameters describing one facial expression. The view
 * interpolates the live face toward the target of the current emotion, which is
 * what makes transitions smooth without any image assets.
 */
class Face(val v: FloatArray = FloatArray(N), var color: Int = CYAN) {
    val eyeW get() = v[0]
    val eyeH get() = v[1]
    val lidTop get() = v[2]       // fraction of eye covered from above
    val slant get() = v[3]        // + = angry (inner side lower), - = sad (outer side lower)
    val cheek get() = v[4]        // 0..1 pushes the lower edge up: happy "^" eyes
    val gx get() = v[5]
    val gy get() = v[6]
    val scaleL get() = v[7]
    val scaleR get() = v[8]
    val winkR get() = v[9]
    val mouthCurve get() = v[10]  // -1 frown .. +1 smile
    val mouthOpen get() = v[11]
    val mouthW get() = v[12]
    val blush get() = v[13]
    val tear get() = v[14]
    val sparkle get() = v[15]
    val zzz get() = v[16]
    val sweat get() = v[17]
    val qmark get() = v[18]
    val vein get() = v[19]
    val dots get() = v[20]
    val tremble get() = v[21]
    val bounce get() = v[22]
    val ring get() = v[23]
    val arc get() = v[24]         // 0..1 crossfade to "^ ^" arc eyes (EMO-style happy)
    val heart get() = v[25]       // 0..1 crossfade to heart eyes
    val spiral get() = v[26]      // 0..1 crossfade to dizzy spiral eyes
    val tilt get() = v[27]        // head tilt angle in degrees (-14 .. +14)

    fun lerpTo(o: Face, t: Float, colorOverride: Int) {
        for (i in v.indices) v[i] += (o.v[i] - v[i]) * t
        color = mix(color, colorOverride, t)
    }

    companion object {
        const val N = 28
        const val CYAN = 0xFF4DE8FF.toInt()

        fun mix(a: Int, b: Int, t: Float): Int {
            fun ch(s: Int): Int {
                val x = (a shr s) and 0xFF
                val y = (b shr s) and 0xFF
                return if (Math.abs(y - x) <= 2) y else Math.round(x + (y - x) * t).coerceIn(0, 255)
            }
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }
}

private fun face(
    color: Int, eyeW: Float = 1f, eyeH: Float = 1f, lidTop: Float = 0f, slant: Float = 0f,
    cheek: Float = 0f, gx: Float = 0f, gy: Float = 0f, scaleL: Float = 1f, scaleR: Float = 1f,
    winkR: Float = 0f, mouthCurve: Float = 0.25f, mouthOpen: Float = 0f, mouthW: Float = 0.45f,
    blush: Float = 0f, tear: Float = 0f, sparkle: Float = 0f, zzz: Float = 0f, sweat: Float = 0f,
    qmark: Float = 0f, vein: Float = 0f, dots: Float = 0f, tremble: Float = 0f, bounce: Float = 0f,
    ring: Float = 0f, arc: Float = 0f, heart: Float = 0f, spiral: Float = 0f, tilt: Float = 0f
): Face = Face(
    floatArrayOf(
        eyeW, eyeH, lidTop, slant, cheek, gx, gy, scaleL, scaleR, winkR, mouthCurve, mouthOpen,
        mouthW, blush, tear, sparkle, zzz, sweat, qmark, vein, dots, tremble, bounce, ring, arc, heart, spiral, tilt
    ), color
)

object Faces {
    private fun c(hex: Long) = hex.toInt()

    private val table: Map<Emotion, Face> = mapOf(
        Emotion.NEUTRAL to face(c(0xFF3DE6FF)),
        Emotion.HAPPY to face(c(0xFF3DE6FF), arc = 1f, mouthCurve = 0.95f,
            mouthW = 0.7f, mouthOpen = 0.18f, blush = 0.35f),
        Emotion.SAD to face(c(0xFF7C9CFF), eyeH = 0.95f, lidTop = 0.12f, slant = -0.5f, gy = 0.6f,
            mouthCurve = -0.85f, mouthW = 0.4f, tear = 1f, tilt = -4f),
        Emotion.ANGRY to face(c(0xFFFF4D5E), lidTop = 0.22f, slant = 0.7f, mouthCurve = -0.75f,
            mouthW = 0.65f, mouthOpen = 0.12f, vein = 1f, tremble = 1f),
        Emotion.SLEEPY to face(c(0xFF3FA9C4), lidTop = 0.6f, slant = -0.15f, gy = 0.35f,
            mouthCurve = 0f, mouthOpen = 0.3f, mouthW = 0.25f, zzz = 1f, tilt = -6f),
        Emotion.EXCITED to face(c(0xFFFFE27A), eyeW = 1.15f, eyeH = 1.15f, mouthCurve = 1f,
            mouthOpen = 0.7f, mouthW = 0.85f, sparkle = 1f, bounce = 1f, blush = 0.4f),
        Emotion.SURPRISED to face(c(0xFF9CF6FF), eyeW = 1.1f, eyeH = 1.32f, mouthCurve = 0f,
            mouthOpen = 0.9f, mouthW = 0.2f),
        Emotion.CONFUSED to face(c(0xFFB59CFF), scaleR = 0.7f, lidTop = 0.05f, slant = 0.12f, gx = -0.4f,
            gy = -0.2f, mouthCurve = -0.15f, mouthW = 0.3f, qmark = 1f, tilt = 7f),
        Emotion.CURIOUS to face(c(0xFF53F0D2), eyeH = 1.1f, scaleR = 1.14f, gx = 0.55f, gy = -0.45f,
            mouthCurve = 0.25f, mouthOpen = 0.1f, mouthW = 0.22f, tilt = 8f),
        Emotion.THINKING to face(c(0xFF86A8FF), lidTop = 0.28f, slant = 0.25f, gx = -0.65f, gy = -0.65f,
            mouthCurve = 0f, mouthW = 0.2f, dots = 1f, tilt = -5f),
        Emotion.LISTENING to face(c(0xFF6FF2E6), eyeW = 1.07f, eyeH = 1.12f, mouthCurve = 0.1f,
            mouthW = 0.18f, mouthOpen = 0.08f, ring = 1f, tilt = 2f),
        Emotion.SPEAKING to face(c(0xFF4DE8FF), mouthCurve = 0.45f, mouthW = 0.55f),
        Emotion.EMBARRASSED to face(c(0xFFFF8FD0), lidTop = 0.2f, slant = -0.2f, gx = -0.55f, gy = 0.55f,
            mouthCurve = -0.15f, mouthW = 0.3f, blush = 1f, sweat = 1f, tilt = -4f),
        Emotion.PLAYFUL to face(c(0xFFC58BFF), winkR = 0.88f, gx = 0.3f, mouthCurve = 0.95f,
            mouthW = 0.6f, mouthOpen = 0.38f, blush = 0.2f, tilt = 6f),
        Emotion.ANNOYED to face(c(0xFFFFB45E), lidTop = 0.45f, slant = 0.12f, gx = 0.65f, gy = 0.1f,
            mouthCurve = -0.3f, mouthW = 0.45f, tilt = -3f),
        Emotion.LOVE to face(c(0xFFFF6FA8), heart = 1f, blush = 0.55f, bounce = 0.35f, mouthCurve = 0.9f, mouthW = 0.4f),
        Emotion.DIZZY to face(c(0xFFB59CFF), spiral = 1f, tremble = 0.45f, mouthCurve = -0.1f, mouthW = 0.3f, qmark = 0f, tilt = 9f),
        // Expanded micro-emotions (v2)
        Emotion.FOCUSED to face(c(0xFF5CE1E6), eyeW = 1.05f, eyeH = 0.82f, lidTop = 0.18f, slant = 0.18f,
            mouthCurve = 0.05f, mouthW = 0.32f, tilt = 0f),
        Emotion.PROUD to face(c(0xFFFFD166), eyeW = 1.06f, eyeH = 0.92f, lidTop = 0.14f, arc = 0.45f,
            mouthCurve = 0.9f, mouthW = 0.62f, blush = 0.35f, sparkle = 0.65f, bounce = 0.25f, tilt = 3f),
        Emotion.ALERT to face(c(0xFFFF9F1C), eyeW = 1.18f, eyeH = 1.24f, mouthCurve = 0f,
            mouthOpen = 0.35f, mouthW = 0.3f, ring = 0.8f, tilt = 0f),
        Emotion.WARM to face(c(0xFFFFAD99), eyeW = 1.0f, eyeH = 0.92f, lidTop = 0.12f, arc = 0.35f,
            mouthCurve = 0.72f, mouthW = 0.58f, blush = 0.65f, sparkle = 0.25f, tilt = 4f),
        Emotion.RETRY_ERROR to face(c(0xFFFF6B6B), eyeW = 0.95f, eyeH = 0.88f, lidTop = 0.22f, slant = -0.25f,
            mouthCurve = -0.35f, mouthW = 0.35f, sweat = 0.85f, qmark = 0.55f, dots = 0.4f, tilt = -6f),
        // PIXEL v3 emotions
        Emotion.SMUG to face(c(0xFFD6A8FF), eyeW = 1.06f, eyeH = 0.78f, lidTop = 0.36f, slant = 0.16f,
            gx = 0.38f, winkR = 0.28f, mouthCurve = 0.78f, mouthW = 0.52f, sparkle = 0.35f, tilt = 7f),
        Emotion.SHOCKED to face(c(0xFFFFF3B0), eyeW = 1.22f, eyeH = 1.42f, mouthCurve = -0.1f,
            mouthOpen = 0.95f, mouthW = 0.24f, tremble = 0.65f, ring = 0.65f, sweat = 0.45f, tilt = -2f),
        Emotion.SULKING to face(c(0xFF6B7BA6), eyeW = 0.92f, eyeH = 0.72f, lidTop = 0.42f, slant = -0.45f,
            gx = -0.42f, gy = 0.58f, mouthCurve = -0.92f, mouthW = 0.36f, tear = 0.55f, tilt = -10f),
        Emotion.HYPED to face(c(0xFF53FF9E), eyeW = 1.20f, eyeH = 1.24f, mouthCurve = 1f,
            mouthOpen = 0.85f, mouthW = 0.92f, sparkle = 1f, bounce = 1f, blush = 0.5f, ring = 0.5f, tilt = 5f)
    )

    val sleeping: Face = face(c(0xFF3A8EA6), lidTop = 0.96f, mouthCurve = 0f, mouthW = 0.2f, zzz = 1f, tilt = -5f)

    fun of(e: Emotion): Face = table.getValue(e)
}

class Palette(
    val dark: Boolean, val bg: Int, val text: Int, val sub: Int, val panel: Int,
    val accent: Int, val eyeMul: Float
) {
    fun tint(color: Int): Int {
        if (eyeMul >= 0.999f) return color
        fun ch(s: Int) = (((color shr s) and 0xFF) * eyeMul).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

object Themes {
    fun resolve(mode: String): Palette {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val dark = when (mode) { "light" -> false; "auto" -> hour !in 7..18; else -> true }
        return if (dark)
            Palette(true, 0xFF0B0B14.toInt(), 0xFFEDEBFF.toInt(), 0xFF9A98B8.toInt(), 0xFF171726.toInt(),
                0xFFB07CFF.toInt(), 1f)
        else
            Palette(false, 0xFFEEF0FA.toInt(), 0xFF1B1B2E.toInt(), 0xFF5B5B78.toInt(), 0xFFDDE0F2.toInt(),
                0xFF7A3FE0.toInt(), 0.62f)
    }
}
