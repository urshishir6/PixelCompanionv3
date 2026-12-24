package com.pixel.companion

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.CalendarContract
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.math.max
import kotlin.math.min

class PixelAdminReceiver : DeviceAdminReceiver()

/**
 * Tablet control through supported Android APIs only. Every action is an entry in an
 * allowlisted registry; the language model can only pick an action name and a value.
 * There is no shell access anywhere in this app.
 */
open class Device(private val ctx: Context, private val prefs: Prefs) {
    data class Result(val ok: Boolean, val message: String)

    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    /** Set by the UI so brightness changes apply to the visible window immediately. */
    @Volatile var onBrightnessChanged: (() -> Unit)? = null

    private val known = mapOf(
        "youtube" to "com.google.android.youtube", "chrome" to "com.android.chrome", "spotify" to "com.spotify.music",
        "gmail" to "com.google.android.gm", "maps" to "com.google.android.apps.maps", "google maps" to "com.google.android.apps.maps",
        "netflix" to "com.netflix.mediaclient", "play store" to "com.android.vending", "google play" to "com.android.vending",
        "camera" to "com.android.camera", "photos" to "com.google.android.apps.photos", "calendar" to "com.google.android.calendar",
        "clock" to "com.google.android.deskclock", "youtube music" to "com.google.android.apps.youtube.music",
        "firefox" to "org.mozilla.firefox"
    )

    /** The complete list of things the AI is allowed to ask for. */
    val actions: List<String> get() = registry.keys.toList()

