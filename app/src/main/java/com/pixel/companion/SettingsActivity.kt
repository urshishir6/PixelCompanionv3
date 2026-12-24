package com.pixel.companion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/** Every setting in one scrolling screen, built in code (no XML layouts or support libraries). */
class SettingsActivity : Activity() {
    private lateinit var core: PixelCore
    private lateinit var p: Prefs
    private lateinit var pal: Palette
    private lateinit var box: LinearLayout
    private lateinit var modelLabel: TextView
    private lateinit var briefingBtn: Button

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        core = (application as PixelApp).core; p = core.prefs; pal = Themes.resolve(p.theme)
        val sv = ScrollView(this).apply { setBackgroundColor(pal.bg) }
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(48)) }
        sv.addView(box); setContentView(sv)
        build()
    }

    override fun onPause() { super.onPause(); core.onSettingsChanged() }

    // ------------------------------------------------------------------ small UI helpers
    private fun header(t: String) = box.addView(TextView(this).apply {
        text = t; textSize = 18f; setTextColor(pal.accent); setPadding(0, dp(26), 0, dp(4)) })

    private fun note(t: String) = box.addView(TextView(this).apply { text = t; textSize = 12f; setTextColor(pal.sub); setPadding(0, dp(2), 0, dp(4)) })

    private fun label(t: String) = box.addView(TextView(this).apply { text = t; textSize = 13f; setTextColor(pal.sub); setPadding(0, dp(10), 0, 0) })

    private fun spinner(title: String, labels: List<String>, current: Int, onPick: (Int) -> Unit) {
        label(title)
        box.addView(Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_item, labels).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(current.coerceIn(0, labels.size - 1))
            var first = true
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) { if (first) { first = false; return }; onPick(pos) }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        })
    }

    private fun field(title: String, value: String, secret: Boolean = false, number: Boolean = false, onChange: (String) -> Unit) {
        label(title)
        box.addView(EditText(this).apply {
            setText(value); setTextColor(pal.text); setHintTextColor(pal.sub); setSingleLine()
            inputType = when { secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; number -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else -> InputType.TYPE_CLASS_TEXT }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { onChange(s?.toString() ?: "") }
            })
        })
    }

    private fun toggle(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
        box.addView(Switch(this).apply {
            text = title; isChecked = value; setTextColor(pal.text); setPadding(0, dp(10), 0, dp(4))
            setOnCheckedChangeListener { _: CompoundButton, c: Boolean -> onChange(c) }
        })
    }

    private fun slider(title: String, min: Int, max: Int, value: Int, fmt: (Int) -> String, onChange: (Int) -> Unit) {
        val tv = TextView(this).apply { setTextColor(pal.sub); textSize = 13f; setPadding(0, dp(10), 0, 0); text = "$title: ${fmt(value)}" }
        box.addView(tv)
        box.addView(SeekBar(this).apply {
            this.max = max - min; progress = value - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) { tv.text = "$title: ${fmt(v + min)}"; if (user) onChange(v + min) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    private fun button(t: String, onClick: () -> Unit): Button {
        val b = Button(this).apply { text = t; setOnClickListener { onClick() }; isAllCaps = false }
        box.addView(b); return b
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    // ------------------------------------------------------------------ screen
    private fun build() {
        box.addView(TextView(this).apply { text = "Pixel settings"; textSize = 26f; setTextColor(pal.text) })
        val appVer = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "3.0.0" } catch (_: Exception) { "3.0.0" }
        note("Version $appVer  •  26 emotions  •  Nepali (ne-NP)  •  Daily Korean Word  •  RPS Landmarker  •  Emo-Robot Audio")
        button("Switch to Nepali (ne-NP) mode") {
            p.language = "ne-NP"
            p.pcVoice = "ne-NP-HemkalaNeural"
            p.pcEngine = "edge"
            p.preferNepaliFallback = true
            thread {
                val msg = core.speaker.checkNepaliVoice()
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("Nepali (ne-NP) mode enabled")
                        .setMessage("Language set to ne-NP, PC voice set to ne-NP-HemkalaNeural (edge-tts), Hindi fallback enabled.\n\n$msg")
                        .setPositiveButton("OK") { _, _ -> recreate() }
                        .show()
                }
            }
        }
        p.secureStorageProblem?.let { note("Warning: $it") }
        note("The pairing code is stored encrypted with a key held in the Android Keystore and never appears in logs.")

        // ---- PC link ----
        header("Your PC (AI, ears and voice, all free)")
        note("Run the Pixel server on your computer (folder pixel_pc, see README_PC). Pixel uses it for the AI (Ollama), for understanding your voice (Whisper) and for a natural voice (edge-tts), and it can open YouTube/Chrome, change PC volume, control media and lock the PC. No accounts, no API keys.")
        box.addView(TextView(this).apply {
            setTextColor(pal.accent); textSize = 13f
            text = if (!p.pcConfigured()) "Not paired yet."
                   else if (core.pc.reachable) "Connected to ${core.pc.pcName.ifBlank { "your PC" }}."
                   else "Not connected right now. Pixel reconnects by itself as soon as the PC is on, even if its address changed."
        })
        field("PC address (e.g. 192.168.1.20; with USB use 127.0.0.1)", p.pcHost) { p.pcHost = it.trim() }
        field("Port", p.pcPort.toString(), number = true) { it.toIntOrNull()?.let { n -> p.pcPort = n } }
        field("Pairing code (shown by the PC server)", p.pcToken, secret = true) { p.pcToken = it }
        button("Find my PC on this WiFi") {
            toast("Searching...")
            thread {
                val found = core.pc.discover()
                runOnUiThread {
                    if (found.isEmpty()) toast("No PC found. Is the server running? Enter the address manually.")
                    else if (found.size == 1) { p.pcHost = found[0].first; p.pcPort = found[0].second; toast("Found ${found[0].first}. Now type the pairing code, then tap Test."); recreate() }
                    else AlertDialog.Builder(this).setTitle("Pick your PC").setItems(found.map { "${it.first}:${it.second}" }.toTypedArray()) { _, i ->
                        p.pcHost = found[i].first; p.pcPort = found[i].second; recreate() }.show()
                }
            }
        }
        toggle("Automatic LAN discovery (mDNS/NSD _pixelcompanion._tcp.)", p.nsdDiscoveryEnabled) { p.nsdDiscoveryEnabled = it }
        button("Pair with PC (POST /pair)") {
            thread {
                val msg = try { core.pc.pair(p.pcToken) } catch (e: Exception) { Http.friendly(e) }
                runOnUiThread { AlertDialog.Builder(this).setTitle("PC Pairing").setMessage(msg).setPositiveButton("OK", null).show() }
            }
        }
        button("Test connection") {
            thread {
                val msg = try { core.pc.test() } catch (e: Exception) { Http.friendly(e) }
                runOnUiThread { AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show() }
            }
        }
        val targets = listOf("pc", "auto", "tablet")
        spinner("Which device do commands like \"open YouTube\" or \"volume up\" control?",
            listOf("PC (say \"on the tablet\" for the tablet)", "Auto: PC only when I say pc / computer / laptop", "Tablet only"), targets.indexOf(p.pcTarget).coerceAtLeast(0)) { p.pcTarget = targets[it] }
        field("AI model name (leave blank: automatic, uses your installed Qwen)", p.pcModel) { p.pcModel = it.trim() }

        // ---- my commands ----
        header("My commands")
        note("Teach Pixel your own phrases. Examples: \"work music\" -> play lofi on YouTube, \"goodnight\" -> lock the PC, \"open my notes\" -> open a website.")
        val mine = core.db.customs()
        if (mine.isEmpty()) note("You haven't added any yet.")
        for (c in mine) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
            row.addView(TextView(this).apply { text = "\"${c.phrase}\"\n${CommandEditor.describe(c)}"; setTextColor(pal.text); textSize = 14f }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply { text = "Delete"; isAllCaps = false; setOnClickListener { core.db.deleteCustom(c.id); recreate() } })
            box.addView(row)
        }
        button("+ Add a command") { CommandEditor.showAdd(this, core.db) { recreate() } }

        // ---- voice ----
        header("Voice")
        note("Speech recognition: Whisper on your PC. Pixel's voice: Microsoft's neural voices through your PC (free). If the PC is off, Pixel falls back to the tablet's built-in voice.")
        field("Language tag (en-US, ko-KR, es-ES ...). For non-English also set whisper_model to small in the PC config", p.language) { if (it.isNotBlank()) p.language = it.trim() }
        val engines = listOf("edge", "kokoro")
        spinner("Voice engine", listOf("Microsoft neural voices (most natural; PC needs internet)", "Kokoro (offline; optional install on the PC)"), engines.indexOf(p.pcEngine).coerceAtLeast(0)) { p.pcEngine = engines[it]; recreate() }
        if (p.pcEngine == "kokoro") {
            val ids = listOf("af_heart", "af_bella", "af_nicole", "af_sky", "am_adam", "am_michael", "bf_emma", "bm_george")
            val names = listOf("Heart, US female (warm)", "Bella, US female", "Nicole, US female (soft)", "Sky, US female", "Adam, US male", "Michael, US male", "Emma, UK female", "George, UK male")
            spinner("Pixel's voice", names, ids.indexOf(p.pcKokoroVoice).coerceAtLeast(0)) { p.pcKokoroVoice = ids[it] }
        } else {
            val voiceIds = listOf("en-US-AvaMultilingualNeural", "en-US-AndrewMultilingualNeural", "en-US-EmmaMultilingualNeural", "en-US-BrianMultilingualNeural",
                "en-US-AvaNeural", "en-US-AndrewNeural", "en-US-EmmaNeural", "en-US-BrianNeural", "en-US-JennyNeural", "en-US-AriaNeural",
                "en-GB-SoniaNeural", "en-GB-RyanNeural", "en-AU-NatashaNeural", "ne-NP-HemkalaNeural", "ne-NP-SagarNeural", "ko-KR-SunHiNeural", "ko-KR-InJoonNeural", "ja-JP-NanamiNeural",
                "es-ES-ElviraNeural", "fr-FR-DeniseNeural", "de-DE-KatjaNeural")
            val voiceNames = listOf("Ava, US female (most human)", "Andrew, US male (most human)", "Emma, US female (most human)", "Brian, US male (most human)",
                "Ava, US (classic)", "Andrew, US male (classic)", "Emma, US (classic)", "Brian, US male (classic)", "Jenny, US (clear)", "Aria, US (expressive)",
                "Sonia, UK", "Ryan, UK male", "Natasha, Australia", "Hemkala, Nepali female", "Sagar, Nepali male", "Sun-Hi, Korean", "InJoon, Korean male", "Nanami, Japanese",
                "Elvira, Spanish", "Denise, French", "Katja, German")
            spinner("Pixel's voice", voiceNames, voiceIds.indexOf(p.pcVoice).coerceAtLeast(0)) { p.pcVoice = voiceIds[it] }
        }
        slider("Speaking speed", 70, 130, (p.speechRate * 100).toInt(), { "${it / 100f}x" }) { p.speechRate = it / 100f }
        button("Test voice (shows what works, or exactly what's wrong)") {
            core.speaker.resetPcBlock()
            thread {
                val result = try { core.pc.testVoice() to true } catch (e: Exception) {
                    ("The PC voice is NOT working: ${Http.friendly(e)}\n\nUntil it is, Pixel speaks with the tablet's built-in (robotic) voice. On the PC run:\npython pixel_server.py --setup") to false
                }
                runOnUiThread {
                    AlertDialog.Builder(this).setMessage(result.first).setPositiveButton("OK", null).show()
                    if (result.second) core.say("Hi! This is how I sound now. What do you think?")
                }
            }
        }
        toggle("Auto-detect language in PC Whisper (better for Nepali / multilingual)", p.whisperAutoDetect) { p.whisperAutoDetect = it }
        SettingsSections.buildSoundBankSection(this, p, ::header, ::note, ::toggle, ::slider, ::button, box)
        button("Test listening (then say something)") { core.startListening() }
        toggle("Keep listening after Pixel asks me a question", p.followUp) { p.followUp = it }

        // ---- wake word / mic ----
        header("Wake word & microphone")
        note("\"Hey Pixel\" is detected fully offline with Vosk: no account, no key, nothing uploaded or recorded while waiting. It needs a one-time 40 MB model download (or import it yourself) and uses more battery than tap-to-talk.")
        toggle("Enable hands-free wake word", p.wakeEnabled) { p.wakeEnabled = it }
        toggle("Strict exact wake word (\"Hey Pixel\" / \"Pixel\" only)", p.strictWakeWord) { p.strictWakeWord = it }
        field("Wake phrase (plain English words work best)", p.wakePhrase) { if (it.isNotBlank()) p.wakePhrase = it.trim().lowercase() }
        modelLabel = TextView(this).apply { setTextColor(pal.sub); textSize = 12f; text = modelText() }
        box.addView(modelLabel)
        button("Download wake-word model (40 MB, once)") {
            val dlg = AlertDialog.Builder(this).setMessage("Downloading... 0%").setCancelable(false).show()
            thread {
                try {
                    ModelStore.download(applicationContext) { pct -> runOnUiThread { dlg.setMessage("Downloading... $pct%") } }
                    runOnUiThread { dlg.dismiss(); modelLabel.text = modelText(); toast("Wake-word model installed.") }
                } catch (e: Exception) { runOnUiThread { dlg.dismiss(); toast("Download failed: ${e.message}. You can import the zip manually instead.") } }
            }
        }
        button("Import model zip from storage") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_MODEL)
        }
        toggle("Mute microphone (wake word and listening off)", p.micMuted) { core.setMuted(it) }
        val devs = inputDevices()
        spinner("Microphone used for commands", devs.map { it.second }, devs.indexOfFirst { it.first == p.micDeviceId }.coerceAtLeast(0)) { p.micDeviceId = devs[it].first }
        note("The wake word itself always listens on the system default microphone.")
        field("Your name (optional)", p.userName) { p.userName = it }
        field("Extra personality notes (optional)", p.personaNote) { p.personaNote = it }

        // ---- weather ----
        header("Weather & location")
        var cityText = p.city
        field("City", p.city) { cityText = it }
        button("Find this city") {
            thread {
                try {
                    val g = core.weather.geocode(cityText)
                    runOnUiThread {
                        if (g == null) toast("Couldn't find \"$cityText\"") else {
                            p.city = g.name; p.lat = g.lat.toFloat(); p.lon = g.lon.toFloat()
                            toast("Location set: ${g.name}, ${g.country}"); core.refreshWeather()
                        }
                    }
                } catch (e: Exception) { runOnUiThread { toast(Http.friendly(e)) } }
            }
        }
        toggle("Use Celsius / km/h", p.celsius) { p.celsius = it; core.refreshWeather() }

        // ---- memory ----
        header("Memory")
        toggle("Remember conversations and facts between sessions", p.memoryEnabled) { p.memoryEnabled = it }
        slider("Conversation context (turns sent to the AI)", 0, 16, p.historyTurns, { "$it" }) { p.historyTurns = it }
        button("View / delete memories, notes, to-dos, reminders") { startActivity(Intent(this, MemoryActivity::class.java)) }

        // ---- notifications ----
        header("Notifications & companion mode")
        toggle("Daily morning briefing", p.briefingEnabled) { p.briefingEnabled = it; core.reminders.scheduleBriefing() }
        briefingBtn = button("Briefing time: ${hhmm()}") {
            TimePickerDialog(this, { _, h, m -> p.briefingHour = h; p.briefingMinute = m; briefingBtn.text = "Briefing time: ${hhmm()}"; core.reminders.scheduleBriefing() },
                p.briefingHour, p.briefingMinute, android.text.format.DateFormat.is24HourFormat(this)).show()
        }
        toggle("Include tech/AI headlines in briefing", p.briefingNews) { p.briefingNews = it }
        toggle("Notify me when rain or snow starts", p.weatherAlerts) { p.weatherAlerts = it }
        toggle("Let Pixel occasionally chat on his own (never while you're talking)", p.proactive) { p.proactive = it }
        button("Test the briefing now") { core.runBriefing() }

        // ---- backend & local-on-tablet AI ----
        header("Hybrid Backend & On-Tablet Local LLM")
        note("Active backend: ${core.backendMode.label} (${core.backendMode.code}). Memory budget: ${core.lastBudget.freeMemMb} MB free (${core.lastBudget.note}).")
        toggle("Enable on-tablet local LLM fallback (OpenAI-compatible localhost server)", p.localLlmEnabled) { p.localLlmEnabled = it }
        field("Local LLM URL (e.g. http://127.0.0.1:8080)", p.localLlmUrl) { p.localLlmUrl = it.trim() }
        field("Local model name", p.localLlmModel) { p.localLlmModel = it.trim() }
        slider("Local LLM context turns", 0, 12, p.localContextTurns, { "$it" }) { p.localContextTurns = it }
        toggle("Fallback to Hindi (hi-IN) when Nepali TTS pack is missing", p.preferNepaliFallback) { p.preferNepaliFallback = it }
        button("Check Nepali (ne-NP) TTS voice pack") {
            thread {
                val msg = core.speaker.checkNepaliVoice()
                runOnUiThread { AlertDialog.Builder(this).setTitle("Nepali TTS").setMessage(msg).setPositiveButton("OK", null).show() }
            }
        }

        // ---- camera perception ----
        header("Camera Perception (\"Sees Me\")")
        note("Privacy-first local analysis only (motion, presence, ambient light). No video is recorded or uploaded unless you explicitly ask what Pixel sees.")
        note("Camera status: ${core.camera.statusText}")
        toggle("Enable camera perception", p.cameraEnabled) { p.cameraEnabled = it }
        val lenses = listOf("front", "back")
        spinner("Camera lens", listOf("Front (recommended)", "Back"), lenses.indexOf(p.cameraLens.lowercase()).coerceAtLeast(0)) { p.cameraLens = lenses[it] }
        slider("Camera frame rate cap (FPS)", 0, 5, p.cameraFpsCap, { if (it == 0) "paused" else "$it fps" }) { p.cameraFpsCap = it }
        toggle("Pause camera when away", p.cameraPauseWhenAway) { p.cameraPauseWhenAway = it }
        button("Grant camera permission") { requestPermissions(arrayOf(Manifest.permission.CAMERA), 4) }

        // ---- ESP32 bridge & Lite HUD fallback ----
        header("ESP32 Bridge & Lite Tablet HUD")
        note("Connect an ESP32 over USB/BLE/LAN JSON-line bridge for physical LEDs, servo head nod, buzzer chimes, and secondary I2C LCD telemetry.")
        toggle("Enable ESP32 companion bridge", p.esp32Enabled) { p.esp32Enabled = it }
        field("ESP32 host/IP (for TCP/bridge gateway)", p.esp32Host) { p.esp32Host = it.trim() }
        field("ESP32 port", p.esp32Port.toString(), number = true) { it.toIntOrNull()?.let { n -> p.esp32Port = n } }
        button("Open Lite Tablet HUD (WebView fallback)") { startActivity(Intent(this, HudActivity::class.java)) }

        // ---- display ----
        header("Display & performance")
        val themes = listOf("dark", "light", "auto")
        spinner("Theme", listOf("Dark", "Light", "Auto (dark at night)"), themes.indexOf(p.theme)) { p.theme = themes[it]; recreate() }
        slider("Screen brightness (0 = system)", 0, 100, if (p.brightness < 0) 0 else p.brightness, { if (it == 0) "system" else "$it%" }) { p.brightness = if (it == 0) -1 else it }
        slider("Animation intensity", 0, 150, (p.animIntensity * 100).toInt(), { "$it%" }) { p.animIntensity = it / 100f }
        toggle("Show a mouth (EMO-style is eyes only)", p.showMouth) { p.showMouth = it }
        toggle("Battery saver (15 fps face, dimmer sleep)", p.batterySaver) { p.batterySaver = it }
        slider("Fall asleep after idle (0 = never)", 0, 60, p.sleepMinutes, { if (it == 0) "never" else "$it min" }) { p.sleepMinutes = it }
        toggle("Kiosk: pin Pixel to the screen (Android asks you to confirm)", p.kiosk) { p.kiosk = it; if (!it) try { stopLockTask() } catch (_: Exception) {} }
        toggle("Keep CPU awake for the wake word when the screen is off", p.keepCpuAwake) { p.keepCpuAwake = it }

        // ---- permissions ----
        header("Permissions Pixel can use")
        note("Pixel only does what Android officially allows. These are optional extras.")
        button("Microphone / notifications") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO).plus(if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()), 2) }
        button("Calendar (read-only, for briefings)") { requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 3) }
        button("System-wide brightness control") { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))) }
        button(if (core.device.isAdmin()) "Lock-screen permission: granted" else "Allow \"lock the screen\" (device admin)") { core.device.requestAdmin() }
        button("Exempt Pixel from battery optimisation (recommended)") {
            if (Build.VERSION.SDK_INT >= 23 && !(getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName))
                try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            else toast("Already exempt")
        }

        // ---- privacy ----
        header("Privacy")
        note("• Wake-word audio is processed on this tablet and discarded.\n• After \"Hey Pixel\" or a tap, one command is recorded and sent only to YOUR PC (Whisper) on your WiFi or USB. Nothing goes to any AI company.\n• Your PC's AI (Ollama) runs locally. Weather (Open-Meteo), headlines (Google News) and Wikipedia lookups are anonymous, keyless web requests; the neural voice (edge-tts) sends the text Pixel speaks from your PC to Microsoft's voice service.\n• Memory, notes and reminders stay on this tablet.")
        button("Clear conversation history") { confirm("Clear all conversation history?") { core.clearHistory(); toast("History cleared") } }
        button("Delete EVERYTHING (memory, history, settings, keys)") {
            confirm("This erases all memories, notes, reminders, settings and the PC pairing.") { core.db.wipeAll(); p.wipeAll(); toast("All data deleted"); finish() }
        }
    }

    private fun confirm(msg: String, ok: () -> Unit) = AlertDialog.Builder(this).setMessage(msg).setPositiveButton("Yes") { _, _ -> ok() }.setNegativeButton("Cancel", null).show()

    private fun hhmm() = "%02d:%02d".format(p.briefingHour, p.briefingMinute)
    private fun modelText() = if (ModelStore.isInstalled(this)) "Wake-word model: installed." else "Wake-word model: NOT installed (tap-to-talk still works)."

    private fun inputDevices(): List<Pair<Int, String>> {
        val l = arrayListOf(0 to "System default")
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            for (d in am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                val type = when (d.type) { AudioDeviceInfo.TYPE_BUILTIN_MIC -> "built-in"; AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired headset"; AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth"; else -> "type ${d.type}" }
                l += d.id to "${d.productName} ($type)"
            }
        } catch (_: Exception) {}
        return l
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MODEL && resultCode == RESULT_OK && data?.data != null) {
            thread {
                try {
                    contentResolver.openInputStream(data.data!!)!!.use { ModelStore.install(applicationContext, it) }
                    runOnUiThread { modelLabel.text = modelText(); toast("Model imported.") }
                } catch (e: Exception) { runOnUiThread { toast("Couldn't import: ${e.message}") } }
            }
        }
    }

    companion object { private const val REQ_MODEL = 77 }
}
