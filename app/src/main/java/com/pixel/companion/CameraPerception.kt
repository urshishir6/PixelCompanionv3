package com.pixel.companion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** Concise frame-derived perception snapshot fed into [PixelCore]. */
data class PerceptionEvent(
    val userPresent: Boolean,
    val motionScore: Float,      // 0..1
    val luminance: Float,        // 0..1 (0 = dark, 1 = bright)
    val lowLight: Boolean,
    val centerX: Float,          // -1..1 horizontal bias of motion/presence
    val centerY: Float,          // -1..1 vertical bias of motion/presence
    val ts: Long = System.currentTimeMillis()
)

/**
 * Lightweight, privacy-first Camera2 perception pipeline ("Sees Me").
 * - Defaults explicitly to the front-facing camera ([CameraCharacteristics.LENS_FACING_FRONT]),
 *   configurable via [Prefs.cameraLens] ("front" or "back") with automatic fallback.
 * - Runs completely on-tablet on a background HandlerThread using tiny YUV_420_888 luma frames.
 * - Never records video or uploads frames unless the user explicitly asks "what do you see?" or plays RPS.
 */
class CameraPerception(
    private val ctx: Context,
    private val prefs: Prefs,
    private val onEvent: (PerceptionEvent) -> Unit
) {
    @Volatile var active = false; private set
    @Volatile var activeLensLabel: String = "none"; private set
    @Volatile var statusText: String = "Off"; private set
    @Volatile var lastEvent: PerceptionEvent? = null; private set
    @Volatile private var lastLumaGrid: ByteArray? = null
    @Volatile private var lastProcessMs = 0L
    @Volatile private var awaySinceMs = 0L
    @Volatile private var openedLens: String = ""

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var effectiveFps = 2

    fun hasPermission(): Boolean =
        ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun updateBudget(budget: ThermalBudget) {
        effectiveFps = budget.maxVisionFps.coerceIn(0, prefs.cameraFpsCap.coerceIn(0, 5))
        if (effectiveFps == 0 && active) {
            stop()
            statusText = "Paused (thermal/FPS budget)"
        }
    }

    private fun pickCameraId(mgr: CameraManager): Pair<String, String>? {
        val wantBack = prefs.cameraLens.equals("back", ignoreCase = true)
        val primaryFacing = if (wantBack) CameraCharacteristics.LENS_FACING_BACK else CameraCharacteristics.LENS_FACING_FRONT
        val fallbackFacing = if (wantBack) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val primary = mgr.cameraIdList.firstOrNull { id ->
            try { mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == primaryFacing } catch (_: Exception) { false }
        }
        if (primary != null) return primary to (if (wantBack) "Back" else "Front")
        val fallback = mgr.cameraIdList.firstOrNull { id ->
            try { mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == fallbackFacing } catch (_: Exception) { false }
        }
        if (fallback != null) return fallback to (if (wantBack) "Front (fallback)" else "Back (fallback)")
        return mgr.cameraIdList.firstOrNull()?.let { it to "Default" }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start(budget: ThermalBudget = ThermalBudget()) {
        if (!prefs.cameraEnabled) { stop(); statusText = "Off"; return }
        if (!hasPermission()) { stop(); statusText = "Permission needed"; return }
        effectiveFps = budget.maxVisionFps.coerceIn(0, prefs.cameraFpsCap.coerceIn(0, 5))
        if (effectiveFps == 0) { stop(); statusText = "Paused (0 fps)"; return }
        if (active && openedLens.equals(prefs.cameraLens, ignoreCase = true)) return
        if (active) stop()

        try {
            val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val picked = pickCameraId(mgr)
            if (picked == null) {
                statusText = "No camera found"
                return
            }
            val (camId, lensLabel) = picked
            openedLens = prefs.cameraLens
            activeLensLabel = lensLabel
            statusText = "Starting $lensLabel camera..."

            val ht = HandlerThread("pixel-camera").also { it.start() }
            thread = ht
            val h = Handler(ht.looper)
            handler = h

            val r = ImageReader.newInstance(160, 120, ImageFormat.YUV_420_888, 2)
            reader = r
            r.setOnImageAvailableListener({ ir ->
                val img = try { ir.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    val minGap = if (effectiveFps > 0) (1000L / effectiveFps) else 1000L
                    if (now - lastProcessMs < minGap) return@setOnImageAvailableListener
                    lastProcessMs = now
                    val ev = analyzeLuma(img.planes[0].buffer, img.width, img.height, img.planes[0].rowStride)
                    lastEvent = ev
                    if (ev.userPresent) awaySinceMs = 0L
                    else if (awaySinceMs == 0L) awaySinceMs = now
                    onEvent(ev)
                } finally {
                    try { img.close() } catch (_: Exception) {}
                }
            }, h)

            mgr.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(dev: CameraDevice) {
                    camera = dev
                    try {
                        val surface = r.surface
                        @Suppress("DEPRECATION")
                        dev.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                session = s
                                try {
                                    val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(surface)
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    }
                                    s.setRepeatingRequest(req.build(), null, h)
                                    active = true
                                    statusText = "Active ($lensLabel, $effectiveFps fps)"
                                } catch (e: Exception) {
                                    statusText = "Stream error: ${e.message ?: "unknown"}"
                                    stop()
                                }
                            }
                            override fun onConfigureFailed(s: CameraCaptureSession) {
                                statusText = "Configure failed"
                                stop()
                            }
                        }, h)
                    } catch (e: Exception) {
                        statusText = "Session error: ${e.message ?: "unknown"}"
                        stop()
                    }
                }
                override fun onDisconnected(dev: CameraDevice) {
                    statusText = "Disconnected"
                    stop()
                }
                override fun onError(dev: CameraDevice, error: Int) {
                    statusText = "Camera error ($error)"
                    stop()
                }
            }, h)
        } catch (e: Exception) {
            statusText = "Unavailable: ${e.message ?: e.javaClass.simpleName}"
            stop()
        }
    }

    @Synchronized
    fun stop() {
        active = false
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        try { reader?.close() } catch (_: Exception) {}
        reader = null
        try { thread?.quitSafely() } catch (_: Exception) {}
        thread = null
        handler = null
        if (!prefs.cameraEnabled) {
            activeLensLabel = "none"
            statusText = "Off"
        }
    }

    /** Computes ambient brightness, coarse frame-diff motion, and presence centroid from the Y plane. */
    private fun analyzeLuma(buf: java.nio.ByteBuffer, w: Int, h: Int, rowStride: Int): PerceptionEvent {
        val gridW = 16
        val gridH = 12
        val grid = ByteArray(gridW * gridH)
        var sumLuma = 0L
        val stepX = (w / gridW).coerceAtLeast(1)
        val stepY = (h / gridH).coerceAtLeast(1)
        val size = buf.remaining()

        for (gy in 0 until gridH) {
            for (gx in 0 until gridW) {
                val idx = gy * stepY * rowStride + gx * stepX
                val v = if (idx in 0 until size) (buf.get(idx).toInt() and 0xFF) else 128
                grid[gy * gridW + gx] = v.toByte()
                sumLuma += v
            }
        }
        val meanLuma = (sumLuma.toFloat() / (grid.size * 255f)).coerceIn(0f, 1f)
        val prev = lastLumaGrid
        lastLumaGrid = grid

        var diffSum = 0L
        var wx = 0f
        var wy = 0f
        var wTotal = 0f
        if (prev != null && prev.size == grid.size) {
            for (gy in 0 until gridH) {
                for (gx in 0 until gridW) {
                    val i = gy * gridW + gx
                    val d = abs((grid[i].toInt() and 0xFF) - (prev[i].toInt() and 0xFF))
                    diffSum += d
                    if (d > 14) {
                        val nx = (gx.toFloat() / (gridW - 1)) * 2f - 1f
                        val ny = (gy.toFloat() / (gridH - 1)) * 2f - 1f
                        wx += nx * d
                        wy += ny * d
                        wTotal += d
                    }
                }
            }
        }
        val motion = (diffSum.toFloat() / (grid.size * 48f)).coerceIn(0f, 1f)
        val present = motion > 0.08f || meanLuma > 0.14f
        val cx = if (wTotal > 0f) (wx / wTotal).coerceIn(-1f, 1f) else 0f
        val cy = if (wTotal > 0f) (wy / wTotal).coerceIn(-1f, 1f) else 0f

        return PerceptionEvent(
            userPresent = present,
            motionScore = motion,
            luminance = meanLuma,
            lowLight = meanLuma < 0.18f,
            centerX = cx,
            centerY = cy
        )
    }

    /** Copy of the latest 16x12 luma grid for offline gesture estimation (RPS). */
    fun lastLumaGridCopy(): ByteArray? = lastLumaGrid?.copyOf()

    /** Creates a tiny base64 JPEG from the last luma grid for optional PC /vision fallback when full frame isn't cached. */
    fun lastPreviewBase64(): String? {
        val g = lastLumaGrid ?: return null
        return try {
            val bmp = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
            for (y in 0 until 12) for (x in 0 until 16) {
                val l = g[y * 16 + x].toInt() and 0xFF
                val argb = (0xFF shl 24) or (l shl 16) or (l shl 8) or l
                bmp.setPixel(x, y, argb)
            }
            val scaled = Bitmap.createScaledBitmap(bmp, 160, 120, true)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
            bmp.recycle(); scaled.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) { null }
    }
}
