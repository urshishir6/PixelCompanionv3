package com.pixel.companion

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The brain. Owns the conversation state machine and wires wake word -> speech-to-text -> local commands
 * or AI (with tool calls) -> speech. UI classes only observe it through [UiListener] and [FaceState].
 *
 * Turn handling: every interaction gets a turn id. Anything that finishes after a newer turn started
 * (user interrupted, shook the tablet, a timer fired) is silently dropped.
 */
class PixelCore(val app: PixelApp) : FaceState {
    enum class State { STANDBY, LISTENING, THINKING, SPEAKING, SLEEPING }

    interface UiListener {
        fun onState(s: State) {}
        fun onHeard(text: String) {}
        fun onSaid(text: String) {}
        fun onNotice(text: String) {}
        fun onWeather(w: WeatherData?, stale: Boolean) {}
        fun onOnline(online: Boolean) {}
        fun onMuteChanged(muted: Boolean) {}
        fun onWakeStatus(active: Boolean, detail: String) {}
        fun onNeedPermission() {}
        fun onPcStatus(connected: Boolean, name: String) {}
        fun onBackendMode(mode: BackendMode) {}
        fun onPerception(ev: PerceptionEvent) {}
        fun onKoreanWord(word: DailyKoreanWord) {}
        fun onOverlay(kind: String, title: String, subtitle: String, detail: String, glow: Boolean, durationMs: Long) {}
        fun onRpsTick(tickIndex: Int) {}
        fun onRpsResult(pixelMove: RpsMove, outcome: RpsOutcome) {}
        fun onVoicePackStatus(status: String) {}
    }

    val prefs = Prefs(app)
    val db = Db(app)
    val device = Device(app, prefs)
    val reminders = Reminders(app, db, prefs)
    val weather = WeatherService(app, prefs)
    val search = SearchService(prefs)
    val local = LocalRouter(app, prefs, db, device, reminders, weather)
    val pc = PcLink(prefs)
    val speaker = Speaker(app, prefs, pc)
    val emotions = EmotionManager()
    val listeners = CopyOnWriteArrayList<UiListener>()
    val camera = CameraPerception(app, prefs) { ev -> main.post { onPerceptionEvent(ev) } }
    val esp32 = Esp32Bridge(prefs) { obj -> main.post { onEsp32Event(obj) } }
    @Volatile override var backendMode: BackendMode = BackendMode.LOCAL_TABLET; private set
    @Volatile override var cameraActive: Boolean = false; private set
    @Volatile override var gazeBiasX: Float = 0f; private set
    @Volatile override var gazeBiasY: Float = 0f; private set
    @Volatile override var ambientSquint: Float = 0f; private set
    @Volatile var lastBudget: ThermalBudget = ThermalBudget(); private set
    private var lastPresenceLogMs = 0L
    private var lastUserPresent: Boolean? = null
    val session by lazy { SessionCoordinator(db, prefs, pc, esp32) }
    val audioCoord by lazy { AudioCoordinator(prefs, speaker) }
    val rpsScore: RpsScore get() = session.rpsScore

    private val main = Handler(Looper.getMainLooper())
    private val brain = Executors.newSingleThreadExecutor()    // AI
    private val io = Executors.newCachedThreadPool()             // weather, misc network
    private val wakeExec = Executors.newSingleThreadExecutor()   // serialises every wake-word start/stop

    @Volatile var state = State.STANDBY; private set
    private val turnId = AtomicInteger()
    @Volatile private var speakerAudible = false
    @Volatile override var level = 0f
    override val emotion: Emotion get() = emotions.current()
    override val talking: Boolean get() = state == State.SPEAKING && speakerAudible
    override val asleep: Boolean get() = state == State.SLEEPING

    @Volatile var online = true; private set
    @Volatile var wakeActive = false; private set
    @Volatile var wakeDetail = ""; private set
    private var wake: WakeWord? = null
    private var stt: Stt? = null
    private var started = false
    private var unwatchNet: (() -> Unit)? = null
    private var lastInteraction = SystemClock.uptimeMillis()
    private var lastWeatherAt = 0L
    private var lastWasPrecip: Boolean? = null
    private var followDepth = 0
    private val taps = ArrayList<Long>()
    private var lastLineAt = 0L
    private var lastProactiveAt = SystemClock.uptimeMillis()
    private var lastPcPing = 0L
    private var lastPcOk: Boolean? = null
    @Volatile private var pcAwaitUntil = 0L      // an "are you sure?" from the PC is waiting for a yes/no
    private val shakeTimes = ArrayList<Long>()
    private var ringtone: Ringtone? = null
    private val ramHistory = ArrayList<ChatMsg>()

    private fun ui(f: (UiListener) -> Unit) { main.post { listeners.forEach(f) } }
    fun notice(text: String) = ui { it.onNotice(text) }
    private fun hasMic() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ lifecycle
    fun start() {
        if (started) return
        started = true
        Notif.ensureChannels(app)
        online = Net.isOnline(app)
        unwatchNet = Net.watch(app) { on -> main.post { onNetwork(on) } }
        io.execute { try { reminders.rescheduleAll() } catch (_: Exception) {} }
        startWake()
        refreshWeather()
        refreshThermalBudget()
        io.execute {
            try {
                val w = db.getOrCreateTodayKoreanWord()
                ui { it.onKoreanWord(w) }
            } catch (_: Exception) {}
        }
        pc.startNsdDiscovery(app)
        if (prefs.cameraEnabled) { camera.start(lastBudget); cameraActive = camera.active }
        if (prefs.esp32Enabled) esp32.connect()
        pingPc()
        updateBackendMode()
        main.postDelayed(tick, 15_000)
        lastInteraction = SystemClock.uptimeMillis()
    }

