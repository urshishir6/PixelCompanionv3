package com.pixel.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/** Where the offline speech model lives, plus download/import helpers. */
object ModelStore {
    const val URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
    fun dir(ctx: Context) = File(ctx.filesDir, "vosk-model")
    fun isInstalled(ctx: Context) = File(dir(ctx), "am").exists() && File(dir(ctx), "conf").exists()

    /** Downloads (~40 MB, one time) and unpacks the model. Blocking: call from a background thread. */
    fun download(ctx: Context, onProgress: (Int) -> Unit) {
        val tmp = File(ctx.cacheDir, "vosk-model.zip")
        val conn = URL(URL).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000; conn.readTimeout = 30_000
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLength.toLong()
            conn.inputStream.use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(32 * 1024); var done = 0L
                while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n
                    if (total > 0) onProgress((done * 90 / total).toInt()) }
            } }
        } finally { conn.disconnect() }
        tmp.inputStream().use { install(ctx, it) }
        tmp.delete()
        onProgress(100)
    }

    /** Unpacks a model zip (from download or a user-picked file), dropping the zip's top-level folder. */
    fun install(ctx: Context, zip: InputStream) {
        val out = dir(ctx)
        out.deleteRecursively(); out.mkdirs()
        val root = out.canonicalPath
        ZipInputStream(zip.buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val rel = e.name.substringAfter('/', "")
                if (rel.isEmpty()) continue
                val f = File(out, rel)
                if (!f.canonicalPath.startsWith(root)) throw SecurityException("Bad path in zip")   // zip-slip guard
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) } }
            }
        }
        if (!isInstalled(ctx)) { out.deleteRecursively(); throw java.io.IOException("That zip doesn't look like a Vosk model.") }
    }
}

/**
 * Strict offline wake word using Vosk speech recognition constrained to the exact configured
 * wake phrase ("hey pixel" / "pixel") and `[unk]` for everything else.
 *
 * When [Prefs.strictWakeWord] is enabled (default), matches exact whole-word boundaries only,
 * ignores `[unk]` / short noise bursts, enforces word-confidence checks when Vosk provides them,
 * and applies a 1.5 s cooldown debounce so ambient speech never triggers false wakes.
 */
class WakeWord(private val ctx: Context, private val prefs: Prefs, private val onWake: () -> Unit) {
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var service: SpeechService? = null
    @Volatile var running = false; private set
    @Volatile var error: String? = null; private set
    private var lastFire = 0L
    private var lastPartialHit = ""
    private var lastPartialCount = 0