    private val registry: Map<String, (String?) -> Result> = mapOf(
        "volume_up" to { _ -> stepVolume(+1) },
        "volume_down" to { _ -> stepVolume(-1) },
        "volume_set" to { v -> setVolumePercent(v?.filter { it.isDigit() }?.toIntOrNull()) },
        "mute" to { _ -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI); Result(true, "Muted.") },
        "unmute" to { _ -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI); Result(true, "Sound is back on.") },
        "brightness_up" to { _ -> stepBrightness(+20) },
        "brightness_down" to { _ -> stepBrightness(-20) },
        "brightness_set" to { v -> setBrightness(v?.filter { it.isDigit() }?.toIntOrNull()) },
        "open_app" to { v -> openApp(v ?: "") },
        "go_home" to { _ -> goHome() },
        "lock_screen" to { _ -> lockScreen() },
        "media_play" to { _ -> media(KeyEvent.KEYCODE_MEDIA_PLAY, "Playing.") },
        "media_pause" to { _ -> media(KeyEvent.KEYCODE_MEDIA_PAUSE, "Paused.") },
        "media_next" to { _ -> media(KeyEvent.KEYCODE_MEDIA_NEXT, "Next track.") },
        "media_previous" to { _ -> media(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous track.") },
        "media_stop" to { _ -> media(KeyEvent.KEYCODE_MEDIA_STOP, "Stopped.") }
    )

    open fun perform(action: String, value: String? = null): Result {
        val fn = registry[action.trim().lowercase()] ?: return Result(false, "Unknown action '$action'. Allowed: ${actions.joinToString()}")
        return try { fn(value) } catch (e: SecurityException) { Result(false, "Android blocked that (${e.javaClass.simpleName}).") }
        catch (e: Exception) { Result(false, "That didn't work: ${e.javaClass.simpleName}.") }
    }

    // ---- volume ----
    private fun pct(): Int { val m = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC); return if (m == 0) 0 else audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / m }
    private fun stepVolume(dir: Int): Result {
        val maxV = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val step = max(1, Math.round(maxV / 8f))
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val target = (cur + dir * step).coerceIn(0, maxV)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        return Result(true, if (target == cur) (if (dir > 0) "Already at maximum volume." else "Already at the lowest volume.") else "Volume ${if (dir > 0) "up" else "down"}, now ${pct()} percent.")
    }
    private fun setVolumePercent(p: Int?): Result {
        if (p == null) return Result(false, "I need a number between 0 and 100.")
        val maxV = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(maxV * p.coerceIn(0, 100) / 100f), AudioManager.FLAG_SHOW_UI)
        return Result(true, "Volume set to ${pct()} percent.")
    }

    // ---- brightness (app window always; system setting too if the user granted WRITE_SETTINGS) ----
    private fun currentBrightness(): Int {
        if (prefs.brightness > 0) return prefs.brightness
        return try { Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS) * 100 / 255 } catch (e: Exception) { 60 }
    }
    private fun stepBrightness(delta: Int) = setBrightness(currentBrightness() + delta)
    private fun setBrightness(p: Int?): Result {
        if (p == null) return Result(false, "I need a number between 1 and 100.")
        val v = p.coerceIn(1, 100)
        prefs.brightness = v
        var systemWide = false
        if (Settings.System.canWrite(ctx)) {
            try {
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, max(1, v * 255 / 100))
                systemWide = true
            } catch (_: Exception) {}
        }
        onBrightnessChanged?.invoke()
        return Result(true, "Brightness at $v percent" + if (systemWide) "." else " while I'm on screen.")
    }

    // ---- apps ----
    open fun openApp(name: String): Result {
        val q = name.lowercase().trim().removePrefix("the ").removeSuffix(" app").trim()
        if (q.isEmpty()) return Result(false, "Which app?")
        if (q == "settings" || q == "system settings") return launch(Intent(Settings.ACTION_SETTINGS), "Settings")
        val pm = ctx.packageManager
        known[q]?.let { pkg -> pm.getLaunchIntentForPackage(pkg)?.let { return launch(it, name) } }
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it to it.loadLabel(pm).toString().lowercase() }
        val hit = apps.firstOrNull { it.second == q } ?: apps.firstOrNull { it.second.startsWith(q) } ?: apps.firstOrNull { it.second.contains(q) }
            ?: return Result(false, "I couldn't find an app called $name on this tablet.")
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(hit.first.activityInfo.packageName, hit.first.activityInfo.name)
        return launch(i, hit.second)
    }

    private fun launch(i: Intent, label: String): Result {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(i); Result(true, "Opening $label.") }
        catch (e: Exception) { Result(false, "Android wouldn't let me open $label from here.") }
    }

    fun goHome(): Result = launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), "the home screen")

    // ---- lock screen needs device-admin (Android has no other sanctioned way) ----
    private fun lockScreen(): Result {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(ctx, PixelAdminReceiver::class.java)
        if (dpm.isAdminActive(admin)) { dpm.lockNow(); return Result(true, "Locking the screen.") }
        requestAdmin()
        return Result(false, "I need device-admin permission to lock the screen. I've opened the permission screen for you.")
    }
    fun isAdmin(): Boolean = (ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(ComponentName(ctx, PixelAdminReceiver::class.java))
    fun requestAdmin() {
        try {
            ctx.startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, ComponentName(ctx, PixelAdminReceiver::class.java))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Pixel only uses this to lock the screen when you ask. It cannot wipe or change anything.")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }

    // ---- media keys go to whichever media session is active (Spotify, YouTube Music, ...) ----
    private fun media(code: Int, msg: String): Result {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return Result(true, msg)
    }
    fun isMusicActive() = audio.isMusicActive

    // ---- calendar (read only; needs READ_CALENDAR) ----
    fun calendarEvents(daysAhead: Int): String {
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return "Calendar permission has not been granted. Ask the user to enable it in Pixel settings."
        val now = System.currentTimeMillis()
        val end = now + min(max(daysAhead, 1), 14) * 86_400_000L
        val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(b, now); ContentUris.appendId(b, end)
        val out = JSONArray()
        ctx.contentResolver.query(b.build(), arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION), null, null, "begin ASC")?.use { c ->
            val f = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            while (c.moveToNext() && out.length() < 12) out.put(JSONObject().put("title", c.getString(0) ?: "(no title)")
                .put("start", f.format(Date(c.getLong(1)))).put("all_day", c.getInt(2) == 1).put("location", c.getString(3) ?: ""))
        }
        return if (out.length() == 0) "No events in the next $daysAhead day(s)." else out.toString()
    }
}
