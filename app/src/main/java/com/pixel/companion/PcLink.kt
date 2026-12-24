package com.pixel.companion

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class PcReply(val handled: Boolean, val reply: String, val emotion: String, val confirm: Boolean = false)

/** An error the PC server itself reported. [message] is already worded for the user. */
class PcError(val code: Int, message: String) : java.io.IOException(message)

/**
 * Client for the "Pixel PC server" (`pixel_pc/pixel_server.py`) running on your computer.
 * v3 adds Android `NsdManager` (`_pixelcompanion._tcp.`) discovery alongside UDP broadcast,
 * `POST /pair` token pairing, `Authorization: Bearer` + `X-Pixel-Token` headers, and
 * structured `/rps` round reporting.
 */
class PcLink(private val prefs: Prefs) {
    @Volatile var reachable = false; private set
    @Volatile var pcName = ""; private set
    @Volatile var lastHeartbeatMs = 0L; private set
    @Volatile var lastLatencyMs = -1L; private set

    private val nsdDiscovered = CopyOnWriteArrayList<Pair<String, Int>>()
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.DiscoveryListener? = null

    val configured: Boolean get() = prefs.pcConfigured()

    private fun base() = "http://${prefs.pcHost.trim()}:${prefs.pcPort}"
    private fun hdr(): Map<String, String> {
        val tok = prefs.pcToken.trim()
        return if (tok.isBlank()) emptyMap()
        else mapOf("X-Pixel-Token" to tok, "Authorization" to "Bearer $tok")
    }