    private val listener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) { check(hypothesis, "partial", isPartial = true) }
        override fun onResult(hypothesis: String?) { check(hypothesis, "text", isPartial = false) }
        override fun onFinalResult(hypothesis: String?) { check(hypothesis, "text", isPartial = false) }
        override fun onError(exception: Exception?) { error = "Wake word stopped: ${exception?.message ?: "audio error"}" }
        override fun onTimeout() {}
    }

    private fun configuredPhrase(): String =
        prefs.wakePhrase.trim().lowercase().replace(Regex("\\s+"), " ").ifBlank { "hey pixel" }

    private fun grammarJson(phrase: String): String {
        val arr = JSONArray()
        arr.put(phrase)
        if (phrase == "hey pixel") arr.put("pixel")
        else if (phrase.startsWith("hey ")) arr.put(phrase.removePrefix("hey ").trim())
        arr.put("[unk]")
        return arr.toString()
    }

    private fun strictRegex(phrase: String): Regex {
        val core = phrase.removePrefix("hey ").trim()
        return if (phrase == "hey pixel" || core == "pixel") {
            Regex("^(hey\\s+)?pixel$")
        } else {
            val escFull = Regex.escape(phrase).replace("\\ ", "\\s+")
            val escCore = Regex.escape(core).replace("\\ ", "\\s+")
            if (phrase.startsWith("hey ")) Regex("^(hey\\s+)?$escCore$")
            else Regex("^$escFull$")
        }
    }

    private fun hasAcceptableConfidence(obj: JSONObject, minConf: Double): Boolean {
        val words = obj.optJSONArray("result") ?: return true
        if (words.length() == 0) return true
        var sum = 0.0
        var count = 0
        for (i in 0 until words.length()) {
            val w = words.optJSONObject(i) ?: continue
            val wordText = w.optString("word").trim().lowercase()
            if (wordText.isEmpty() || wordText == "[unk]") return false
            val conf = w.optDouble("conf", -1.0)
            if (conf >= 0.0) {
                if (conf < 0.55) return false
                sum += conf
                count++
            }
        }
        return count == 0 || (sum / count) >= minConf
    }

    private fun matchesWake(rawSaid: String, phrase: String, strict: Boolean): Boolean {
        val said = rawSaid.trim().lowercase().replace(Regex("\\s+"), " ")
        if (said.isEmpty() || said == "[unk]" || said.contains("[unk]")) return false
        if (!strict) {
            val core = phrase.removePrefix("hey ").trim()
            return Regex("\\b(hey\\s+)?${Regex.escape(core)}\\b").containsMatchIn(said)
        }
        return said == phrase || strictRegex(phrase).matches(said)
    }

    private fun check(json: String?, key: String, isPartial: Boolean) {
        if (json == null) return
        val obj = try { JSONObject(json) } catch (_: Exception) { return }
        val said = obj.optString(key, "").trim()
        if (said.isEmpty()) {
            if (isPartial) { lastPartialHit = ""; lastPartialCount = 0 }
            return
        }
        val phrase = configuredPhrase()
        val strict = prefs.strictWakeWord
        if (!matchesWake(said, phrase, strict)) {
            if (isPartial) { lastPartialHit = ""; lastPartialCount = 0 }
            return
        }
        if (strict && !isPartial && !hasAcceptableConfidence(obj, minConf = 0.72)) {
            return
        }
        if (strict && isPartial) {
            // Require two consecutive matching partial frames so a brief noise spike doesn't fire.
            val norm = said.lowercase().replace(Regex("\\s+"), " ")
            if (norm == lastPartialHit) lastPartialCount++ else { lastPartialHit = norm; lastPartialCount = 1 }
            if (lastPartialCount < 2) return
        }
        val now = System.currentTimeMillis()
        if (now - lastFire > DEBOUNCE_MS) {
            lastFire = now
            lastPartialHit = ""
            lastPartialCount = 0
            onWake()
        }
    }

    @Synchronized fun start(): Boolean {
        if (running) return true
        error = null
        if (!ModelStore.isInstalled(ctx)) {
            error = "Download the offline wake-word model in Settings (40 MB, one time), or tap the mic to talk."
            return false
        }
        return try {
            if (model == null) { LibVosk.setLogLevel(LogLevel.WARNINGS); model = Model(ModelStore.dir(ctx).absolutePath) }
            val grammar = grammarJson(configuredPhrase())
            val rec = Recognizer(model, 16000.0f, grammar)
            val s = SpeechService(rec, 16000.0f)
            if (!s.startListening(listener)) throw java.io.IOException("microphone is busy")
            recognizer = rec; service = s; running = true
            lastPartialHit = ""; lastPartialCount = 0
            true
        } catch (e: Exception) {
            error = "Wake word failed: ${e.message ?: e.javaClass.simpleName}"
            closeService()
            false
        }
    }

    private fun closeService() {
        try { service?.stop() } catch (_: Exception) {}
        try { service?.shutdown() } catch (_: Exception) {}
        try { recognizer?.close() } catch (_: Exception) {}
        service = null; recognizer = null
    }

    @Synchronized fun stop() {
        if (!running && service == null) return
        closeService()
        running = false
    }

    @Synchronized fun release() {
        stop()
        try { model?.close() } catch (_: Exception) {}
        model = null
    }

    companion object {
        private const val DEBOUNCE_MS = 1500L
    }
}
