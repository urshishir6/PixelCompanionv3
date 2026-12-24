package com.pixel.companion

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Animated vector hand rig renderer for Rock-Paper-Scissors:
 *  - smooth spring-interpolated poses (`ROCK` fist, `PAPER` open palm, `SCISSORS` V-sign);
 *  - anticipation wind-up during `3..2..1`, slam/reveal recoil & screen shake on `Shoot!`;
 *  - idle breathing motion and subtle framing/calibration reticle;
 *  - victory popping balloons + confetti burst when Pixel wins;
 *  - animated falling teardrops when Pixel loses.
 */
class HandRigRenderer {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val rect = RectF()
    private val tearPath = Path()
    private val starPath = Path()

    private fun alpha(color: Int, a: Float) = (color and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

    /** Returns a screen-shake offset (x, y) in pixels during the reveal slam impact. */
    fun screenShake(elapsedMs: Long, isReveal: Boolean): Pair<Float, Float> {
        if (!isReveal || elapsedMs !in 0L..260L) return 0f to 0f
        val damp = (1f - elapsedMs / 260f)
        val sx = sin(elapsedMs * 0.095f) * 14f * damp
        val sy = cos(elapsedMs * 0.12f) * 9f * damp
        return sx to sy
    }

    fun drawCountdown(c: Canvas, palette: Palette, w: Float, h: Float, col: Int, elapsedMs: Long, now: Long) {
        val handSize = min(w, h) * 0.15f
        val hx = w * 0.78f
        val baseY = h * 0.62f

        // Framing/calibration reticle during countdown
        drawReticle(c, w * 0.22f, h * 0.62f, handSize * 1.15f, col, now)

        val phase = (elapsedMs % 680L) / 680f
        // Anticipation wind-up + pump
        val pumpY = -abs(sin(phase * PI.toFloat())) * handSize * 0.62f
        val tilt = sin(phase * PI.toFloat() * 2f) * 9f
        val breathe = 1f + sin(now * 0.004f) * 0.025f
        drawVectorHand(c, palette, RpsMove.ROCK, hx, baseY + pumpY, handSize * breathe, tilt, col, 1f)
    }

    fun drawReveal(
        c: Canvas, palette: Palette, w: Float, h: Float, fcx: Float, fcy: Float,
        ew: Float, eh: Float, col: Int, pixelMove: RpsMove, outcome: RpsOutcome,
        elapsedMs: Long, now: Long
    ) {
        val handSize = min(w, h) * 0.155f
        val hx = w * 0.78f
        val baseY = h * 0.62f

        // Slam/reveal recoil curve (overshoots to 1.24x then settles to 1.0x)
        val popP = (elapsedMs / 320f).coerceIn(0f, 1f)
        val recoilScale = when {
            popP < 0.35f -> 0.75f + (popP / 0.35f) * 0.49f
            popP < 0.75f -> 1.24f - ((popP - 0.35f) / 0.40f) * 0.28f
            else -> 0.96f + ((popP - 0.75f) / 0.25f) * 0.04f
        }
        val breathe = 1f + sin(now * 0.0035f) * 0.02f
        val tilt = sin(elapsedMs * 0.005f) * (if (outcome == RpsOutcome.PIXEL_WIN) 11f else 4f)
        drawVectorHand(c, palette, pixelMove, hx, baseY, handSize * recoilScale * breathe, tilt, col, 1f)

        val progress = (elapsedMs / 3500f).coerceIn(0f, 1f)
        when (outcome) {
            RpsOutcome.PIXEL_WIN -> drawVictoryBalloons(c, w, h, progress, now)
            RpsOutcome.USER_WIN -> drawSadTeardrops(c, fcx, fcy, ew, eh, progress, now)
            RpsOutcome.DRAW -> {}
        }
    }

    private fun drawReticle(c: Canvas, cx: Float, cy: Float, size: Float, col: Int, now: Long) {
        val pulse = 0.55f + 0.3f * sin(now * 0.006f)
        line.color = alpha(col, 0.35f * pulse)
        line.strokeWidth = max(2f, size * 0.025f)
        val r = size * 0.52f
        val k = r * 0.28f
        c.drawLine(cx - r, cy - r, cx - r + k, cy - r, line)
        c.drawLine(cx - r, cy - r, cx - r, cy - r + k, line)
        c.drawLine(cx + r, cy - r, cx + r - k, cy - r, line)
        c.drawLine(cx + r, cy - r, cx + r, cy - r + k, line)
        c.drawLine(cx - r, cy + r, cx - r + k, cy + r, line)
        c.drawLine(cx - r, cy + r, cx - r, cy + r - k, line)
        c.drawLine(cx + r, cy + r, cx + r - k, cy + r, line)
        c.drawLine(cx + r, cy + r, cx + r, cy + r - k, line)
    }

    private fun drawVectorHand(c: Canvas, palette: Palette, move: RpsMove, cx: Float, cy: Float, size: Float, deg: Float, col: Int, a: Float) {
        c.save()
        c.translate(cx, cy)
        c.rotate(deg)
        val s = size * 0.5f

        fill.color = alpha(col, 0.14f * a)
        c.drawCircle(0f, 0f, s * 1.25f, fill)

        fill.color = alpha(col, 0.92f * a)
        line.color = alpha(palette.bg, 0.65f * a)
        line.strokeWidth = max(2f, s * 0.07f)

        when (move) {
            RpsMove.ROCK -> {
                rect.set(-s * 0.65f, -s * 0.18f, s * 0.65f, s * 0.72f)
                c.drawRoundRect(rect, s * 0.35f, s * 0.35f, fill)
                for (i in 0..3) {
                    val fx = -s * 0.45f + i * s * 0.30f
                    rect.set(fx - s * 0.16f, -s * 0.55f, fx + s * 0.16f, s * 0.05f)
                    c.drawRoundRect(rect, s * 0.16f, s * 0.16f, fill)
                    c.drawRoundRect(rect, s * 0.16f, s * 0.16f, line)
                }
                rect.set(-s * 0.62f, -s * 0.08f, s * 0.18f, s * 0.28f)
                c.drawRoundRect(rect, s * 0.18f, s * 0.18f, fill)
                c.drawRoundRect(rect, s * 0.18f, s * 0.18f, line)
            }
            RpsMove.PAPER -> {
                rect.set(-s * 0.55f, -s * 0.12f, s * 0.55f, s * 0.78f)
                c.drawRoundRect(rect, s * 0.32f, s * 0.32f, fill)
                for (i in 0..3) {
                    val fx = -s * 0.42f + i * s * 0.28f
                    val top = if (i == 1 || i == 2) -s * 0.98f else -s * 0.80f
                    c.save()
                    c.rotate((-12f + i * 8f), fx, -s * 0.08f)
                    rect.set(fx - s * 0.13f, top, fx + s * 0.13f, s * 0.02f)
                    c.drawRoundRect(rect, s * 0.13f, s * 0.13f, fill)
                    c.restore()
                }
                c.save()
                c.rotate(-38f, -s * 0.45f, s * 0.35f)
                rect.set(-s * 0.60f, -s * 0.22f, -s * 0.32f, s * 0.42f)
                c.drawRoundRect(rect, s * 0.14f, s * 0.14f, fill)
                c.restore()
            }
            RpsMove.SCISSORS -> {
                rect.set(-s * 0.52f, -s * 0.02f, s * 0.52f, s * 0.75f)
                c.drawRoundRect(rect, s * 0.30f, s * 0.30f, fill)
                c.save()
                c.rotate(-18f, -s * 0.18f, s * 0.02f)
                rect.set(-s * 0.32f, -s * 1.02f, -s * 0.04f, s * 0.10f)
                c.drawRoundRect(rect, s * 0.14f, s * 0.14f, fill)
                c.restore()
                c.save()
                c.rotate(18f, s * 0.14f, s * 0.02f)
                rect.set(s * 0.00f, -s * 1.05f, s * 0.28f, s * 0.10f)
                c.drawRoundRect(rect, s * 0.14f, s * 0.14f, fill)
                c.restore()
                rect.set(s * 0.18f, -s * 0.08f, s * 0.54f, s * 0.34f)
                c.drawRoundRect(rect, s * 0.16f, s * 0.16f, fill)
                c.drawRoundRect(rect, s * 0.16f, s * 0.16f, line)
            }
        }
        c.restore()
    }

    private fun drawStar(c: Canvas, x: Float, y: Float, r: Float) {
        starPath.reset()
        starPath.moveTo(x, y - r); starPath.quadTo(x, y, x + r, y); starPath.quadTo(x, y, x, y + r)
        starPath.quadTo(x, y, x - r, y); starPath.quadTo(x, y, x, y - r); starPath.close()
        c.drawPath(starPath, fill)
    }

    private fun drawVictoryBalloons(c: Canvas, w: Float, h: Float, progress: Float, now: Long) {
        val count = BALLOON_COLORS.size
        for (i in 0 until count) {
            val delay = i * 0.08f
            val localP = ((progress - delay) / 0.62f).coerceIn(0f, 1.35f)
            if (localP <= 0f) continue
            val bx = w * (0.12f + (i.toFloat() / (count - 1)) * 0.76f) + sin(now * 0.004 + i * 1.7).toFloat() * w * 0.025f
            val startY = h * 1.05f
            val popY = h * (0.18f + (i % 3) * 0.11f)
            val color = BALLOON_COLORS[i]
            val r = min(w, h) * (0.048f + (i % 2) * 0.012f)

            if (localP < 0.85f) {
                val rise = localP / 0.85f
                val by = startY + (popY - startY) * (1f - (1f - rise) * (1f - rise))
                line.color = alpha(color, 0.55f)
                line.strokeWidth = max(2f, r * 0.08f)
                c.drawLine(bx, by + r * 1.15f, bx + sin(now * 0.006 + i).toFloat() * r * 0.35f, by + r * 2.5f, line)
                fill.color = alpha(color, 0.92f)
                c.drawOval(bx - r, by - r * 1.15f, bx + r, by + r * 1.15f, fill)
                fill.color = alpha(0xFFFFFFFF.toInt(), 0.55f)
                c.drawOval(bx - r * 0.52f, by - r * 0.72f, bx - r * 0.18f, by - r * 0.20f, fill)
            } else {
                val burstP = ((localP - 0.85f) / 0.50f).coerceIn(0f, 1f)
                val fade = 1f - burstP
                if (fade <= 0.02f) continue
                fill.color = alpha(color, fade)
                for (p in 0 until 8) {
                    val ang = p * (PI.toFloat() * 2f / 8f) + i * 0.5f
                    val dist = r * (0.6f + burstP * 2.4f)
                    val px = bx + cos(ang) * dist
                    val py = popY + sin(ang) * dist + burstP * burstP * r * 0.8f
                    c.drawCircle(px, py, max(3f, r * 0.20f * fade), fill)
                }
                fill.color = alpha(0xFFFFF2A8.toInt(), fade)
                drawStar(c, bx, popY, r * (0.5f + burstP * 0.6f) * fade)
            }
        }
    }

    private fun drawSadTeardrops(c: Canvas, fcx: Float, fcy: Float, ew: Float, eh: Float, progress: Float, now: Long) {
        val fade = (1f - progress * 0.3f).coerceIn(0.2f, 1f)
        for (sideIdx in 0..1) {
            val side = if (sideIdx == 0) -1f else 1f
            for (d in 0..1) {
                val p = ((now / 1100f) + d * 0.5f + sideIdx * 0.22f) % 1f
                val tx = fcx + side * (ew * 1.15f + ew * 0.20f)
                val ty = fcy + eh * 0.35f + p * eh * 1.35f
                val a = sin(p * PI.toFloat()).coerceIn(0f, 1f) * fade
                fill.color = alpha(0xFF8FD8FF.toInt(), 0.92f * a)
                val tr = ew * 0.095f
                tearPath.reset()
                tearPath.moveTo(tx, ty - tr * 1.6f)
                tearPath.quadTo(tx + tr * 1.1f, ty + tr * 0.2f, tx, ty + tr)
                tearPath.quadTo(tx - tr * 1.1f, ty + tr * 0.2f, tx, ty - tr * 1.6f)
                tearPath.close()
                c.drawPath(tearPath, fill)
            }
        }
    }

    companion object {
        private val BALLOON_COLORS = intArrayOf(
            0xFFFF5E7E.toInt(),
            0xFFFFD166.toInt(),
            0xFF53F0D2.toInt(),
            0xFF7B8CFF.toInt(),
            0xFFFF8F4C.toInt(),
            0xFF9BFF78.toInt()
        )
    }
}