    /** Starts Android mDNS/NSD discovery for `_pixelcompanion._tcp.` (safe no-op if unavailable). */
    fun startNsdDiscovery(ctx: Context) {
        if (!prefs.nsdDiscoveryEnabled || nsdListener != null) return
        try {
            val mgr = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String?) {}
                override fun onServiceFound(service: NsdServiceInfo?) {
                    val info = service ?: return
                    try {
                        @Suppress("DEPRECATION")
                        mgr.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(si: NsdServiceInfo?, errorCode: Int) {}
                            override fun onServiceResolved(si: NsdServiceInfo?) {
                                val host = si?.host?.hostAddress ?: return
                                val port = if (si.port > 0) si.port else 8765
                                val entry = host to port
                                if (!nsdDiscovered.contains(entry)) nsdDiscovered.add(entry)
                            }
                        })
                    } catch (_: Exception) {}
                }
                override fun onServiceLost(service: NsdServiceInfo?) {}
                override fun onDiscoveryStopped(serviceType: String?) {}
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            }
            mgr.discoverServices("_pixelcompanion._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            nsdManager = mgr
            nsdListener = listener
        } catch (_: Exception) {}
    }

    fun stopNsdDiscovery() {
        try { nsdListener?.let { nsdManager?.stopServiceDiscovery(it) } } catch (_: Exception) {}
        nsdListener = null
        nsdManager = null
    }

    /** Exchanges a pairing code via `POST /pair` and saves the returned token in [Prefs]. */
    fun pair(code: String, deviceName: String = "Pixel Tablet"): String {
        val body = JSONObject().put("code", code.trim()).put("device_name", deviceName)
        val j = Http.postJson(base() + "/pair", emptyMap(), body, 8000, 0)
        val tok = j.optString("token").trim()
        if (!j.optBoolean("ok", false) || tok.isEmpty()) {
            throw PcError(401, j.optString("error", "Pairing rejected."))
        }
        prefs.pcToken = tok
        pcName = j.optString("name", pcName)
        reachable = true
        lastHeartbeatMs = System.currentTimeMillis()
        return "Paired with ${pcName.ifBlank { "your PC" }} (default model: ${j.optString("default_model", Prefs.DEFAULT_PC_OLLAMA_MODEL)})."
    }

    /** True if the server answers and accepts our token. */
    fun ping(): Boolean {
        if (!configured) { reachable = false; return false }
        val t0 = System.currentTimeMillis()
        return try {
            val j = Http.getJson(base() + "/ping", hdr(), 2500, 0)
            pcName = j.optString("name")
            reachable = true
            lastHeartbeatMs = System.currentTimeMillis()
            lastLatencyMs = lastHeartbeatMs - t0
            true
        } catch (e: Exception) {
            reachable = false
            false
        }
    }

    /** Lightweight heartbeat poll for hybrid auto-connect. */
    fun heartbeat(): Boolean {
        if (!configured) { reachable = false; return false }
        val t0 = System.currentTimeMillis()
        return try {
            val j = Http.getJson(base() + "/heartbeat", hdr(), 1800, 0)
            pcName = j.optString("name", pcName)
            reachable = j.optBoolean("ok", true)
            lastHeartbeatMs = System.currentTimeMillis()
            lastLatencyMs = lastHeartbeatMs - t0
            reachable
        } catch (_: Http.HttpError) {
            ping()
        } catch (_: Exception) {
            reachable = false
            false
        }
    }

    private inline fun <T> track(block: () -> T): T = try {
        block().also { reachable = true; lastHeartbeatMs = System.currentTimeMillis() }
    } catch (e: Http.HttpError) { reachable = true; throw PcError(e.code, explain(e)) }
    catch (e: Exception) { reachable = false; throw e }

    private fun explain(e: Http.HttpError): String {
        val server = try { JSONObject(e.body).optString("error") } catch (_: Exception) { "" }
        return when {
            e.code == 401 -> "The PC rejected my pairing code. Please check it in Settings."
            e.code == 403 -> "The PC only accepts connections from your home network."
            e.code == 429 -> "The PC is pausing me after wrong pairing codes. Wait a minute."
            server.isNotBlank() -> server
            else -> Http.friendly(e)
        }
    }

    fun test(): String {
        val j = Http.getJson(base() + "/ping", hdr(), 3000, 0)
        pcName = j.optString("name"); reachable = true; lastHeartbeatMs = System.currentTimeMillis()
        val caps = j.optJSONObject("features")
        val ai = if (caps?.optBoolean("ollama") == true) "ready (${caps.optString("ollama_model")})" else "Ollama not running"
        val ears = caps?.optString("whisper")?.takeIf { it.isNotBlank() && it != "false" }?.let { "ready ($it)" } ?: "not installed"
        val voice = if (caps?.optBoolean("tts") == true) "ready" else "not installed (run --setup on the PC)"
        val vision = if (caps?.optBoolean("vision") == true) "ready" else "optional"
        return "Connected to ${pcName.ifBlank { "your PC" }} (${j.optString("os")}).\nAI: $ai\nSpeech recognition: $ears\nNeural voice: $voice\nVision: $vision"
    }

    fun command(text: String, target: String = prefs.pcTarget): PcReply {
        val j = track { Http.postJson(base() + "/command", hdr(), JSONObject().put("text", text).put("target", target), 30_000, 0) }
        return PcReply(j.optBoolean("handled"), j.optString("reply"), j.optString("emotion", "happy"), j.optBoolean("confirm"))
    }

    fun action(action: String, arg: String): PcReply {
        val j = track { Http.postJson(base() + "/action", hdr(), JSONObject().put("action", action).put("arg", arg), 15_000, 0) }
        return PcReply(j.optBoolean("handled"), j.optString("reply"), j.optString("emotion", "happy"), j.optBoolean("confirm"))
    }

    fun chat(system: String, messages: List<Pair<String, String>>, model: String, cancelFlag: AtomicBoolean? = null): String {
        val arr = JSONArray(); messages.forEach { arr.put(JSONObject().put("role", it.first).put("content", it.second)) }
        val body = JSONObject().put("system", system).put("messages", arr)
        if (model.isNotBlank()) body.put("model", model)
        return track { Http.postJson(base() + "/chat", hdr(), body, 180_000, 0, cancelFlag).optString("text") }
    }

    fun describeScene(jpegBase64: String, prompt: String = "Describe briefly what you see in front of the tablet."): String {
        val body = JSONObject().put("image_b64", jpegBase64).put("prompt", prompt)
        return track { Http.postJson(base() + "/vision", hdr(), body, 60_000, 0).optString("description") }
    }

    fun generateKoreanWord(dateKey: String, level: String = "TOPIK II Level 3"): KoreanWordSeed? {
        return try {
            val j = track {
                Http.postJson(base() + "/korean_word", hdr(), JSONObject().put("date", dateKey).put("level", level), 25_000, 0)
            }
            val w = j.optString("word_kr").trim()
            if (w.isEmpty()) null else KoreanWordSeed(
                wordKr = w,
                romanization = j.optString("romanization").trim(),
                meaningEnNe = j.optString("meaning_en_ne").trim(),
                exampleKr = j.optString("example_kr").trim()
            )
        } catch (_: Exception) {
            null
        }
    }

    fun transcribe(wav: ByteArray, lang: String): String {
        val raw = track { Http.call("POST", base() + "/transcribe?lang=${Http.enc(lang)}", hdr(), wav, "audio/wav", 90_000, 0) }
        return JSONObject(String(raw, Charsets.UTF_8)).optString("text")
    }

    fun tts(text: String, emotion: Emotion, voiceOverride: String? = null): ByteArray = track {
        Http.postJsonForBytes(base() + "/tts", hdr(), JSONObject().put("text", text)
            .put("voice", voiceOverride ?: prefs.pcVoice)
            .put("emotion", emotion.tag).put("speed", prefs.speechRate.toDouble())
            .put("engine", prefs.pcEngine).put("kokoro_voice", prefs.pcKokoroVoice), 45_000, 0)
    }

    fun classifyRps(jpegBase64: String): RpsMove? {
        return try {
            val j = track { Http.postJson(base() + "/rps", hdr(), JSONObject().put("image_b64", jpegBase64), 25_000, 0) }
            RpsMove.fromTag(j.optString("gesture"))
        } catch (_: Exception) { null }
    }

    /** Reports a completed structured RPS round to the PC server and returns optional PC banter. */
    fun reportRpsRound(
        roundId: String,
        userMove: RpsMove,
        pixelMove: RpsMove,
        outcome: RpsOutcome,
        source: String,
        confidence: Float,
        score: RpsScore,
        language: String
    ): String? {
        if (!configured || !reachable) return null
        return try {
            val streak = JSONObject()
                .put("user_wins", score.userWins)
                .put("pixel_wins", score.pixelWins)
                .put("draws", score.draws)
                .put("current_streak", score.currentStreak)
                .put("best_streak", score.bestStreak)
                .put("last_winner", score.lastWinner)
            val body = JSONObject()
                .put("round_id", roundId)
                .put("user_move", userMove.name.lowercase())
                .put("pixel_move", pixelMove.name.lowercase())
                .put("outcome", outcome.name.lowercase())
                .put("source", source)
                .put("confidence", confidence.toDouble())
                .put("streak", streak)
                .put("language", language)
            val res = track { Http.postJson(base() + "/rps", hdr(), body, 6_000, 0) }
            res.optString("banter").takeIf { it.isNotBlank() }
        } catch (_: Exception) { null }
    }

    fun testVoice(): String {
        val bytes = tts("Hello! I'm Pixel.", Emotion.HAPPY)
        return "PC voice works (${bytes.size / 1024} KB of audio, ${if (bytes.size > 4 && bytes[0] == 'R'.code.toByte()) "WAV, offline Kokoro" else "MP3, Microsoft neural"})."
    }

    private var lastRediscover = 0L

    fun reconnect(): Boolean {
        if (!configured) return false
        if (heartbeat()) return true
        val now = System.currentTimeMillis()
        if (now - lastRediscover < 18_000) return false
        lastRediscover = now
        for ((host, port) in discover(1500)) {
            if (host == prefs.pcHost.trim() && port == prefs.pcPort) continue
            val oldHost = prefs.pcHost; val oldPort = prefs.pcPort
            prefs.pcHost = host; prefs.pcPort = port
            if (ping()) return true
            prefs.pcHost = oldHost; prefs.pcPort = oldPort
        }
        return false
    }

    fun shouldRoute(text: String): Boolean {
        if (!configured || !reachable) return false
        val t = text.lowercase()
        val tablet = Regex("\\b(tablet|this device|this tablet)\\b").containsMatchIn(t)
        return when (prefs.pcTarget) {
            "pc" -> !tablet
            "tablet" -> false
            else -> mentionsPc(t) && !tablet
        }
    }

    fun mentionsPc(text: String) = Regex("\\b(pc|computer|laptop|desktop|mac|macbook|windows)\\b").containsMatchIn(text.lowercase())

    /** Combines NSD mDNS results with UDP broadcast fallback on port 8766. */
    fun discover(waitMs: Int = 2500): List<Pair<String, Int>> {
        val found = LinkedHashMap<String, Int>()
        for ((h, p) in nsdDiscovered) found[h] = p
        try {
            DatagramSocket().use { s ->
                s.broadcast = true; s.soTimeout = 500
                val msg = "PIXEL_DISCOVER".toByteArray()
                s.send(DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), 8766))
                val end = System.currentTimeMillis() + waitMs
                val buf = ByteArray(512)
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size); s.receive(p)
                        val j = JSONObject(String(p.data, 0, p.length))
                        found[p.address.hostAddress ?: continue] = j.optInt("port", 8765)
                    } catch (_: java.net.SocketTimeoutException) {} catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
        return found.map { it.key to it.value }
    }
}