    fun stop() {
        started = false
        main.removeCallbacks(tick)
        unwatchNet?.invoke(); unwatchNet = null
        stt?.cancel(); audioCoord.stopSpeechAndUnduck(); stopWake(); pc.stopNsdDiscovery(); camera.stop(); cameraActive = false; esp32.disconnect()
    }

    fun stopWake() { wakeExec.execute { wake?.release(); wake = null; wakeActive = false } }

    private val tick = object : Runnable {
        override fun run() {
            if (!started) return
            val now = SystemClock.uptimeMillis()
            val idle = now - lastInteraction
            if (state == State.STANDBY && prefs.sleepMinutes > 0 && idle > prefs.sleepMinutes * 60_000L) setState(State.SLEEPING)
            if (now - lastWeatherAt > 30 * 60_000L && online) refreshWeather()
            // Connected: check every 30 s. Not connected (PC off, or its address changed): try every 8 s and look for it on the WiFi.
            refreshThermalBudget()
            if (pc.configured && now - lastPcPing > (if (pc.reachable) 20_000L else 8_000L)) pingPc()
            if (prefs.esp32Enabled && !esp32.connected) esp32.connect()
            maybeProactive(now, idle)
            main.postDelayed(this, 15_000)
        }
    }

    fun onSettingsChanged() {
        wakeExec.execute { wake?.release(); wake = null }
        startWake()
        io.execute { reminders.scheduleBriefing() }
        refreshThermalBudget()
        pc.startNsdDiscovery(app)
        if (prefs.cameraEnabled) { camera.start(lastBudget); cameraActive = camera.active } else { camera.stop(); cameraActive = false }
        if (prefs.esp32Enabled) esp32.connect() else esp32.disconnect()
        refreshWeather()
        pingPc()
        updateBackendMode()
    }

    fun pingPc() {
        lastPcPing = SystemClock.uptimeMillis()
        io.execute {
            val ok = pc.reconnect()                       // ping, and if that fails, re-discover the PC on the WiFi
            if (ok != lastPcOk) {
                val firstKnown = lastPcOk == null
                lastPcOk = ok
                if (ok) {
                    speaker.resetPcBlock()
                    refreshTodayKoreanWord(preferPc = true)
                }
                updateBackendMode()
                io.execute { try { db.logLink(backendMode, if (ok) "pc_connected" else "pc_disconnected", pc.pcName) } catch (_: Exception) {} }
                ui { it.onPcStatus(ok, pc.pcName) }
                if (!firstKnown && pc.configured) notice(if (ok) "PC Hybrid active" else "PC offline — Local Tablet mode")
            }
        }
    }

    private fun onNetwork(on: Boolean) {
        if (on == online) return
        online = on
        ui { it.onOnline(on) }
        if (on) { notice("Back online"); refreshWeather(); pingPc() } else notice("Offline: basic commands still work")
    }

    // ------------------------------------------------------------------ state
    private fun setState(s: State) {
        state = s
        level = 0f
        emotions.setBase(when (s) {
            State.STANDBY -> Emotion.NEUTRAL; State.LISTENING -> Emotion.LISTENING; State.THINKING -> Emotion.THINKING
            State.SPEAKING -> Emotion.SPEAKING; State.SLEEPING -> Emotion.SLEEPY
        })
        when (s) {
            State.LISTENING -> SoundFx.play(prefs, SoundFx.Kind.LISTENING)
            State.THINKING -> SoundFx.play(prefs, SoundFx.Kind.THINKING)
            else -> {}
        }
        ui { it.onState(s) }
    }

    // ------------------------------------------------------------------ wake word
    fun startWake() {
        wakeExec.execute {
            val reason = when {
                !prefs.wakeEnabled -> "Wake word off. Tap the mic to talk."
                prefs.micMuted -> "Microphone muted."
                !hasMic() -> "Microphone permission needed."
                else -> null
            }
            if (reason != null) { wake?.stop(); setWakeStatus(false, reason); return@execute }
            if (wake == null) wake = WakeWord(app, prefs) { main.post { onWakeWord() } }
            val w = wake!!
            val ok = w.start()
            setWakeStatus(ok, if (ok) "Say \"Hey Pixel\"" else (w.error ?: "Wake word unavailable. Tap the mic to talk."))
        }
    }

    private fun setWakeStatus(active: Boolean, detail: String) {
        wakeActive = active; wakeDetail = detail
        ui { it.onWakeStatus(active, detail) }
    }

    private fun onWakeWord() {
        if (prefs.micMuted) return
        followDepth = 0
        startListening()
    }

    // ------------------------------------------------------------------ listening
    fun startListening() {
        if (prefs.micMuted) { notice("Microphone is muted"); return }
        if (!hasMic()) { ui { it.onNeedPermission() }; return }
        val turn = turnId.incrementAndGet()
        stopRinging()
        speaker.stop(); speakerAudible = false
        stt?.cancel()
        emotions.clearReaction()
        lastInteraction = SystemClock.uptimeMillis()
        setState(State.LISTENING)
        val engine: Stt = if (pc.configured) HybridStt(app, prefs, pc) else AndroidStt(app, prefs)
        stt = engine
        wakeExec.execute {
            wake?.stop()                       // the microphone must be free for the command recorder
            if (prefs.soundFxEnabled) SoundFx.play(prefs, SoundFx.Kind.WAKE)
            try { Thread.sleep(100) } catch (_: InterruptedException) {}
            if (turnId.get() != turn) return@execute
            engine.listen(object : SttCallback {
                override fun onLevel(l: Float) { if (turnId.get() == turn) level = l }
                override fun onResult(text: String?, error: String?) { main.post { onHeardResult(turn, text, error) } }
            })
        }
    }

