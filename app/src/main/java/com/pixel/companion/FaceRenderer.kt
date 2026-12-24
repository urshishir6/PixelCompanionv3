package com.pixel.companion

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Zero-allocation Canvas renderer for Pixel's face (squircle eyes, arcs, hearts, spirals,
 * mouth, micro-extras, and subtle camera/link status dots). Extracted from [PixelFaceView].
 */
class FaceRenderer {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    private val eyePath = Path(); private val cut = Path(); private val mouth = Path(); private val star = Path(); private val shape = Path()
    private val rect = RectF()

    private fun alpha(color: Int, a: Float) = (color and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

    fun drawRing(c: Canvas, palette: Palette, ew: Float, eh: Float, col: Int, amt: Float, level: Float, now: Long) {
        val r = eh * 1.45f + level * ew * 0.35f
        line.strokeWidth = ew * 0.05f
        line.color = alpha(palette.accent, 0.55f * amt); c.drawCircle(0f, eh * 0.05f, r, line)
        val pulse = ((now % 1400) / 1400f)
        line.color = alpha(col, (1f - pulse) * 0.35f * amt); c.drawCircle(0f, eh * 0.05f, r + pulse * ew * 0.6f, line)
    }

    fun drawEye(
        c: Canvas, f: Face, left: Boolean, ew: Float, eh: Float, col: Int,
        blink: Float, gX: Float, gY: Float, gXv: Float, gYv: Float,
        talkEnv: Float, squint: Float, ambientSquint: Float, now: Long
    ) {
        val sc = if (left) f.scaleL else f.scaleR
        val side = if (left) -1f else 1f
        val gxEff = (gX + f.gx).coerceIn(-1.3f, 1.3f)
        val speed = min(0.14f, abs(gXv) * 0.035f + abs(gYv) * 0.02f)
        var wE = ew * f.eyeW * sc
        val hFull = eh * f.eyeH * sc * (1f + 0.09f * talkEnv)
        val close = max(blink, if (left) 0f else f.winkR)
        wE *= 1f + 0.24f * close + speed
        wE *= 1f + side * 0.10f * gxEff
        val hE = max(hFull * (1f - 0.92f * close) * (1f - 0.7f * speed), ew * 0.11f)
        val ex = side * ew * 1.12f + (gX + f.gx) * ew * 0.34f
        val ey = (gY + f.gy) * eh * 0.17f

        val arcA = f.arc.coerceIn(0f, 1f); val heartA = f.heart.coerceIn(0f, 1f); val spiralA = f.spiral.coerceIn(0f, 1f)
        val solidA = (1f - max(arcA, max(heartA, spiralA))).coerceIn(0f, 1f)

        if (solidA > 0.02f) {
            rect.set(ex - wE / 2, ey - hE / 2, ex + wE / 2, ey + hE / 2)
            val rad = min(wE * 0.42f, hE / 2f)
            eyePath.reset(); eyePath.addRoundRect(rect, rad, rad, Path.Direction.CW)
            val lid = (f.lidTop + squint + ambientSquint).coerceIn(0f, 1f)
            if (lid > 0.004f || abs(f.slant) > 0.004f) {
                val inner = (lid + f.slant).coerceIn(0f, 1f) * hE
                val outer = (lid - f.slant).coerceIn(0f, 1f) * hE
                val xi = if (left) rect.right else rect.left
                val xo = if (left) rect.left else rect.right
                val pad = ew * 0.3f; val padI = if (left) pad else -pad
                cut.reset()
                cut.moveTo(xo - padI, rect.top - pad); cut.lineTo(xi + padI, rect.top - pad)
                cut.lineTo(xi + padI, rect.top + inner); cut.lineTo(xo - padI, rect.top + outer); cut.close()
                eyePath.op(cut, Path.Op.DIFFERENCE)
            }
            glow.color = alpha(col, 0.09f * solidA); glow.strokeWidth = ew * 0.34f; c.drawPath(eyePath, glow)
            glow.color = alpha(col, 0.15f * solidA); glow.strokeWidth = ew * 0.19f; c.drawPath(eyePath, glow)
            glow.color = alpha(col, 0.28f * solidA); glow.strokeWidth = ew * 0.08f; c.drawPath(eyePath, glow)
            fill.color = alpha(col, solidA); c.drawPath(eyePath, fill)
            if (close < 0.5f) {
                c.save(); c.clipPath(eyePath)
                fill.color = alpha(0xFFFFFFFF.toInt(), 0.7f * solidA)
                val gx = rect.left + wE * 0.18f + gX * wE * 0.05f; val gy = rect.top + hE * 0.12f + gY * hE * 0.03f
                c.drawRoundRect(gx, gy, gx + wE * 0.26f, gy + hE * 0.14f, wE * 0.07f, wE * 0.07f, fill)
                c.drawCircle(gx + wE * 0.38f, gy + hE * 0.20f, wE * 0.04f, fill)
                c.restore()
            }
        }
        if (arcA > 0.02f) drawArcEye(c, ex, ey, wE, hFull, col, arcA)
        if (heartA > 0.02f) drawHeart(c, ex, ey, wE, hFull, col, heartA, now)
        if (spiralA > 0.02f) drawSpiral(c, ex, ey, wE, col, spiralA, now, left)
    }

    private fun drawArcEye(c: Canvas, ex: Float, ey: Float, wE: Float, hFull: Float, col: Int, a: Float) {
        val w2 = wE * 0.6f
        shape.reset()
        shape.moveTo(ex - w2, ey + hFull * 0.16f); shape.quadTo(ex, ey - hFull * 0.66f, ex + w2, ey + hFull * 0.16f)
        glow.color = alpha(col, 0.10f * a); glow.strokeWidth = wE * 0.62f; c.drawPath(shape, glow)
        glow.color = alpha(col, 0.18f * a); glow.strokeWidth = wE * 0.45f; c.drawPath(shape, glow)
        line.color = alpha(col, a); line.strokeWidth = wE * 0.27f; c.drawPath(shape, line)
    }

    private fun drawHeart(c: Canvas, ex: Float, ey: Float, wE: Float, hFull: Float, col: Int, a: Float, now: Long) {
        val beat = 1f + 0.09f * sin(now * 0.013).toFloat() + 0.04f * sin(now * 0.026).toFloat()
        val s = min(wE, hFull) * 0.62f * beat
        shape.reset()
        shape.moveTo(ex, ey + s * 0.62f)
        shape.cubicTo(ex - s * 1.15f, ey - s * 0.05f, ex - s * 0.62f, ey - s * 0.85f, ex, ey - s * 0.28f)
        shape.cubicTo(ex + s * 0.62f, ey - s * 0.85f, ex + s * 1.15f, ey - s * 0.05f, ex, ey + s * 0.62f)
        shape.close()
        glow.color = alpha(col, 0.2f * a); glow.strokeWidth = s * 0.5f; c.drawPath(shape, glow)
        fill.color = alpha(col, a); c.drawPath(shape, fill)
    }

    private fun drawSpiral(c: Canvas, ex: Float, ey: Float, wE: Float, col: Int, a: Float, now: Long, left: Boolean) {
        val r = wE * 0.5f; val rot = now * 0.007f * (if (left) 1f else -1f)
        shape.reset()
        val steps = 64
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val ang = t * 4.2f * PI.toFloat() + rot
            val rr = t * r
            val x = ex + cos(ang) * rr; val y = ey + sin(ang) * rr
            if (i == 0) shape.moveTo(x, y) else shape.lineTo(x, y)
        }
        glow.color = alpha(col, 0.18f * a); glow.strokeWidth = wE * 0.24f; c.drawPath(shape, glow)
        line.color = alpha(col, a); line.strokeWidth = wE * 0.09f; c.drawPath(shape, line)
    }

