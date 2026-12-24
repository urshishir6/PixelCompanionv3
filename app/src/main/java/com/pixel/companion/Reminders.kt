package com.pixel.companion

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.Calendar

const val ACTION_REMINDER = "com.pixel.companion.REMINDER"
const val ACTION_BRIEFING = "com.pixel.companion.BRIEFING"

/**
 * Reminders, timers and alarms. They use AlarmManager.setAlarmClock(), the one scheduling call that
 * Android exempts from Doze and battery restrictions and that needs no special permission. The
 * trade-off is a small alarm icon in the status bar while something is pending.
 * Pending items are re-armed after reboot by [BootReceiver].
 */
open class Reminders(private val ctx: Context, private val db: Db, private val prefs: Prefs) {
    private val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun pi(id: Long): PendingIntent = PendingIntent.getBroadcast(ctx, (id % 900_000).toInt() + 1,
        Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_REMINDER).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    open fun add(text: String, at: Long, kind: String): Long {
        val id = db.addReminder(text, at, kind)
        arm(id, at)
        return id
    }

    private fun arm(id: Long, at: Long) {
        am.setAlarmClock(AlarmManager.AlarmClockInfo(at, Notif.openAppIntent(ctx)), pi(id))
    }

    fun cancel(id: Long) { am.cancel(pi(id)); db.deleteReminder(id) }

    open fun cancelKind(kind: String): Int {
        val l = db.pendingReminders().filter { it.kind == kind }
        l.forEach { cancel(it.id) }
        return l.size
    }

    fun rescheduleAll() {
        val now = System.currentTimeMillis()
        for (r in db.pendingReminders()) {
            if (r.at > now + 1000) arm(r.id, r.at)
            else {
                db.markReminderDone(r.id)
                if (now - r.at < 6 * 3_600_000L) Notif.post(ctx, (r.id % 100000).toInt() + 5000, Notif.CH_REMIND, "Missed while the tablet was off", r.text)
            }
        }
        scheduleBriefing()
    }

    // ---- daily briefing (inexact is fine: it may start a few minutes late in Doze) ----
    private fun briefingPi(): PendingIntent = PendingIntent.getBroadcast(ctx, 999_999,
        Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_BRIEFING), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun scheduleBriefing() {
        am.cancel(briefingPi())
        if (!prefs.briefingEnabled) return
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, prefs.briefingHour); set(Calendar.MINUTE, prefs.briefingMinute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 30_000) add(Calendar.DAY_OF_YEAR, 1)
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.timeInMillis, briefingPi())
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as PixelApp
        val core = app.core
        when (intent.action) {
            ACTION_REMINDER -> {
                val r = core.db.reminder(intent.getLongExtra("id", -1)) ?: return
                if (r.done) return
                core.db.markReminderDone(r.id)
                val title = when (r.kind) { "timer" -> "Timer done"; "alarm" -> "Alarm"; else -> "Reminder" }
                Notif.ensureChannels(context)
                Notif.post(context, (r.id % 100000).toInt() + 5000, if (r.kind == "alarm") Notif.CH_ALARM else Notif.CH_REMIND, title, r.text)
                core.onReminderFired(r)
            }
            ACTION_BRIEFING -> {
                core.reminders.scheduleBriefing()   // arm tomorrow's
                core.onBriefingAlarm()
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Re-arm alarms. We do NOT start the microphone service here: Android 14+ forbids starting a
        // microphone foreground service from boot, so open Pixel once after a reboot to resume the wake word.
        (context.applicationContext as PixelApp).core.reminders.rescheduleAll()
    }
}
