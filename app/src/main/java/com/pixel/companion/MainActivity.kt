package com.pixel.companion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast

/** Full-screen "desk robot" screen: the face, clock, weather, status, and three small buttons. */
class MainActivity : Activity(), PixelCore.UiListener {
    private lateinit var core: PixelCore
    private lateinit var face: PixelFaceView
    private lateinit var clock: TextClock
    private lateinit var date: TextClock
    private lateinit var weatherHead: TextView
    private lateinit var weatherSub: TextView
    private lateinit var status: TextView
    private lateinit var dot: View
    private lateinit var heard: TextView
    private lateinit var said: TextView
    private lateinit var noticeView: TextView
    private lateinit var micBtn: ImageButton
    private lateinit var muteBtn: ImageButton
    private lateinit var gearBtn: ImageButton
    private lateinit var pcStatus: TextView
    private lateinit var hudBtn: TextView
    private lateinit var wordCard: LinearLayout
    private lateinit var wordKrView: TextView
    private lateinit var wordSubView: TextView
    private lateinit var overlayCard: LinearLayout
    private lateinit var overlayTitle: TextView
    private lateinit var overlaySub: TextView
    private lateinit var overlayDetail: TextView
    private lateinit var rpsBtnRow: LinearLayout
    private val hideOverlay = Runnable { overlayCard.visibility = View.GONE }
    private lateinit var root: FrameLayout
    private lateinit var shake: ShakeDetector
    private var lastWeather: WeatherData? = null
    private var weatherStale = false
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        core = (application as PixelApp).core
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        shake = ShakeDetector(this) { runOnUiThread { core.onShake() } }
        face.state = core
        face.listener = object : PixelFaceView.Listener {
            override fun onFaceTouch(region: PixelFaceView.Region) = core.onFaceTouch(region)
            override fun onTwoFingerHold() { core.onShake() }          // fallback for tablets without an accelerometer
        }
        core.device.onBrightnessChanged = { runOnUiThread { applyBrightness() } }
        askPermissions()
    }

    private fun buildUi() {
        root = FrameLayout(this)
        face = PixelFaceView(this)
        root.addView(face, FrameLayout.LayoutParams(-1, -1))

        // top-left: clock, date, weather
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(18), dp(24), 0) }
        clock = TextClock(this).apply { textSize = 40f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); format12Hour = "h:mm a"; format24Hour = "HH:mm" }
        date = TextClock(this).apply { textSize = 15f; format12Hour = "EEEE, MMM d"; format24Hour = "EEEE, MMM d" }
        weatherHead = TextView(this).apply { textSize = 18f; setPadding(0, dp(10), 0, 0); setOnClickListener { showForecast() } }
        weatherSub = TextView(this).apply { textSize = 12f; setOnClickListener { showForecast() } }
        col.addView(clock); col.addView(date); col.addView(weatherHead); col.addView(weatherSub)
        col.visibility = View.GONE   // Clean idle display: clock/weather/Korean word appear via flip-reveal overlay on demand
        root.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))

        // top-right: settings
        gearBtn = iconButton(android.R.drawable.ic_menu_preferences) { startActivity(Intent(this, SettingsActivity::class.java)) }
        root.addView(gearBtn, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(14), dp(14), 0) })

        pcStatus = TextView(this).apply { textSize = 12f; setPadding(0, 0, dp(18), 0); gravity = Gravity.END }
        root.addView(pcStatus, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(64), dp(14), 0) })

        hudBtn = TextView(this).apply {
            text = "Lite HUD"
            textSize = 11f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { startActivity(Intent(this@MainActivity, HudActivity::class.java)) }
        }
        root.addView(hudBtn, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(88), dp(14), 0) })

        // Compact Daily Korean Word card (top-left below weather, tap to speak, long-press to open MemoryActivity)
        wordCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { core.speakTodayKoreanWord() }
            setOnLongClickListener { startActivity(Intent(this@MainActivity, MemoryActivity::class.java)); true }
        }
        wordKrView = TextView(this).apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
        wordSubView = TextView(this).apply { textSize = 11f; maxLines = 2 }
        wordCard.addView(wordKrView); wordCard.addView(wordSubView)
        col.addView(wordCard, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })

        // notice banner (reminders, offline, errors)
        noticeView = TextView(this).apply { textSize = 14f; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        root.addView(noticeView, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(18) })

        // bottom: transcript + status + buttons
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), 0, dp(24), dp(18)) }
        heard = TextView(this).apply { textSize = 14f; gravity = Gravity.CENTER; maxLines = 2; alpha = 0.7f }
        said = TextView(this).apply { textSize = 16f; gravity = Gravity.CENTER; maxLines = 4 }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0) }
        dot = View(this)
        status = TextView(this).apply { textSize = 14f; setPadding(dp(8), 0, dp(16), 0) }
        micBtn = iconButton(android.R.drawable.ic_btn_speak_now) { onMicTap() }
        muteBtn = iconButton(android.R.drawable.ic_lock_silent_mode_off) { core.setMuted(!core.prefs.micMuted) }
        bar.addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)))
        bar.addView(status)
        bar.addView(micBtn, LinearLayout.LayoutParams(dp(52), dp(52)))
        bar.addView(muteBtn, LinearLayout.LayoutParams(dp(52), dp(52)))
        bottom.addView(heard); bottom.addView(said); bottom.addView(bar)
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        overlayCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(28), dp(22), dp(28), dp(22))
            setOnClickListener { ui.removeCallbacks(hideOverlay); visibility = View.GONE }
        }
        overlayTitle = TextView(this).apply { textSize = 44f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
        overlaySub = TextView(this).apply { textSize = 20f; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) }
        overlayDetail = TextView(this).apply { textSize = 16f; gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0) }
        rpsBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(14), 0, 0)
        }
        for ((label, move) in listOf("✊ Rock" to RpsMove.ROCK, "✋ Paper" to RpsMove.PAPER, "✌️ Scissors" to RpsMove.SCISSORS)) {
            val b = android.widget.Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { core.submitRpsMove(move) }
            }
            rpsBtnRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(6), 0, dp(6), 0) })
        }
        overlayCard.addView(overlayTitle); overlayCard.addView(overlaySub); overlayCard.addView(overlayDetail); overlayCard.addView(rpsBtnRow)
        root.addView(overlayCard, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { setMargins(dp(28), 0, dp(28), 0) })
        setContentView(root)
    }

    private fun iconButton(res: Int, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(res); setBackgroundColor(Color.TRANSPARENT); scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
        alpha = 0.8f; setOnClickListener { onClick() }
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }

    private fun onMicTap() {
        if (core.state == PixelCore.State.SLEEPING) core.onFaceTouch(PixelFaceView.Region.OTHER)
        core.startListening()
    }

    // ------------------------------------------------------------------ lifecycle
    override fun onResume() {
        super.onResume()
        core.listeners.add(this)
        applyTheme()
        applyBrightness()
        hideSystem()
        face.start()
        shake.start()
        core.start()
        startServiceIfAllowed()
        lastWeather = lastWeather ?: core.weather.last
        showWeather()
        onMuteChanged(core.prefs.micMuted)
        onState(core.state)
        showPc(core.pc.configured && core.pc.reachable)
        showKoreanWord(try { core.db.getOrCreateTodayKoreanWord() } catch (_: Exception) { null })
        core.pingPc()
        if (core.prefs.kiosk) try { startLockTask() } catch (_: Exception) {}
        if (!core.prefs.onboarded) onboard()
    }

    override fun onPause() {
        core.listeners.remove(this)
        face.stop(); shake.stop()
        core.onSettingsChanged()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) hideSystem() }

    @Suppress("DEPRECATION")
    private fun hideSystem() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (!core.prefs.kiosk) @Suppress("DEPRECATION") super.onBackPressed() }

    private fun applyTheme() {
        val p = Themes.resolve(core.prefs.theme)
        face.palette = p
        face.intensity = core.prefs.animIntensity
        face.batterySaver = core.prefs.batterySaver
        face.showMouth = core.prefs.showMouth
        root.setBackgroundColor(p.bg)
        for (t in listOf(clock, date, weatherHead, said)) t.setTextColor(p.text)
        for (t in listOf(weatherSub, heard, status, pcStatus)) t.setTextColor(p.sub)
        noticeView.setTextColor(p.text)
        noticeView.setBackgroundColor(p.panel)
        wordCard.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(p.panel)
            cornerRadius = dp(12).toFloat()
        }
        wordKrView.setTextColor(p.accent)
        wordSubView.setTextColor(p.sub)
        hudBtn.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(p.panel)
            cornerRadius = dp(99).toFloat()
        }
        hudBtn.setTextColor(p.sub)
        overlayCard.background = android.graphics.drawable.GradientDrawable().apply {
            setColor((p.panel and 0x00FFFFFF) or 0xE6000000.toInt())
            cornerRadius = dp(24).toFloat()
            setStroke(dp(2), p.accent)
        }
        overlayTitle.setTextColor(p.text)
        overlaySub.setTextColor(p.accent)
        overlayDetail.setTextColor(p.sub)
        for (b in listOf(micBtn, muteBtn, gearBtn)) b.setColorFilter(p.sub, PorterDuff.Mode.SRC_ATOP)
    }

    private fun applyBrightness() {
        val lp = window.attributes
        val b = core.prefs.brightness
        lp.screenBrightness = when {
            core.state == PixelCore.State.SLEEPING -> if (core.prefs.batterySaver) 0.03f else 0.06f
            b > 0 -> b / 100f
            else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        window.attributes = lp
    }

    // ------------------------------------------------------------------ permissions & service
    private fun askPermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.RECORD_AUDIO
        if (core.prefs.cameraEnabled && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startServiceIfAllowed(); core.startWake()
    }

    private fun startServiceIfAllowed() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        try {
            val i = Intent(this, PixelService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        } catch (_: Exception) {}
    }

    private fun onboard() {
        core.prefs.onboarded = true
        AlertDialog.Builder(this).setTitle("Hi, I'm Pixel!")
            .setMessage("To get started, run the Pixel server on your PC (folder pixel_pc), then open Settings (the gear) and pair with it. " +
                "Your PC provides my brain, my ears and my voice, all free. Then download the wake-word model so I can hear \"Hey Pixel\". " +
                "Until then you can tap the mic, and I can still do timers, reminders, volume and apps.")
            .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(this, SettingsActivity::class.java)) }
            .setNegativeButton("Later", null).show()
    }

    // ------------------------------------------------------------------ weather
    private fun showWeather() {
        val w = lastWeather
        if (w == null) { weatherHead.text = if (core.online) "Weather loading..." else "Weather offline"; weatherSub.text = ""; return }
        weatherHead.text = "${w.place}  ${w.headline()}"
        weatherSub.text = w.details() + if (weatherStale) "  (offline, last known)" else ""
    }

    private fun showForecast() {
        val w = lastWeather ?: return
        val lines = w.days.joinToString("\n") { "${WeatherService.dayName(it.date)}   ${WeatherService.describe(it.code)}   ${it.max}° / ${it.min}°   rain ${it.rain}%" }
        AlertDialog.Builder(this).setTitle("${w.place}: ${w.headline()}").setMessage("Feels like ${w.feels}${w.unit}\n${w.details()}\n\n$lines")
            .setPositiveButton("OK", null).show()
    }

    // ------------------------------------------------------------------ UiListener
    override fun onState(s: PixelCore.State) {
        applyBrightness()
        status.text = statusText()
        updateDot()
    }

    private fun statusText(): String = when {
        core.prefs.micMuted -> "Mic muted"
        core.state == PixelCore.State.LISTENING -> "Listening..."
        core.state == PixelCore.State.THINKING -> "Thinking..."
        core.state == PixelCore.State.SPEAKING -> "Speaking..."
        core.state == PixelCore.State.SLEEPING -> if (core.wakeActive) "Zzz... say \"Hey Pixel\" or tap" else "Zzz... tap to wake"
        core.wakeActive -> "Say \"Hey Pixel\""
        else -> core.wakeDetail.ifBlank { "Tap the mic to talk" }
    }

    private fun updateDot() {
        val c = when {
            core.prefs.micMuted -> 0xFFFF5566.toInt()
            core.state == PixelCore.State.LISTENING -> 0xFFFFD84D.toInt()
            core.wakeActive -> 0xFF4DDC8A.toInt()
            else -> 0xFF8A8AA0.toInt()
        }
        dot.background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(c) }
    }

    override fun onHeard(text: String) { heard.text = "You: $text"; said.text = ""; fadeTranscript() }
    override fun onSaid(text: String) { said.text = text; fadeTranscript() }
    private val clearText = Runnable { heard.text = ""; said.text = "" }
    private fun fadeTranscript() { ui.removeCallbacks(clearText); ui.postDelayed(clearText, 20_000) }

    private val hideNotice = Runnable { noticeView.visibility = View.GONE }
    override fun onNotice(text: String) {
        noticeView.text = text; noticeView.visibility = View.VISIBLE
        ui.removeCallbacks(hideNotice); ui.postDelayed(hideNotice, 6000)
    }

    override fun onWeather(w: WeatherData?, stale: Boolean) { lastWeather = w ?: lastWeather; weatherStale = stale; showWeather() }
    override fun onOnline(online: Boolean) { showWeather() }
    override fun onWakeStatus(active: Boolean, detail: String) { status.text = statusText(); updateDot() }
    override fun onMuteChanged(muted: Boolean) {
        muteBtn.setImageResource(if (muted) android.R.drawable.ic_lock_silent_mode else android.R.drawable.ic_lock_silent_mode_off)
        status.text = statusText(); updateDot()
    }
    private fun showPc(ok: Boolean) {
        val mode = core.backendMode.label
        val cam = if (core.cameraActive) " • CAM" else ""
        pcStatus.text = when {
            ok -> "$mode \u25CF ${core.pc.pcName.ifBlank { "PC" }}$cam"
            core.pc.configured -> "$mode \u25CB offline$cam"
            else -> "$mode$cam"
        }
    }
    override fun onPcStatus(connected: Boolean, name: String) { showPc(connected) }
    override fun onBackendMode(mode: BackendMode) { showPc(core.pc.reachable) }
    private fun showKoreanWord(w: DailyKoreanWord?) {
        if (w == null) { wordCard.visibility = View.GONE; return }
        wordCard.visibility = View.VISIBLE
        wordKrView.text = "${w.wordKr}  (${w.romanization})"
        wordSubView.text = w.meaningEnNe
    }
    override fun onKoreanWord(word: DailyKoreanWord) { showKoreanWord(word) }
    override fun onVoicePackStatus(status: String) { onNotice(status) }
    override fun onRpsTick(tickIndex: Int) { face.setRpsCountdown(tickIndex) }
    override fun onRpsResult(pixelMove: RpsMove, outcome: RpsOutcome) { face.setRpsReveal(pixelMove, outcome, 3500L) }
    override fun onOverlay(kind: String, title: String, subtitle: String, detail: String, glow: Boolean, durationMs: Long) {
        face.triggerFlipReveal()
        overlayTitle.text = title
        overlaySub.text = subtitle
        overlayDetail.text = detail
        rpsBtnRow.visibility = if (kind == "rps") View.VISIBLE else View.GONE
        if (glow) {
            overlayTitle.setShadowLayer(28f, 0f, 0f, 0xFFFFD166.toInt())
            overlayTitle.setTextColor(0xFFFFE27A.toInt())
        } else {
            overlayTitle.setShadowLayer(0f, 0f, 0f, 0)
            overlayTitle.setTextColor(Themes.resolve(core.prefs.theme).text)
        }
        overlayCard.visibility = View.VISIBLE
        ui.removeCallbacks(hideOverlay)
        ui.postDelayed(hideOverlay, durationMs)
    }
    override fun onNeedPermission() {
        Toast.makeText(this, "Pixel needs microphone permission to hear you.", Toast.LENGTH_LONG).show(); askPermissions()
    }
}