    fun drawMouth(c: Canvas, f: Face, ew: Float, eh: Float, col: Int, talkingNow: Boolean, talkEnv: Float) {
        var open = f.mouthOpen
        if (talkingNow) open = max(open, (0.12f + 0.55f * talkEnv))
        val y = eh * 0.5f + ew * 0.62f
        val hw = ew * (0.15f + f.mouthW * 1.0f)
        val k = f.mouthCurve * ew * 0.28f
        val cornerY = y - k * 0.5f
        mouth.reset()
        if (open < 0.04f) {
            mouth.moveTo(-hw, cornerY); mouth.quadTo(0f, y + k * 0.9f, hw, cornerY)
            line.color = col; line.strokeWidth = ew * 0.075f; c.drawPath(mouth, line)
        } else {
            val depth = open * ew * 0.75f
            mouth.moveTo(-hw, cornerY); mouth.quadTo(0f, cornerY + k * 0.3f, hw, cornerY)
            mouth.quadTo(0f, cornerY + depth * 2f + max(k, 0f), -hw, cornerY); mouth.close()
            fill.color = alpha(col, 0.92f); c.drawPath(mouth, fill)
        }
    }

    private fun drawStar(c: Canvas, x: Float, y: Float, r: Float) {
        star.reset()
        star.moveTo(x, y - r); star.quadTo(x, y, x + r, y); star.quadTo(x, y, x, y + r)
        star.quadTo(x, y, x - r, y); star.quadTo(x, y, x, y - r); star.close()
        c.drawPath(star, fill)
    }