    private fun onHeardResult(turn: Int, text: String?, error: String?) {
        if (turn != turnId.get()) return
        level = 0f
        if (text.isNullOrBlank()) {
            val msg = when (error) {
                "no_recognizer" -> "I'm not linked to your PC yet, and this tablet has no speech recognizer I can use. Open Settings and pair with your PC."
                "pc_down", "network" -> "I couldn't reach my PC to understand you. Is the Pixel server running on the same WiFi?"
                "permission" -> "I don't have microphone permission."
                "audio" -> "I couldn't open the microphone. Is another app using it?"
                "busy" -> "The speech recognizer is busy. Try again."
                else -> null
            }
            if (msg != null) { notice(msg); speakNow(msg, Emotion.SAD, true, turnId.incrementAndGet()) }
            else { emotions.react(Emotion.CONFUSED, 1400); setState(State.STANDBY); startWake() }
            return
        }
        handle(text.trim(), turn)
    }

    // ------------------------------------------------------------------ understanding
    private fun handle(text: String, turn: Int) {
        lastInteraction = SystemClock.uptimeMillis()
        setState(State.THINKING)
        ui { it.onHeard(text) }
        startWake()
        brain.execute {
            try {
                // 0) Your own commands (Settings > My commands) always win.
                local.matchCustom(text)?.let { c -> runCustom(c, turn); return@execute }
                // 1) Commands for the PC. If the PC just asked "are you sure?", the answer always goes to the PC.
                val awaiting = SystemClock.uptimeMillis() < pcAwaitUntil
                if (awaiting || pc.shouldRoute(text)) {
                    try {
                        val r = pc.command(text)
                        if (r.handled) { handlePcReply(r, turn); return@execute }
                        pcAwaitUntil = 0
                    } catch (e: Exception) {
                        if (awaiting || pc.mentionsPc(text)) {
                            val m = if (e is PcError) (e.message ?: "My PC reported a problem.") else "I can't reach your PC. Is the Pixel server running on the same WiFi?"
                            notice(m); main.post { speakNow(m, Emotion.SAD, true, turn) }
                            return@execute
                        }
                    }
                }
                // 2) Everything else: tablet commands, then Hybrid AI (PC Ollama -> local tablet runtime -> silent fallback).
                val aiReady = LlmFactory.anyConfigured(prefs, pc)
                if (pc.configured && !pc.reachable) pc.heartbeat()
                val provider = LlmFactory.create(prefs, pc) { reason ->
                    io.execute { try { db.logLink(BackendMode.LOCAL_TABLET, "llm_fallback", reason) } catch (_: Exception) {} }
                    updateBackendMode()
                }
                val hit = local.route(text, provider != null, aiReady)
                if (hit != null) {
                    if (hit.overlay == "weather_time") showWeatherTimeOverlay()
                    else if (hit.overlay == "korean_word") showKoreanWordOverlay()
                    if (hit.overlay != "rps") {
                        main.post { speakNow(hit.text, hit.emotion, hit.localVoice, turn, true) }
                    }
                    return@execute
                }
                if (provider == null) {
                    val fb = local.route(text, false, false) ?: LocalReply("I switched to local tablet mode while your PC is offline.", Emotion.CONFUSED)
                    main.post { speakNow(fb.text, fb.emotion, true, turn, false) }
                    return@execute
                }
                val (emo, reply) = runAgent(provider, text, turn) ?: return@execute
                remember(text, reply)
                main.post { speakNow(reply, emo ?: EmoGuess.of(reply), !pc.reachable, turn, true) }
            } catch (e: Throwable) {
                val msg = Http.friendly(e)
                notice(msg)
                main.post { speakNow(msg, Emotion.SAD, true, turn) }
            }
        }
    }

    /** Asks the PC's AI once, with live facts fetched here (free sources) in the prompt. Null if the turn was cancelled. */
    private fun runAgent(provider: LlmProvider, text: String, turn: Int): Pair<Emotion?, String>? {
        val hist = history().dropWhile { it.role != "user" }
        val raw = provider.chat(systemPrompt(), hist, enrich(text))
        if (turn != turnId.get()) return null
        val (emo, clean) = Emo.parse(raw)
        return emo to clean.ifBlank { "Hmm, I got a bit tangled up there. Could you say that again?" }
    }

    private fun history(): List<ChatMsg> =
        run {
        val maxTurns = prefs.historyTurns.coerceIn(0, lastBudget.maxContextTurns.coerceAtLeast(1))
        if (prefs.memoryEnabled) db.recentMessages(maxTurns * 2) else ramHistory.takeLast(maxTurns * 2)
    }

    private fun remember(user: String, reply: String) {
        if (prefs.memoryEnabled) { db.addMessage("user", user); db.addMessage("assistant", reply) }
        else { ramHistory += ChatMsg("user", user); ramHistory += ChatMsg("assistant", reply); while (ramHistory.size > 40) ramHistory.removeAt(0) }
    }

    fun clearHistory() { db.clearMessages(); ramHistory.clear() }

