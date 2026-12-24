package com.pixel.companion

import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pixel's animated face view. Delegates Canvas drawing to [FaceRenderer] and [HandRigRenderer]
 * while driving damped springs at a smooth 60 fps (16 ms active interval).
 */
class PixelFaceView(ctx: Context) : View(ctx) {
    enum class Region { HEAD, EYES, MOUTH, OTHER }
    interface Listener { fun onFaceTouch(region: Region); fun onTwoFingerHold() }

    var state: FaceState? = null
    var palette: Palette = Themes.resolve("dark")
    var intensity = 1f
    var batterySaver = false
    var showMouth = false
    var listener: Listener? = null

    private val faceRenderer = FaceRenderer()
    private val handRig = HandRigRenderer()

    private val cur = Face()
    private val vel = FloatArray(Face.N)
    private var tgt: Face = Faces.of(Emotion.NEUTRAL)
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var lastT = 0L

    // gaze (spring)
    private var gX = 0f; private var gXv = 0f; private var gY = 0f; private var gYv = 0f
    private var wanderX = 0f; private var wanderY = 0f; private var nextWander = 0L
    private var sacX = 0f; private var sacY = 0f; private var nextSaccade = 0L
    private var touching = false; private var touchX = 0f; private var touchY = 0f; private var touchUntil = 0L

    // blink & idle
    private var blinkStart = -1000L; private var blinkDur = 140f; private var nextBlink = 0L
    private enum class Idle { NONE, SWEEP, HOP, SQUINT }
    private var idle = Idle.NONE; private var idleStart = 0L; private var nextIdle = 0L
    private var hopY = 0f; private var hopV = 0f
    private var squint = 0f
    private var sweepX = 0f

    private var asleepNow = false; private var talkingNow = false; private var talkEnv = 0f
    private var flipStartMs = -1000L; private var flipDurMs = 520f

    // RPS animation state
    private enum class RpsAnim { NONE, COUNTDOWN, REVEAL }
    private var rpsAnim = RpsAnim.NONE
    private var rpsAnimStartMs = 0L
    private var rpsAnimEndMs = 0L
    private var rpsPixelMove = RpsMove.ROCK
    private var rpsOutcome = RpsOutcome.DRAW

