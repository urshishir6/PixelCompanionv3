package com.pixel.companion

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import java.io.File
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * All settings. Ordinary settings live in SharedPreferences; the PC pairing code lives in
 * EncryptedSharedPreferences whose master key is held by the Android Keystore.
 * Keys are never written to logs.
 */
class Prefs(ctx: Context) {
    private val app = ctx.applicationContext
    val sp: SharedPreferences = app.getSharedPreferences("pixel_settings", Context.MODE_PRIVATE)

    private var secure: SharedPreferences? = null
    private val memSecrets = HashMap<String, String>()
    @Volatile var secureStorageProblem: String? = null

    private fun secrets(): SharedPreferences? {
        secure?.let { return it }
        synchronized(this) {
            secure?.let { return it }
            fun create(): SharedPreferences = EncryptedSharedPreferences.create(
                "pixel_secrets", MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC), app,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            secure = try {
                create()
            } catch (e: Exception) {
                // A corrupted keystore entry is a known failure mode on some old tablets: reset once.
                try {
                    File(app.applicationInfo.dataDir, "shared_prefs/pixel_secrets.xml").delete()
                    create()
                } catch (e2: Exception) {
                    secureStorageProblem = "Secure storage unavailable (${e2.javaClass.simpleName}); keys are kept in memory only."
                    null
                }
            }
            return secure
        }
    }

    private fun secret(k: String): String = secrets()?.getString(k, "") ?: memSecrets[k] ?: ""
    private fun putSecret(k: String, v: String) {
        val s = secrets()
        if (s != null) s.edit().putString(k, v.trim()).apply() else memSecrets[k] = v.trim()
    }