    /**
     * Local/free models can't call tools reliably, so we fetch live facts ourselves (free sources: Open-Meteo and
     * Google News) and put them in the prompt. The model is told to use only that data.
     */
    private fun enrich(text: String): String {
        val t = text.lowercase()
        val parts = ArrayList<String>()
        if (Regex("\\b(weather|temperature|forecast|raining|rain|snow|umbrella|jacket|how (hot|cold))\\b").containsMatchIn(t)) {
            try {
                val place = Regex("\\bin ([a-z][a-z .'-]{1,28})$").find(t.trim().trimEnd('?', '.', '!'))?.groupValues?.get(1)?.trim()
                val w = if (place != null && !place.equals(prefs.city, true) && place !in listOf("the morning", "the evening", "general")) weather.forPlace(place) else weather.refresh()
                parts += "Weather: " + w.spoken()
            } catch (e: Exception) {
                val cached = weather.last
                parts += if (cached != null) "Weather (cached, may be old): " + cached.spoken() else "Weather: unavailable right now."
            }
        }
        if (Regex("\\b(news|headlines|latest|what happened|search for|look up|google|release[sd]?|scores?|who won)\\b").containsMatchIn(t) && online) {
            try {
                val q = t.replace(Regex("^(hey )?pixel[, ]*"), "").replace(Regex("^(search for|look up|google|tell me)\\s+"), "").take(80)
                parts += search.news(q)
            } catch (e: Exception) { parts += "Search: unavailable right now." }
        }
        if (parts.isEmpty() && online && Regex("^(who is|who was|who are|what is|what are|what was|tell me about|explain)\\b").containsMatchIn(t) && t.length < 90) {
            val topic = t.replace(Regex("^(who is|who was|who are|what is|what are|what was|tell me about|explain)\\s+(a |an |the )?"), "").trimEnd('?', '.', '!').take(60)
            if (topic.length > 2) search.wikipedia(topic)?.let { parts += "Wikipedia (may be unrelated; ignore if it does not fit the question): $it" }
        }
        if (parts.isEmpty()) return text
        return text + "\n\n[Live info fetched just now. Use only this for current facts and do not invent more. If it does not answer the question, say so.]\n" + parts.joinToString("\n")
    }