    // geometry of last frame for hit-testing
    private var fcx = 0f; private var fcy = 0f; private var gew = 1f; private var geh = 1f

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            step(); invalidate()
            handler.postDelayed(this, interval())
        }
    }

    private fun interval(): Long = when {
        asleepNow -> 110L
        batterySaver -> 66L
        else -> 16L
    }

    fun start() { if (running) return; running = true; lastT = SystemClock.uptimeMillis(); handler.post(tick) }
    fun stop() { running = false; handler.removeCallbacks(tick) }

    fun triggerFlipReveal(durationMs: Long = 520L) {
        flipStartMs = SystemClock.uptimeMillis()
        flipDurMs = durationMs.coerceIn(220L, 1200L).toFloat()
        invalidate()
    }

    fun setRpsCountdown(tickIndex: Int) {
        rpsAnim = RpsAnim.COUNTDOWN
        rpsAnimStartMs = SystemClock.uptimeMillis()
        rpsAnimEndMs = rpsAnimStartMs + 1600L
        invalidate()
    }

    fun setRpsReveal(pixelMove: RpsMove, outcome: RpsOutcome, durationMs: Long = 3500L) {
        rpsAnim = RpsAnim.REVEAL
        rpsPixelMove = pixelMove
        rpsOutcome = outcome
        rpsAnimStartMs = SystemClock.uptimeMillis()
        rpsAnimEndMs = rpsAnimStartMs + durationMs.coerceIn(1800L, 6000L)
        invalidate()
    }

    fun clearRpsAnim() {
        rpsAnim = RpsAnim.NONE
        invalidate()
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    private fun step() {
        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastT) / 1000f).coerceIn(0.001f, 0.08f); lastT = now
        val st = state
        asleepNow = st?.asleep == true
        talkingNow = st?.talking == true
        val emo = st?.emotion ?: Emotion.NEUTRAL
        tgt = if (asleepNow) Faces.sleeping else Faces.of(emo)
        if (rpsAnim != RpsAnim.NONE && now > rpsAnimEndMs) rpsAnim = RpsAnim.NONE
        val resting = !asleepNow && emo == Emotion.NEUTRAL && !touching && rpsAnim == RpsAnim.NONE

        if (!resting) { idle = Idle.NONE; squint = 0f }
        else if (idle == Idle.NONE && now >= nextIdle) {
            if (nextIdle != 0L) {
                idle = when ((Math.random() * 4).toInt()) {
                    0 -> Idle.SWEEP
                    1 -> Idle.HOP
                    2 -> Idle.SQUINT
                    else -> { blinkDur = 440f; blinkStart = now; Idle.NONE }
                }
                idleStart = now
                if (idle == Idle.HOP) hopV = -height * 3.4f
            }
            nextIdle = now + (6500 + Math.random() * 9000).toLong()
        }
        val ip = (now - idleStart)
        sweepX = 0f
        when (idle) {
            Idle.SWEEP -> if (ip > 2000) idle = Idle.NONE else sweepX = sin(ip / 2000f * 2f * PI.toFloat()) * 0.95f
            Idle.SQUINT -> if (ip > 850) { idle = Idle.NONE; squint = 0f } else squint = 0.3f * sin(ip / 850f * PI.toFloat())
            Idle.HOP -> if (ip > 900) idle = Idle.NONE
            Idle.NONE -> {}
        }

        val n = max(1, ceil(dt / 0.008f).toInt()); val h = dt / n
        for (s in 0 until n) {
            for (i in 0 until Face.N) {
                val a = SPRING_K * (tgt.v[i] - cur.v[i]) - SPRING_D * vel[i]
                vel[i] += a * h; cur.v[i] += vel[i] * h
            }
            val a2 = -460f * hopY - 22f * hopV
            hopV += a2 * h; hopY += hopV * h
        }
        cur.color = Face.mix(cur.color, tgt.color, 1f - exp(-dt * 11f))
        clampFace()

        if (touching && now > touchUntil) touching = false
        if (now > nextWander) {
            wanderX = (Math.random().toFloat() - 0.5f) * 1.2f
            wanderY = (Math.random().toFloat() - 0.5f) * 0.55f
            nextWander = now + (2200 + Math.random() * 3800).toLong()
        }
        if (now > nextSaccade) {
            sacX = (Math.random().toFloat() - 0.5f) * 0.14f; sacY = (Math.random().toFloat() - 0.5f) * 0.09f
            nextSaccade = now + (350 + Math.random() * 1100).toLong()
        }
        var tx = 0f; var ty = 0f
        val camBiasX = st?.gazeBiasX ?: 0f
        val camBiasY = st?.gazeBiasY ?: 0f
        if (touching) { tx = touchX; ty = touchY }
        else if (rpsAnim != RpsAnim.NONE) {
            tx = if (rpsAnim == RpsAnim.COUNTDOWN) 0.38f else 0.25f * sin(now * 0.004).toFloat() + 0.2f
            ty = 0.22f
        } else if (!asleepNow) {
            tx = (wanderX * intensity * 0.65f + sacX + camBiasX * 0.65f).coerceIn(-1.1f, 1.1f)
            ty = (wanderY * intensity * 0.65f + sacY + camBiasY * 0.55f).coerceIn(-0.9f, 0.9f)
            if (idle == Idle.SWEEP) { tx = sweepX; ty = 0f }
        }
        for (s in 0 until n) {
            gXv += (190f * (tx - gX) - 18f * gXv) * h; gX += gXv * h
            gYv += (190f * (ty - gY) - 18f * gYv) * h; gY += gYv * h
        }

        if (!asleepNow && now >= nextBlink) {
            blinkStart = now; blinkDur = 140f
            nextBlink = now + if (Math.random() < 0.14) 340L else (2500 + Math.random() * 4200).toLong()
        }
        val target = if (talkingNow) (abs(sin(now * 0.013)) * (0.55 + 0.45 * sin(now * 0.0047))).toFloat() else 0f
        talkEnv += (target - talkEnv) * (1f - exp(-dt * 20f))
    }

    private fun clampFace() {
        val v = cur.v
        v[0] = v[0].coerceIn(0.2f, 1.7f); v[1] = v[1].coerceIn(0.2f, 1.7f)
        v[2] = v[2].coerceIn(0f, 1f); v[3] = v[3].coerceIn(-1f, 1f)
        v[7] = v[7].coerceIn(0.3f, 1.6f); v[8] = v[8].coerceIn(0.3f, 1.6f)
        v[10] = v[10].coerceIn(-1f, 1f); v[12] = v[12].coerceIn(0.1f, 1f)
        for (i in CLAMP_INDICES) v[i] = v[i].coerceIn(0f, 1f)
        v[27] = v[27].coerceIn(-14f, 14f)
    }

    private fun blinkAmount(now: Long): Float {
        val p = (now - blinkStart) / blinkDur
        return if (p in 0f..1f) 1f - abs(2f * p - 1f) else 0f
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawColor(palette.bg)
        val f = cur
        val ew = min(w * 0.19f, h * 0.30f); val eh = ew * 1.22f
        val now = SystemClock.uptimeMillis()
        val col = palette.tint(f.color)
        val inten = intensity
        val floatY = (sin(now * 0.0017) * h * 0.010 * inten).toFloat()
        val breathe = 1f + (sin(now * 0.0022) * 0.010 * inten).toFloat()
        val bounce = abs(sin(now * 0.009)).toFloat() * h * 0.03f * f.bounce * inten
        val tremble = sin(now * 0.085).toFloat() * ew * 0.035f * f.tremble
        val bob = -talkEnv * ew * 0.05f
        fcx = w / 2f; fcy = h * 0.46f; gew = ew; geh = eh
        val blink = blinkAmount(now)

        val rpsElapsed = (now - rpsAnimStartMs).coerceAtLeast(0L)
        val (shakeX, shakeY) = handRig.screenShake(rpsElapsed, rpsAnim == RpsAnim.REVEAL)

        var extraTilt = 0f
        var extraY = 0f
        if (rpsAnim == RpsAnim.REVEAL) {
            val rp = (rpsElapsed / 3500f).coerceIn(0f, 1f)
            when (rpsOutcome) {
                RpsOutcome.USER_WIN -> {
                    extraTilt = sin(now * 0.0038).toFloat() * 4.5f
                    extraY = sin(rp * PI.toFloat()) * h * 0.025f
                }
                RpsOutcome.DRAW -> extraTilt = sin(now * 0.010).toFloat() * 7.5f * (1f - rp * 0.5f)
                RpsOutcome.PIXEL_WIN -> extraY = -abs(sin(now * 0.012)).toFloat() * h * 0.022f * (1f - rp * 0.4f)
            }
        }

        c.save()
        c.translate(fcx + tremble + shakeX, fcy + floatY - bounce + hopY + bob + extraY + shakeY)
        val fp = ((now - flipStartMs) / flipDurMs)
        var flipScaleX = 1f
        var flipDeg = 0f
        if (fp in 0f..1f) {
            val sfp = sin(fp * PI.toFloat())
            flipScaleX = max(0.12f, abs(cos(fp * PI.toFloat())))
            flipDeg = sfp * 12f
        }
        c.rotate(f.tilt * inten + flipDeg + extraTilt)
        c.scale(breathe * flipScaleX, breathe * (1f + (1f - flipScaleX) * 0.08f))
        if (f.ring > 0.02f) faceRenderer.drawRing(c, palette, ew, eh, col, f.ring, state?.level ?: 0f, now)
        val ambSquint = state?.ambientSquint ?: 0f
        faceRenderer.drawEye(c, f, true, ew, eh, col, blink, gX, gY, gXv, gYv, talkEnv, squint, ambSquint, now)
        faceRenderer.drawEye(c, f, false, ew, eh, col, blink, gX, gY, gXv, gYv, talkEnv, squint, ambSquint, now)
        if (showMouth) faceRenderer.drawMouth(c, f, ew, eh, col, talkingNow, talkEnv)
        faceRenderer.drawExtras(c, palette, f, ew, eh, col, now)
        c.restore()

        when (rpsAnim) {
            RpsAnim.COUNTDOWN -> handRig.drawCountdown(c, palette, w, h, col, rpsElapsed, now)
            RpsAnim.REVEAL -> handRig.drawReveal(c, palette, w, h, fcx, fcy, ew, eh, col, rpsPixelMove, rpsOutcome, rpsElapsed, now)
            RpsAnim.NONE -> {}
        }
        faceRenderer.drawStatusCue(c, state, w, h)
    }

    private val twoFinger = Runnable { listener?.onTwoFingerHold() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                touching = true; touchUntil = SystemClock.uptimeMillis() + 1500
                touchX = ((e.x - fcx) / (width * 0.3f)).coerceIn(-1f, 1f)
                touchY = ((e.y - fcy) / (height * 0.3f)).coerceIn(-1f, 1f)
                if (e.actionMasked == MotionEvent.ACTION_DOWN) listener?.onFaceTouch(regionAt(e.x, e.y))
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) handler.postDelayed(twoFinger, 800)
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(twoFinger)
        }
        return true
    }

    private fun regionAt(x: Float, y: Float): Region {
        val dx = abs(x - fcx); val dy = y - fcy
        return when {
            dy < -geh * 0.62f && dx < gew * 2.6f -> Region.HEAD
            dy in (-geh * 0.62f)..(geh * 0.62f) && dx < gew * 1.9f -> Region.EYES
            dy > geh * 0.62f && dy < geh * 0.62f + gew * 1.4f && dx < gew * 1.5f -> Region.MOUTH
            else -> Region.OTHER
        }
    }

    companion object {
        private const val SPRING_K = 260f
        private const val SPRING_D = 20f
        private val CLAMP_INDICES = intArrayOf(4, 9, 11, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26)
    }
}