    private fun str(k: String, d: String) = object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getString(k, d) ?: d
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) { sp.edit().putString(k, value).apply() }
    }
    private fun bool(k: String, d: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getBoolean(k, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) { sp.edit().putBoolean(k, value).apply() }
    }
    private fun int(k: String, d: Int) = object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getInt(k, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) { sp.edit().putInt(k, value).apply() }
    }
    private fun flt(k: String, d: Float) = object : ReadWriteProperty<Any?, Float> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getFloat(k, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Float) { sp.edit().putFloat(k, value).apply() }
    }

    // ---- Everything runs through your PC: AI (Ollama qwen3.5:4b), ears (faster-whisper), voice (edge-tts) ----
    var pcHost by str("pc_host", "")
    var pcPort by int("pc_port", 8765)
    var pcToken: String get() = secret("pc_token") ; set(v) = putSecret("pc_token", v)
    var pcTarget by str("pc_target", "pc")                     // pc | auto | tablet
    var pcModel by str("pc_model", "")                         // blank = automatic (PC default qwen3.5:4b)
    var pcVoice by str("pc_voice", "en-US-AvaMultilingualNeural")
    var pcEngine by str("pc_engine", "edge")                   // edge | kokoro
    var pcKokoroVoice by str("pc_kokoro_voice", "af_heart")
    var nsdDiscoveryEnabled by bool("nsd_discovery", true)
    fun pcConfigured() = pcHost.isNotBlank() && pcToken.isNotBlank()

    // ---- Voice ----
    var language by str("language", "en-US")
    var speechRate by flt("speech_rate", 1.0f)
    var followUp by bool("follow_up", true)
    var micDeviceId by int("mic_device", 0)

    // ---- Wake word / mic (Vosk: fully offline, no account, no key) ----
    var wakeEnabled by bool("wake_enabled", true)
    var wakePhrase by str("wake_phrase", "hey pixel")
    var strictWakeWord by bool("strict_wake_word", true)
    var micMuted by bool("mic_muted", false)

    // ---- Weather ----
    var city by str("city", "Seoul")
    var lat by flt("lat", 37.5665f)
    var lon by flt("lon", 126.9780f)
    var celsius by bool("celsius", true)
    var weatherCache by str("weather_cache", "")

    // ---- Memory / persona ----
    var memoryEnabled by bool("memory_enabled", true)
    var historyTurns by int("history_turns", 8)
    var userName by str("user_name", "")
    var personaNote by str("persona_note", "")

    // ---- Notifications / companion ----
    var briefingEnabled by bool("briefing_enabled", false)
    var briefingHour by int("briefing_hour", 8)
    var briefingMinute by int("briefing_minute", 0)
    var briefingNews by bool("briefing_news", true)
    var weatherAlerts by bool("weather_alerts", true)
    var proactive by bool("proactive", false)

    // ---- Display ----
    var showMouth by bool("show_mouth", false)
    var theme by str("theme", "dark")                          // dark | light | auto
    var brightness by int("brightness", -1)                    // -1 = system, else 1..100
    var animIntensity by flt("anim_intensity", 1.0f)
    var batterySaver by bool("battery_saver", false)
    var sleepMinutes by int("sleep_minutes", 5)
    var kiosk by bool("kiosk", false)
    var keepCpuAwake by bool("keep_cpu", true)
    var onboarded by bool("onboarded", false)

    // ---- On-tablet local LLM ----
    var localLlmEnabled by bool("local_llm_enabled", false)
    var localLlmUrl by str("local_llm_url", "http://127.0.0.1:8080")
    var localLlmModel by str("local_llm_model", "qwen2.5-1.5b-instruct-q4")
    var localContextTurns by int("local_context_turns", 4)

    // ---- Camera perception ("Sees Me") ----
    var cameraEnabled by bool("camera_enabled", false)
    var cameraLens by str("camera_lens", "front")              // front | back
    var cameraFpsCap by int("camera_fps_cap", 2)               // 0..5 fps
    var cameraPauseWhenAway by bool("camera_pause_away", true)

    // ---- ESP32 peripheral bridge (strictly optional, off by default) ----
    var esp32Enabled by bool("esp32_enabled", false)
    var esp32Transport by str("esp32_transport", "usb")        // usb | ble | tcp
    var esp32Host by str("esp32_host", "")
    var esp32Port by int("esp32_port", 8787)

    // ---- Nepali / multilingual & Lite HUD ----
    var preferNepaliFallback by bool("prefer_nepali_fallback", true)
    var liteHudMode by bool("lite_hud_mode", false)

    // ---- Emo-robot state sound system (v3) ----
    var soundFxEnabled by bool("sound_fx_enabled", true)
    var soundFxVolume by flt("sound_fx_volume", 0.82f)
    var emoAngst by flt("emo_angst", 0.55f)                    // 0.0..1.0 pitch-drop / LP sweep intensity
    var sfxVolWake by flt("sfx_vol_wake", 0.85f)
    var sfxVolThinking by flt("sfx_vol_thinking", 0.50f)
    var sfxVolHappy by flt("sfx_vol_happy", 0.90f)
    var sfxVolSad by flt("sfx_vol_sad", 0.85f)
    var sfxVolAlert by flt("sfx_vol_alert", 0.85f)
    var sfxVolSleep by flt("sfx_vol_sleep", 0.35f)
    var sfxMuteWake by bool("sfx_mute_wake", false)
    var sfxMuteThinking by bool("sfx_mute_thinking", false)
    var sfxMuteHappy by bool("sfx_mute_happy", false)
    var sfxMuteSad by bool("sfx_mute_sad", false)
    var sfxMuteAlert by bool("sfx_mute_alert", false)
    var sfxMuteSleep by bool("sfx_mute_sleep", false)
    var whisperAutoDetect by bool("whisper_auto_detect", true)

    fun wipeAll() { sp.edit().clear().apply(); secrets()?.edit()?.clear()?.apply(); memSecrets.clear() }

    companion object {
        const val DEFAULT_PC_OLLAMA_MODEL = "qwen3.5:4b"
    }
}