    fun drawExtras(c: Canvas, palette: Palette, f: Face, ew: Float, eh: Float, col: Int, now: Long) {
        if (f.blush > 0.02f) {
            fill.color = alpha(0xFFFF6FA8.toInt(), 0.34f * f.blush)
            c.drawOval(-ew * 1.50f, eh * 0.56f, -ew * 0.74f, eh * 0.56f + ew * 0.22f, fill)
            c.drawOval(ew * 0.74f, eh * 0.56f, ew * 1.50f, eh * 0.56f + ew * 0.22f, fill)
        }
        if (f.tear > 0.02f) {
            val p = (now % 1900) / 1900f
            fill.color = alpha(0xFF8FD8FF.toInt(), 0.9f * f.tear * (1f - p * 0.6f))
            c.drawCircle(-ew * 1.12f - ew * 0.25f, eh * 0.45f + p * ew * 1.2f, ew * 0.075f, fill)
        }
        if (f.sparkle > 0.02f) {
            fill.color = alpha(0xFFFFF2A8.toInt(), f.sparkle)
            val s = 0.6f + 0.4f * sin(now * 0.008).toFloat()
            drawStar(c, -ew * 2.25f, -eh * 0.55f, ew * 0.2f * s)
            drawStar(c, ew * 2.3f, -eh * 0.3f, ew * 0.16f * (1.2f - s * 0.5f))
            drawStar(c, ew * 2.0f, eh * 0.5f, ew * 0.12f * s)
            drawStar(c, -ew * 2.1f, eh * 0.4f, ew * 0.13f * (1.2f - s * 0.5f))
        }
        if (f.zzz > 0.02f) {
            text.color = alpha(palette.accent, 0.9f * f.zzz)
            for (i in 0..2) {
                val p = ((now / 2200f) + i / 3f) % 1f
                text.textSize = ew * (0.22f + 0.1f * i)
                text.alpha = (sin(p * PI).toFloat() * 255 * f.zzz).toInt().coerceIn(0, 255)
                c.drawText("z", ew * 2.0f + p * ew * 0.5f, -eh * 0.25f - p * eh * 0.9f, text)
            }
        }
        if (f.sweat > 0.02f) {
            fill.color = alpha(0xFF8FD8FF.toInt(), 0.9f * f.sweat)
            val wob = sin(now * 0.004).toFloat() * ew * 0.03f
            c.drawCircle(-ew * 2.1f + wob, -eh * 0.35f, ew * 0.08f, fill)
            c.drawCircle(-ew * 2.1f + wob, -eh * 0.35f - ew * 0.14f, ew * 0.04f, fill)
        }
        if (f.qmark > 0.02f) {
            text.color = alpha(col, f.qmark); text.alpha = (f.qmark * 255).toInt(); text.textSize = ew * 0.95f
            c.save(); c.rotate(sin(now * 0.004).toFloat() * 8f, ew * 2.1f, -eh * 0.55f)
            c.drawText("?", ew * 2.1f, -eh * 0.45f, text); c.restore()
        }
        if (f.vein > 0.02f) {
            line.color = alpha(0xFFFF4D5E.toInt(), f.vein); line.strokeWidth = ew * 0.05f
            val p = 1f + 0.12f * sin(now * 0.02).toFloat()
            val x = ew * 2.1f; val y = -eh * 0.62f; val r = ew * 0.16f * p
            c.drawLine(x - r, y - r * 0.3f, x + r * 0.2f, y - r * 0.3f, line)
            c.drawLine(x - r * 0.3f, y - r, x - r * 0.3f, y + r * 0.2f, line)
            c.drawLine(x + r * 0.3f, y + r * 0.3f, x + r, y + r * 0.3f, line)
            c.drawLine(x + r * 0.3f, y + r * 0.3f, x + r * 0.3f, y + r, line)
        }
        if (f.dots > 0.02f) {
            for (i in 0..2) {
                val on = ((now / 380) % 4).toInt() > i
                fill.color = alpha(col, f.dots * (if (on) 1f else 0.25f))
                c.drawCircle(ew * 1.8f + i * ew * 0.3f, -eh * 0.72f, ew * 0.07f, fill)
            }
        }
    }

    fun drawStatusCue(c: Canvas, st: FaceState?, w: Float, h: Float) {
        val s = st ?: return
        val y = h * 0.055f
        val r = max(4f, min(w, h) * 0.008f)
        if (s.cameraActive) {
            fill.color = alpha(0xFF4DDC8A.toInt(), 0.72f)
            c.drawCircle(w * 0.5f - r * 3.5f, y, r, fill)
        }
        val linkCol = when (s.backendMode) {
            BackendMode.PC_HYBRID -> 0xFF53F0D2.toInt()
            BackendMode.ESP32_BRIDGE -> 0xFFFFD166.toInt()
            BackendMode.LOCAL_TABLET -> 0xFF8A8AA0.toInt()
        }
        fill.color = alpha(linkCol, 0.72f)
        c.drawCircle(w * 0.5f + (if (s.cameraActive) r * 1.5f else 0f), y, r, fill)
    }
}
