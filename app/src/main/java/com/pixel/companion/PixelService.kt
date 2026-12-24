package com.pixel.companion

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Foreground service keeping wake word and (when enabled & permitted) front-camera perception alive
 * in the background. Uses `microphone|camera` foreground service types on Android 11+.
 */
class PixelService : Service() {
    private lateinit var core: PixelCore
    private var wl: PowerManager.WakeLock? = null
    private val listener = object : PixelCore.UiListener {
        override fun onMuteChanged(muted: Boolean) { refresh() }
        override fun onWakeStatus(active: Boolean, detail: String) { refresh() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        core = (application as PixelApp).core
        Notif.ensureChannels(this)
        try {
            val n = build()
            if (Build.VERSION.SDK_INT >= 30) {
                var types = 0
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (core.prefs.cameraEnabled && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }
                if (types != 0) startForeground(Notif.ID_SERVICE, n, types)
                else startForeground(Notif.ID_SERVICE, n)
            } else {
                startForeground(Notif.ID_SERVICE, n)
            }
        } catch (e: Exception) {
            // Android refused (no mic permission yet, or started from the background). Run without the service.
            stopSelf(); return
        }
        core.listeners.add(listener)
        core.start()
        if (core.prefs.cameraEnabled && core.camera.hasPermission()) {
            core.camera.start(core.lastBudget)
        }
        if (core.prefs.keepCpuAwake) {
            wl = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pixel:wake").apply { setReferenceCounted(false); acquire() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_MUTE -> core.setMuted(!core.prefs.micMuted)
            ACTION_QUIT -> { core.stop(); stopSelf() }
        }
        return START_STICKY
    }

    private fun build(): Notification {
        val muted = core.prefs.micMuted
        val text = when {
            muted -> "Microphone muted"
            core.wakeActive -> "Listening for \u201CHey Pixel\u201D (audio stays on this tablet)"
            else -> core.wakeDetail.ifBlank { "Ready. Tap the mic to talk." }
        }
        fun action(a: String, title: String, code: Int) = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_lock_silent_mode), title,
            PendingIntent.getService(this, code, Intent(this, PixelService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)).build()
        return Notif.builder(this, Notif.CH_SERVICE).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Pixel").setContentText(text).setOngoing(true).setContentIntent(Notif.openAppIntent(this))
            .addAction(action(ACTION_TOGGLE_MUTE, if (muted) "Unmute mic" else "Mute mic", 1))
            .addAction(action(ACTION_QUIT, "Quit", 2)).build()
    }

    private fun refresh() {
        try { (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager).notify(Notif.ID_SERVICE, build()) } catch (_: Exception) {}
    }

    override fun onDestroy() {
        core.listeners.remove(listener)
        core.stopWake()
        core.camera.stop()
        try { wl?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        const val ACTION_TOGGLE_MUTE = "com.pixel.companion.MUTE"
        const val ACTION_QUIT = "com.pixel.companion.QUIT"
    }
}
