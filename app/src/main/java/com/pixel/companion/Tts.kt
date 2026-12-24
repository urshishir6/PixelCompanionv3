package com.pixel.companion

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pixel's voice. The PC's free neural voice (Microsoft voices via edge-tts) is synthesised sentence-by-sentence: while sentence N is
 * playing, sentence N+1 is already downloading, so speech starts after the first short sentence instead of after the
 * whole reply. If the PC voice fails or the PC is off, the Android built-in voice takes over mid-reply.
 * stop() interrupts instantly, which is what makes "Hey Pixel" barge-in work.
 */
class Speaker(private val ctx: Context, private val prefs: Prefs, private val pc: PcLink) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val gen = AtomicInteger()

    @Volatile var speaking = false; private set
    /** Spoken-friendly description of the last cloud-voice problem, or null. */
    @Volatile var lastError: String? = null; private set
    /** Human-readable status of on-device voice pack availability (especially Nepali ne-NP). */
    @Volatile var voicePackStatus: String = "checking..."; private set
    var onVoicePackStatus: ((String) -> Unit)? = null

    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var initStarted = false
    private val initLatch = CountDownLatch(1)
    @Volatile private var localLatch: CountDownLatch? = null
    @Volatile private var playLatch: CountDownLatch? = null
    @Volatile private var player: MediaPlayer? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { }

    private class Run(val id: Int, val started: AtomicBoolean = AtomicBoolean(false))

    fun speak(text: String, emotion: Emotion, forceLocal: Boolean, onStart: () -> Unit, onDone: () -> Unit) {
        val run = Run(gen.incrementAndGet())
        halt()
        lastError = null
        speaking = true
        SoundFx.setDucked(true)
        requestFocus()
        thread(name = "pixel-tts") {
            try {
                if (!forceLocal && cloudReady()) cloudSpeak(text, emotion, run, onStart) else localSpeak(text, emotion, run, onStart)
            } catch (e: Exception) {
                lastError = "I couldn't speak that out loud."
            } finally {
                if (gen.get() == run.id) { speaking = false; SoundFx.setDucked(false); abandonFocus(); main.post(onDone) }
            }
        }
    }

    fun stop() { gen.incrementAndGet(); speaking = false; SoundFx.setDucked(false); halt(); abandonFocus() }

    fun shutdown() { stop(); main.post { try { tts?.shutdown() } catch (_: Exception) {}; tts = null; ttsReady = false; initStarted = false } }

    private fun halt() {
        try { player?.stop() } catch (_: Exception) {}
        playLatch?.countDown(); localLatch?.countDown()
        try { tts?.stop() } catch (_: Exception) {}
    }

    private fun fire(run: Run, onStart: () -> Unit) { if (run.started.compareAndSet(false, true)) main.post(onStart) }

    @Volatile private var pcBlockedUntil = 0L
    fun resetPcBlock() { pcBlockedUntil = 0L }

    /** The PC voice is used when paired, reachable and not recently broken. Otherwise the Android voice speaks. */
    private fun cloudReady(): Boolean = pc.configured && pc.reachable && System.currentTimeMillis() > pcBlockedUntil

    // ---------------- cloud ----------------
    private fun cloudSpeak(text: String, emotion: Emotion, run: Run, onStart: () -> Unit) {
        val chunks = Chunker.split(text)
        if (chunks.isEmpty()) return
        val q = LinkedBlockingQueue<Any>()
        val end = Any()
        val producer = thread(name = "pixel-tts-fetch") {
            try {
                for (c in chunks) { if (gen.get() != run.id) break; q.put(fetch(c, emotion)) }
                q.put(end)
            } catch (e: InterruptedException) {
            } catch (e: Exception) { q.put(e) }
        }
        var played = 0
        try {
            while (gen.get() == run.id) {
                val item = q.poll(500, TimeUnit.MILLISECONDS) ?: continue
                if (item === end) break
                if (item is File) { fire(run, onStart); play(item, run.id); item.delete(); played++ }
                else if (item is Exception) {
                    if (item is PcError) pcBlockedUntil = System.currentTimeMillis() + 60_000L   // e.g. voice package missing: don't retry every sentence
                    lastError = "PC voice problem: " + Http.friendly(item) + " Using the tablet voice for now."
                    localSpeak(chunks.drop(played).joinToString(" "), emotion, run, onStart)
                    break
                }
            }
        } finally {
            producer.interrupt()
            while (true) { val x = q.poll() ?: break; if (x is File) x.delete() }
        }
    }

    private fun resolvePcVoiceForText(text: String): String {
        if (containsDevanagari(text)) {
            return if (prefs.pcVoice.equals("ne-NP-SagarNeural", ignoreCase = true)) "ne-NP-SagarNeural" else "ne-NP-HemkalaNeural"
        }
        return prefs.pcVoice
    }

    private fun fetch(text: String, emotion: Emotion): File {
        val voice = resolvePcVoiceForText(text)
        val bytes = pc.tts(text, emotion, voice)
        val wav = bytes.size > 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte()   // Kokoro returns WAV, edge-tts MP3
        val f = File(ctx.cacheDir, "tts_${System.nanoTime()}.${if (wav) "wav" else "mp3"}")
        f.writeBytes(bytes)
        return f
    }

    private fun play(f: File, myGen: Int) {
        val latch = CountDownLatch(1); playLatch = latch
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { latch.countDown() }
            mp.setOnErrorListener { _, _, _ -> latch.countDown(); true }
            mp.prepare()
            if (gen.get() != myGen) return
            player = mp
            mp.start()
            latch.await(180, TimeUnit.SECONDS)
        } finally {
            player = null
            try { mp.release() } catch (_: Exception) {}
        }
    }

    // ---------------- local (Android TextToSpeech, works offline) ----------------
    private fun ensureTts(): TextToSpeech? {
        main.post {
            if (!initStarted) {
                initStarted = true
                tts = TextToSpeech(ctx.applicationContext) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (ttsReady) tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { localLatch?.countDown() }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { localLatch?.countDown() }
                        override fun onError(utteranceId: String?, errorCode: Int) { localLatch?.countDown() }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) { localLatch?.countDown() }
                    })
                    initLatch.countDown()
                }
            }
        }
        initLatch.await(6, TimeUnit.SECONDS)
        return if (ttsReady) tts else null
    }

    private fun localSpeak(text: String, emotion: Emotion, run: Run, onStart: () -> Unit) {
        val t = ensureTts() ?: run { lastError = "This tablet has no text-to-speech engine installed."; return }
        val requestedTag = when {
            containsDevanagari(text) -> "ne-NP"
            containsHangul(text) -> "ko-KR"
            else -> prefs.language.ifBlank { "en-US" }
        }
        applyLocaleWithFallback(t, requestedTag)
        val (pitch, rate) = when (emotion) {
            Emotion.EXCITED, Emotion.SURPRISED -> 1.25f to 1.12f
            Emotion.HAPPY, Emotion.PLAYFUL -> 1.15f to 1.03f
            Emotion.SAD -> 0.9f to 0.88f
            Emotion.SLEEPY -> 0.85f to 0.8f
            Emotion.ANGRY -> 0.85f to 1.15f
            Emotion.ANNOYED -> 0.95f to 1.0f
            Emotion.WARM, Emotion.PROUD -> 1.08f to 0.96f
            Emotion.FOCUSED -> 1.0f to 1.02f
            Emotion.ALERT -> 1.2f to 1.1f
            Emotion.RETRY_ERROR -> 0.92f to 0.95f
            Emotion.SMUG -> 1.04f to 0.96f
            Emotion.SHOCKED -> 1.32f to 1.18f
            Emotion.SULKING -> 0.82f to 0.82f
            Emotion.HYPED -> 1.28f to 1.16f
            else -> 1.1f to 1.0f
        }
        t.setPitch(pitch); t.setSpeechRate(rate * prefs.speechRate)
        for (chunk in Chunker.split(text)) {
            if (gen.get() != run.id) return
            val latch = CountDownLatch(1); localLatch = latch
            fire(run, onStart)
            t.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, "u${System.nanoTime()}")
            latch.await(60, TimeUnit.SECONDS)
        }
    }


    private fun containsDevanagari(s: String): Boolean = s.any { it in '\u0900'..'\u097F' }
    private fun containsHangul(s: String): Boolean = s.any { it in '\uAC00'..'\uD7A3' || it in '\u3130'..'\u318F' }

    private fun applyLocaleWithFallback(t: TextToSpeech, tag: String) {
        val candidates = ArrayList<Locale>()
        candidates += Locale.forLanguageTag(tag)
        if (tag.startsWith("ne", ignoreCase = true)) {
            candidates += Locale("ne", "NP")
            candidates += Locale("ne")
            if (prefs.preferNepaliFallback) candidates += Locale("hi", "IN")
        }
        candidates += Locale.forLanguageTag(prefs.language.ifBlank { "en-US" })
        candidates += Locale.US
        for (loc in candidates) {
            try {
                val res = t.isLanguageAvailable(loc)
                if (res >= TextToSpeech.LANG_AVAILABLE) {
                    t.setLanguage(loc)
                    val msg = if (tag.startsWith("ne", ignoreCase = true) && !loc.language.equals("ne", ignoreCase = true)) {
                        "Nepali voice pack missing — using ${loc.displayName} fallback. Install Nepali in Android TTS Settings."
                    } else {
                        "Voice ready (${loc.toLanguageTag()})"
                    }
                    voicePackStatus = msg
                    if (tag.startsWith("ne", ignoreCase = true) && !loc.language.equals("ne", ignoreCase = true)) {
                        main.post { onVoicePackStatus?.invoke(msg) }
                    }
                    return
                }
            } catch (_: Exception) {}
        }
        voicePackStatus = "Requested voice ($tag) unavailable on this tablet."
    }

    /** Reports whether Nepali (ne-NP) TTS is available on this device without blocking UI. */
    fun checkNepaliVoice(): String {
        val t = ensureTts() ?: return "No Android TTS engine installed on this tablet."
        val ne = t.isLanguageAvailable(Locale("ne", "NP"))
        return when {
            ne >= TextToSpeech.LANG_AVAILABLE -> "Nepali (ne-NP) voice pack is installed and ready."
            ne == TextToSpeech.LANG_MISSING_DATA -> "Nepali voice pack data is missing. Download it in Android Settings > Text-to-speech."
            else -> "Nepali (ne-NP) is not supported by the current TTS engine. Pixel will fall back to PC edge-tts (ne-NP-HemkalaNeural) or Hindi (hi-IN)."
        }
    }

    // ---------------- audio focus: other music ducks while Pixel talks ----------------
    @Suppress("DEPRECATION")
    private fun requestFocus() { try { audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) } catch (_: Exception) {} }
    @Suppress("DEPRECATION")
    private fun abandonFocus() { try { audio.abandonAudioFocus(focusListener) } catch (_: Exception) {} }
}

/** A short synthesized two-note chirp (no asset files) played when Pixel wakes. */
object Sounds {
    fun chirp(ctx: Context, up: Boolean) {
        thread(name = "pixel-chirp") {
            try {
                val rate = 22050
                val notes = if (up) doubleArrayOf(740.0, 1109.0) else doubleArrayOf(1109.0, 740.0)
                val per = rate * 70 / 1000
                val pcm = ShortArray(per * notes.size)
                for ((n, f) in notes.withIndex()) for (i in 0 until per) {
                    val env = sin(PI * i / per)                       // soft fade in/out, no clicks
                    pcm[n * per + i] = (sin(2 * PI * f * i / rate) * env * 0.22 * Short.MAX_VALUE).toInt().toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(pcm.size * 1000L / rate + 80)
                track.release()
            } catch (_: Exception) {}
        }
    }
}