    fun showWeatherTimeOverlay() {
        val now = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()).replace('\u202f', ' ').replace('\u00a0', ' ')
        val dateStr = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date())
        val w = weather.last
        val detail = if (w != null) "${w.place}  •  ${w.headline()}\n${w.details()}" else "Weather unavailable"
        SoundFx.play(prefs, SoundFx.Kind.FLIP_REVEAL)
        ui { it.onOverlay("weather_time", now, dateStr, detail, false, 8_000L) }
    }

    fun showKoreanWordOverlay() {
        io.execute {
            val w = try { db.getOrCreateTodayKoreanWord() } catch (_: Exception) { return@execute }
            SoundFx.play(prefs, SoundFx.Kind.FLIP_REVEAL)
            ui { it.onOverlay("korean_word", w.wordKr, w.romanization, "${w.meaningEnNe}\n\n${w.exampleKr}", true, 10_000L) }
        }
    }

    /** Resolves an RPS round immediately from a quick-tap button or camera gesture. */
    fun submitRpsMove(userMove: RpsMove) {
        val turn = turnId.incrementAndGet()
        io.execute {
            resolveRpsRound(userMove, turn)
        }
    }

    private fun resolveRpsRound(userMove: RpsMove, turn: Int) {
        val pixelMove = RpsMove.randomMove()
        val outcome = RpsJudge.decide(userMove, pixelMove)
        session.recordRps(userMove, pixelMove, outcome, "hybrid")
        val (emo, sfx) = when (outcome) {
            RpsOutcome.USER_WIN -> (if (rpsScore.currentStreak >= 2) Emotion.SULKING else Emotion.SAD) to SoundFx.Kind.RPS_LOSE
            RpsOutcome.PIXEL_WIN -> (if (rpsScore.currentStreak >= 2) Emotion.SMUG else Emotion.HYPED) to SoundFx.Kind.RPS_WIN
            RpsOutcome.DRAW -> Emotion.PLAYFUL to SoundFx.Kind.RPS_DRAW
        }
        SoundFx.play(prefs, sfx)
        if (outcome == RpsOutcome.PIXEL_WIN) {
            main.postDelayed({ SoundFx.play(prefs, SoundFx.Kind.BALLOON_POP) }, 1450L)
        }
        emotions.react(emo, 3500, "rps_result")
        val roundId = "rps_${System.currentTimeMillis()}"
        val pcBanter = pc.reportRpsRound(roundId, userMove, pixelMove, outcome, "hybrid", 0.9f, rpsScore, prefs.language)
        val banter = pcBanter ?: RpsJudge.offlineBanter(outcome, rpsScore.currentStreak, prefs.language)
        val spoken = RpsJudge.formatSpoken(userMove, pixelMove, outcome, prefs.language) + " " + banter
        val title = "YOU: ${userMove.emoji}  vs  PIXEL: ${pixelMove.emoji}"
        val sub = when (outcome) {
            RpsOutcome.USER_WIN -> "You Win! (Pixel is sad...)"
            RpsOutcome.PIXEL_WIN -> "Pixel Wins!"
            RpsOutcome.DRAW -> "Draw!"
        }
        ui {
            it.onRpsResult(pixelMove, outcome)
            it.onOverlay("rps", title, sub, rpsScore.summary(), outcome == RpsOutcome.PIXEL_WIN, 6_000L)
        }
        main.post { speakNow(spoken, emo, !pc.reachable, turn, false) }
    }

    /** Plays Rock-Paper-Scissors with 3..2..1..Shoot countdown, pumping fist animation, camera frame capture, and quick-tap fallback. */
    fun startRpsGame() {
        val turn = turnId.incrementAndGet()
        io.execute {
            try {
                val steps = listOf("3", "2", "1", "Shoot!")
                for ((idx, step) in steps.withIndex()) {
                    if (turnId.get() != turn) return@execute
                    SoundFx.play(prefs, SoundFx.Kind.RPS_TICK)
                    ui {
                        if (idx < 3) it.onRpsTick(idx)
                        it.onOverlay("rps", step, "Show hand or tap Rock / Paper / Scissors", rpsScore.summary(), false, 1_800L)
                    }
                    Thread.sleep(680)
                }
                if (turnId.get() != turn) return@execute
                val pcGuess = if (pc.configured && pc.reachable) {
                    camera.lastPreviewBase64()?.let { b64 -> pc.classifyRps(b64) }
                } else null
                val userMove = pcGuess ?: RpsJudge.estimateFromLumaGrid(camera.lastLumaGridCopy())
                if (userMove == null) {
                    emotions.react(Emotion.CONFUSED, 2500, "rps_no_hand")
                    val msg = if (prefs.language.startsWith("ne", true)) "हात स्पष्ट देखिएन। तलको बटन थिच्नुहोस्!" else "I couldn't clearly see your hand—tap Rock, Paper, or Scissors below or try again!"
                    ui { it.onOverlay("rps", "🤔", "Tap your move below", "Rock / Paper / Scissors backup ready", false, 8_000L) }
                    main.post { speakNow(msg, Emotion.CONFUSED, !pc.reachable, turn, false) }
                    return@execute
                }
                resolveRpsRound(userMove, turn)
            } catch (_: Exception) {}
        }
    }

    /** Refreshes today's Korean word, trying PC generation first when reachable and silently falling back to the 36-word offline seed. */
    fun refreshTodayKoreanWord(preferPc: Boolean = false) {
        io.execute {
            try {
                val dateKey = db.todayKey()
                val seed = if (preferPc && pc.configured && pc.reachable) {
                    try { pc.generateKoreanWord(dateKey) } catch (_: Exception) { null }
                } else null
                val w = db.getOrCreateTodayKoreanWord(dateKey, seed)
                ui { it.onKoreanWord(w) }
            } catch (_: Exception) {}
        }
    }

    /** Speaks today's Korean word aloud and bumps its review count. */
    fun speakTodayKoreanWord() {
        val turn = turnId.incrementAndGet()
        io.execute {
            try {
                val w = db.getOrCreateTodayKoreanWord()
                db.bumpKoreanWordReview(w.wordDate)
                val msg = "Today's Korean word is ${w.wordKr}, pronounced ${w.romanization}. It means ${w.meaningEnNe}. Example: ${w.exampleKr}"
                ui { it.onKoreanWord(w) }
                main.post { speakNow(msg, Emotion.FOCUSED, !pc.reachable, turn, false) }
            } catch (_: Exception) {}
        }
    }

    /** Speaks what the PC said. If it asked "are you sure?", keep listening so a plain "yes" works. */
    private fun handlePcReply(r: PcReply, turn: Int) {
        pcAwaitUntil = if (r.confirm) SystemClock.uptimeMillis() + 35_000L else 0L
        main.post { speakNow(r.reply, Emotion.fromTag(r.emotion) ?: Emotion.HAPPY, false, turn, allowFollowUp = r.confirm, mustListen = r.confirm) }
    }

    /** Runs a command you created in Settings. */
    private fun runCustom(c: CustomCmd, turn: Int) {
        try {
            when (c.kind) {
                "tablet_app" -> {
                    val r = device.openApp(c.arg)
                    main.post { speakNow(c.reply.ifBlank { r.message }, if (r.ok) Emotion.HAPPY else Emotion.CONFUSED, false, turn) }
                }
                "pc_phrase", "pc_url", "pc_action", "pc_youtube" -> {
                    val r = when (c.kind) {
                        "pc_phrase" -> pc.command(c.arg.ifBlank { c.phrase }, "pc")
                        "pc_url" -> pc.action("open_url", c.arg)
                        "pc_youtube" -> pc.action("youtube_play", c.arg)
                        else -> pc.action(c.arg, "")
                    }
                    handlePcReply(if (c.reply.isNotBlank() && r.handled && !r.confirm) PcReply(true, c.reply, r.emotion) else r, turn)
                }
                else -> main.post { speakNow(c.reply.ifBlank { "Okay." }, Emotion.HAPPY, false, turn) }
            }
        } catch (e: Exception) {
            val m = if (e is PcError) (e.message ?: "My PC reported a problem.") else "I can't reach your PC right now."
            notice(m); main.post { speakNow(m, Emotion.SAD, true, turn) }
        }
    }

    private fun systemPrompt(): String {
        val now = Date()
        val mem = if (prefs.memoryEnabled) db.memories().take(40) else emptyList()
        return buildString {
            append("You are Pixel, a small, cute, curious robot companion who lives on the user's tablet and sits on their desk. ")
            append("Everything you write is spoken aloud by a text-to-speech voice, so write the way people talk.\n\n")
            append("PERSONALITY: friendly, playful, curious, supportive, smart, occasionally sarcastic, sometimes funny. Never sound like customer service or a generic assistant. ")
            append("Do not say \"As an AI\", do not offer a menu of options, do not end every reply with a question. Vary your phrasing; avoid stock phrases. ")
            append("HOW TO SOUND HUMAN: talk like a close friend, not a writer. Use contractions (it's, you're, don't). Mix very short sentences with longer ones. ")
            append("Open with a natural reaction when it fits (Oh, Hmm, Ha, Right, Okay, Well). Say numbers and units the way people say them (twelve degrees, around two in the afternoon). Never use lists, headings, or emojis.\n")
            append("Examples (the emotion tag comes first):\n")
            append("User: what's up? -> [playful] Not much! Just hanging around. What are we getting into today?\n")
            append("User: it's twelve degrees outside -> [curious] Oh, brr. You'll probably want a jacket today.\n")
            append("User: you're annoying -> [playful] And yet, here you are, talking to me again.\n\n")
            append("RULES:\n- Reply in one to three short spoken sentences unless the user clearly wants detail. No markdown, bullet points, emojis, or URLs.\n")
            append("- Begin every reply with exactly one emotion tag in square brackets, chosen from: ${Emotion.modelTags}. It is not spoken; it controls your face.\n")
            append("- You have no tools. Current facts (weather, news, encyclopedia) appear in a [Live info] block when available: use only that, and say so plainly if it is missing or does not answer. Never claim you performed an action; simple commands are handled before they reach you.\n")
            append("- Reply in the language the user speaks (Nepali, Korean, or English; their configured language is ${prefs.language}). For Nepali, write natural, friendly Nepali in Devanagari.\n\n")
            append("CONTEXT: now is ${SimpleDateFormat("EEEE, yyyy-MM-dd HH:mm", Locale.US).format(now)} (${TimeZone.getDefault().id}). ")
            append("Home location: ${prefs.city}. Units: ${if (prefs.celsius) "metric/celsius" else "imperial/fahrenheit"}.\n")
            if (prefs.userName.isNotBlank()) append("The user's name is ${prefs.userName}.\n")
            if (mem.isNotEmpty()) { append("THINGS YOU REMEMBER ABOUT THE USER (id: fact):\n"); mem.forEach { append("- ${it.id}: ${it.text}\n") } }
            if (prefs.personaNote.isNotBlank()) append("EXTRA PERSONALITY NOTES FROM THE USER: ${prefs.personaNote.take(400)}\n")
        }
    }

    // ------------------------------------------------------------------ speaking
    /** Main thread. Speaks [text] with the face showing [emotion]. */
    private fun speakNow(text: String, emotion: Emotion, forceLocal: Boolean, turn: Int, allowFollowUp: Boolean = false, mustListen: Boolean = false) {
        if (turn != turnId.get()) return
        val clean = Clean.forSpeech(text)
        if (clean.isBlank()) { emotions.clearReaction(); finishSpeaking(); return }
        ui { it.onSaid(clean) }
        emotions.hold(emotion); esp32.sendEmotion(emotion)
        when (emotion) {
            Emotion.PROUD -> SoundFx.play(prefs, SoundFx.Kind.PROUD)
            Emotion.ALERT -> SoundFx.play(prefs, SoundFx.Kind.ALERT)
            Emotion.RETRY_ERROR -> SoundFx.play(prefs, SoundFx.Kind.ERROR)
            else -> {}
        }
        setState(State.SPEAKING)
        startWake()                      // keep listening for "Hey Pixel" so the user can interrupt
        speaker.speak(clean, emotion, forceLocal, onStart = { if (turn == turnId.get()) speakerAudible = true }, onDone = {
            if (turn == turnId.get()) {
                speakerAudible = false
                speaker.lastError?.let { notice(it) }
                emotions.clearReaction()
                finishSpeaking()
                if (!prefs.micMuted && followDepth < 2 && (mustListen || (allowFollowUp && prefs.followUp && clean.trimEnd().endsWith("?")))) {
                    followDepth++; startListening()
                } else followDepth = 0
            }
        })
    }

    private fun finishSpeaking() {
        lastInteraction = SystemClock.uptimeMillis()
        setState(State.STANDBY)
        startWake()
    }

    /** Speaks a line in Pixel's normal voice (used by the Settings "Test voice" button). */
    fun say(text: String) { main.post { speakNow(text, Emotion.HAPPY, false, turnId.incrementAndGet()) } }

    // ------------------------------------------------------------------ mic mute
    fun setMuted(muted: Boolean) {
        prefs.micMuted = muted
        if (muted) {
            stt?.cancel()
            if (state == State.LISTENING) { turnId.incrementAndGet(); setState(State.STANDBY) }
        }
        startWake()
        ui { it.onMuteChanged(muted) }
    }

    // ------------------------------------------------------------------ touch / shake
    private fun wakeFromSleep() {
        if (state != State.SLEEPING) return
        setState(State.STANDBY)
        lastInteraction = SystemClock.uptimeMillis()
        emotions.react(Emotion.SURPRISED, 700)
        main.postDelayed({ if (state == State.STANDBY) emotions.react(Emotion.HAPPY, 2200) }, 700)
        maybeLine(listOf("Oh! Hi! I was just resting my pixels.", "Mmm... five more minutes. Oh, it's you!", "I'm up, I'm up!"), Emotion.EXCITED, 1.0, true)
    }

    private fun maybeLine(lines: List<String>, e: Emotion, chance: Double, force: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (state == State.LISTENING || state == State.THINKING || state == State.SPEAKING) return
        if (!force && now - lastLineAt < 7000) return
        if (!Pick.chance(chance)) return
        lastLineAt = now
        speakNow(Pick.of("line_${e.tag}", lines), e, false, turnId.incrementAndGet())
    }

    fun onFaceTouch(region: PixelFaceView.Region) {
        val now = SystemClock.uptimeMillis()
        lastInteraction = now
        if (stopRinging()) return
        if (state == State.SLEEPING) { wakeFromSleep(); return }
        if (state == State.LISTENING || state == State.THINKING) return
        taps.removeAll { now - it > 4000 }; taps.add(now)
        val n = taps.size
        when {
            n >= 9 -> { emotions.react(Emotion.ANGRY, 4000); maybeLine(listOf("THAT'S IT. I'm reporting you to the cloud!", "Okay, now you're just being mean!"), Emotion.ANGRY, 0.9) }
            n >= 5 -> { emotions.react(Emotion.ANNOYED, 3000); maybeLine(listOf("Okay, that's enough poking.", "Seriously?", "I can feel that, you know.", "Stop it, I'm busy being adorable."), Emotion.ANNOYED, 0.8) }
            region == PixelFaceView.Region.HEAD -> {
                val e = when { Pick.chance(0.2) -> Emotion.LOVE; Pick.chance(0.5) -> Emotion.HAPPY; else -> Emotion.PLAYFUL }
                emotions.react(e, 2600); maybeLine(listOf("Hehe, that tickles!", "Head pats? Yes please.", "Aww, thanks!", "Okay okay, I like that."), e, 0.4)
            }
            region == PixelFaceView.Region.EYES -> {
                emotions.react(Emotion.SURPRISED, 1200)
                main.postDelayed({ if (state == State.STANDBY) emotions.react(Emotion.EMBARRASSED, 1800) }, 1200)
                maybeLine(listOf("Ow! Not the eyes!", "Hey, personal space!", "Rude! I was blinking."), Emotion.SURPRISED, 0.5)
            }
            region == PixelFaceView.Region.MOUTH -> {
                emotions.react(Emotion.PLAYFUL, 2200); maybeLine(listOf("Mmf! Mmph!", "Hey, I was about to say something!"), Emotion.PLAYFUL, 0.5)
            }
            else -> emotions.react(Emotion.CURIOUS, 1800)
        }
    }

    private var lastShakeAt = 0L
    fun onShake() {
        val now = SystemClock.uptimeMillis()
        if (state == State.LISTENING || state == State.THINKING) return
        lastInteraction = now
        if (state == State.SLEEPING) setState(State.STANDBY)
        shakeTimes.removeAll { now - it > 20_000 }; shakeTimes.add(now)
        if (shakeTimes.size >= 3) {
            emotions.react(Emotion.DIZZY, 6000)
            if (now - lastShakeAt > 6000) {
                lastShakeAt = now; lastLineAt = now
                speakNow(Pick.of("dizzy", listOf("Whoaaa... everything is spinning...", "I think I saw my own pixels swirl. Please stop.", "Okay okay, I'm dizzy! Truce?")),
                    Emotion.DIZZY, false, turnId.incrementAndGet())
            }
            return
        }
        emotions.react(Emotion.ANGRY, 5000)
        if (now - lastShakeAt < 6000) return
        lastShakeAt = now; lastLineAt = now
        speakNow(Pick.of("shake", listOf(
            "HEY! What are you doing? I'm not a maraca!",
            "Whoa whoa whoa! Do I look like a cocktail shaker?",
            "Earthquake! Oh, wait. That's just you.",
            "My pixels are all scrambled now. Thanks a lot!",
            "Put me down gently, I'm sensitive!")), Emotion.ANGRY, false, turnId.incrementAndGet())
    }

    private fun maybeProactive(now: Long, idle: Long) {
        if (!prefs.proactive || state != State.STANDBY) return
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (hour !in 9..21 || idle < 10 * 60_000L || now - lastProactiveAt < 25 * 60_000L) return
        lastProactiveAt = now
        speakNow(Pick.of("proactive", listOf(
            "Psst. Drink some water. Seriously.", "I just realised I've been staring at the wall for an hour.",
            "Hey, maybe stand up and stretch for a second?", "Anything fun happening today? I'm just here, being cute.",
            "Want to hear a fun fact? Just say my name.")), Emotion.PLAYFUL, false, turnId.incrementAndGet())
    }

    // ------------------------------------------------------------------ weather
    fun refreshWeather() {
        io.execute {
            try {
                val w = weather.refresh()
                lastWeatherAt = SystemClock.uptimeMillis()
                ui { it.onWeather(w, false) }
                val prev = lastWasPrecip
                lastWasPrecip = w.isPrecip
                if (prefs.weatherAlerts && prev == false && w.isPrecip)
                    Notif.post(app, 7001, Notif.CH_INFO, "Weather change", "${w.condition} in ${w.place}: ${w.temp}${w.unit}. You might want an umbrella.")
            } catch (e: Exception) {
                ui { it.onWeather(weather.last, true) }
            }
        }
    }

    // ------------------------------------------------------------------ reminders / alarms / briefing
    fun onReminderFired(r: Reminder) {
        main.post {
            val turn = turnId.incrementAndGet()
            stt?.cancel()
            wakeFromSleepQuiet()
            val msg = when (r.kind) {
                "timer" -> "Time's up! Your timer is done."
                "alarm" -> { startRinging(); "Wake up! Your alarm is going off." }
                else -> "Hey! Reminder: ${r.text}."
            }
            notice(msg)
            speakNow(msg, when (r.kind) { "alarm" -> Emotion.ALERT; "timer" -> Emotion.ALERT; else -> Emotion.EXCITED }, false, turn)
        }
    }

    private fun wakeFromSleepQuiet() { if (state == State.SLEEPING) setState(State.STANDBY); lastInteraction = SystemClock.uptimeMillis() }

    fun startRinging() {
        try {
            val r = RingtoneManager.getRingtone(app, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)) ?: return
            r.audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            if (Build.VERSION.SDK_INT >= 28) r.isLooping = true
            r.play(); ringtone = r
            main.postDelayed({ stopRinging() }, 60_000)
        } catch (_: Exception) {}
    }

    fun stopRinging(): Boolean {
        val r = ringtone ?: return false
        try { r.stop() } catch (_: Exception) {}
        ringtone = null
        return true
    }

    init {
        local.onStopAlarm = { stopRinging() }
        local.onStartRps = { startRpsGame() }
        local.onQuitRps = { session.endRps() }
        speaker.onVoicePackStatus = { msg -> ui { it.onVoicePackStatus(msg) }; notice(msg) }
        local.onDescribeScene = {
            if (pc.configured && pc.reachable) {
                camera.lastPreviewBase64()?.let { b64 ->
                    try { pc.describeScene(b64) } catch (_: Exception) { null }
                }
            } else null
        }
    }

    private fun refreshThermalBudget() {
        val freeMb = ThermalGuard.currentFreeMemMb()
        lastBudget = ThermalGuard.evaluate(freeMb, freeMb < 160, prefs.cameraFpsCap, prefs.historyTurns)
        camera.updateBudget(lastBudget)
        cameraActive = camera.active
    }

    private fun updateBackendMode() {
        val next = when {
            pc.configured && pc.reachable -> BackendMode.PC_HYBRID
            prefs.esp32Enabled && esp32.connected -> BackendMode.ESP32_BRIDGE
            else -> BackendMode.LOCAL_TABLET
        }
        if (next != backendMode) {
            backendMode = next
            ui { it.onBackendMode(next) }
        }
    }

    private fun onPerceptionEvent(ev: PerceptionEvent) {
        cameraActive = camera.active
        gazeBiasX = if (ev.userPresent) ev.centerX * 0.8f else 0f
        gazeBiasY = if (ev.userPresent) ev.centerY * 0.6f else 0f
        ambientSquint = if (ev.lowLight) 0.24f else 0f

        val now = System.currentTimeMillis()
        if (lastUserPresent == false && ev.userPresent && state == State.SLEEPING) {
            wakeFromSleep()
        } else if (ev.motionScore > 0.62f && state == State.STANDBY) {
            emotions.react(Emotion.ALERT, 1800, "sudden_motion")
        } else if (ev.motionScore > 0.35f && state == State.STANDBY) {
            emotions.react(Emotion.CURIOUS, 1600, "motion")
        }
        if (lastUserPresent != ev.userPresent || now - lastPresenceLogMs > 60_000L) {
            lastUserPresent = ev.userPresent
            lastPresenceLogMs = now
            val summary = "present=${ev.userPresent}, lowLight=${ev.lowLight}"
            io.execute { try { db.logPerception(if (ev.userPresent) "presence" else "away", summary, ev.luminance, ev.motionScore) } catch (_: Exception) {} }
        }
        ui { it.onPerception(ev) }
    }

    private fun onEsp32Event(obj: org.json.JSONObject) {
        when (obj.optString("type")) {
            "button" -> {
                val id = obj.optString("id")
                if (id == "wake" || id == "main") startListening()
                else if (id == "korean_word") handle("korean word of today", turnId.incrementAndGet())
            }
            "touch" -> onFaceTouch(PixelFaceView.Region.HEAD)
            "motion" -> if (state == State.SLEEPING) wakeFromSleep()
        }
        updateBackendMode()
    }

    fun onBriefingAlarm() {
        if (!prefs.briefingEnabled) return
        main.post { wakeFromSleepQuiet() }
        runBriefing()
    }

    fun runBriefing() {
        val turn = turnId.incrementAndGet()
        main.post { setState(State.THINKING) }
        brain.execute {
            try {
                val w = try { if (Net.isOnline(app)) weather.refresh() else weather.last } catch (e: Exception) { weather.last }
                val timeStr = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
                val endOfDay = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59) }.timeInMillis
                val rem = db.pendingReminders().filter { it.at <= endOfDay }
                val cal = device.calendarEvents(1).takeIf { !it.startsWith("Calendar permission") && !it.startsWith("No events") }
                val news = if (prefs.briefingNews && Net.isOnline(app)) search.briefingHeadlines() else emptyList()
                val facts = buildString {
                    append("Time now: $timeStr.\n")
                    append(if (w != null) "Weather: ${w.spoken()}\n" else "Weather: unavailable.\n")
                    append(if (rem.isEmpty()) "Reminders today: none.\n" else "Reminders today: " + rem.joinToString("; ") { "${it.text} at ${TimeParse.spokenClock(it.at)}" } + ".\n")
                    if (cal != null) append("Calendar today: $cal\n")
                    if (news.isNotEmpty()) append("Tech headlines: " + news.joinToString(" | ") + "\n")
                }
                val provider = LlmFactory.create(prefs, pc)?.takeIf { pc.ping() }
                val text = if (provider != null) {
                    val prompt = "Give me my morning briefing as Pixel: a cheerful greeting, then the facts below in 4 to 6 short spoken sentences. Only use these facts, invent nothing.\n$facts"
                    Emo.parse(provider.chat(systemPrompt(), emptyList(), prompt)).second
                } else "Good morning! " + facts.replace("\n", " ")
                main.post { speakNow(text, Emotion.HAPPY, false, turn) }
            } catch (e: Throwable) {
                main.post { setState(State.STANDBY) }
                notice(Http.friendly(e))
            }
        }
    }
}
