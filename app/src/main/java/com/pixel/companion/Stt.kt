package com.pixel.companion

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

interface SttCallback {
    fun onLevel(l: Float)
    /** error: null on success, else one of no_speech, no_recognizer, network, permission, audio, busy, other. */
    fun onResult(text: String?, error: String?)
}

interface Stt { fun listen(cb: SttCallback); fun cancel() }

/**
 * Uses the tablet's own SpeechRecognizer. PRIVACY NOTE: Android lets the installed recognizer decide
 * whether audio goes to the cloud (Google's usually does unless an offline language pack is installed).
 * That only ever happens after the wake word / a tap, for the single command.
 */
class AndroidStt(private val ctx: Context, private val prefs: Prefs) : Stt {
    private val main = Handler(Looper.getMainLooper())
    private var rec: SpeechRecognizer? = null

    private fun destroy() { try { rec?.destroy() } catch (_: Exception) {}; rec = null }

    override fun listen(cb: SttCallback) {
        main.post {
            destroy()
            if (!SpeechRecognizer.isRecognitionAvailable(ctx)) { cb.onResult(null, "no_recognizer"); return@post }
            val r = SpeechRecognizer.createSpeechRecognizer(ctx)
            rec = r
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) { cb.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onError(error: Int) {
                    val code = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no_speech"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "network"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
                        SpeechRecognizer.ERROR_AUDIO -> "audio"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy"
                        else -> "other"
                    }
                    main.post { destroy() }
                    cb.onResult(null, code)
                }
                override fun onResults(results: Bundle?) {
                    val l = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    main.post { destroy() }
                    cb.onResult(l?.firstOrNull(), if (l.isNullOrEmpty()) "no_speech" else null)
                }
            })
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.language)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 750L)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 650L)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
            try { r.startListening(i) } catch (e: Exception) { cb.onResult(null, "other") }
        }
    }

    override fun cancel() { main.post { try { rec?.cancel() } catch (_: Exception) {}; destroy() } }
}

/**
 * Records one command with energy-based voice-activity detection, then sends only that clip to Whisper on your
 * PC for transcription. Works with a user-selected microphone (see Settings > Microphone).
 */
class WhisperStt(private val ctx: Context, private val prefs: Prefs, private val pc: PcLink) : Stt {
    private val recorder = CommandRecorder(ctx, prefs)
    @Volatile private var cancelled = false

    override fun listen(cb: SttCallback) {
        cancelled = false
        thread(name = "pixel-stt") {
            val pcm = try { recorder.record { cb.onLevel(it) } } catch (e: Exception) { null }
            if (cancelled) return@thread
            if (pcm == null) { cb.onResult(null, if (recorder.failedToOpen) "audio" else "no_speech"); return@thread }
            try {
                val wav = Wav.wrap(pcm, 16000)
                val langParam = when {
                    prefs.language.startsWith("ne", ignoreCase = true) -> if (prefs.whisperAutoDetect) "" else "ne"
                    prefs.whisperAutoDetect && !prefs.language.startsWith("en", ignoreCase = true) -> ""
                    else -> prefs.language.substringBefore('-')
                }
                val text = pc.transcribe(wav, langParam).trim()
                if (cancelled) return@thread
                cb.onResult(text.ifEmpty { null }, if (text.isEmpty()) "no_speech" else null)
            } catch (e: Exception) {
                if (!cancelled) cb.onResult(null, "pc_down")
            }
        }
    }

    override fun cancel() { cancelled = true; recorder.cancel() }
}


/**
 * Hybrid STT: prefers Whisper on the PC when reachable; if PC disconnects or fails,
 * silently falls back to on-tablet Android SpeechRecognizer so the user is never blocked.
 */
class HybridStt(private val ctx: Context, private val prefs: Prefs, private val pc: PcLink) : Stt {
    @Volatile private var active: Stt? = null
    @Volatile private var cancelled = false

    override fun listen(cb: SttCallback) {
        cancelled = false
        if (pc.configured && pc.reachable) {
            val w = WhisperStt(ctx, prefs, pc)
            active = w
            w.listen(object : SttCallback {
                override fun onLevel(l: Float) = cb.onLevel(l)
                override fun onResult(text: String?, error: String?) {
                    if (cancelled) return
                    if (error == "pc_down" || error == "network") {
                        // Silent fallback to on-tablet recognizer
                        val a = AndroidStt(ctx, prefs)
                        active = a
                        a.listen(cb)
                    } else {
                        cb.onResult(text, error)
                    }
                }
            })
        } else {
            val a = AndroidStt(ctx, prefs)
            active = a
            a.listen(cb)
        }
    }

    override fun cancel() {
        cancelled = true
        active?.cancel()
    }
}

object Wav {
    fun wrap(pcm: ByteArray, rate: Int): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray()).put("fmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return b.array()
    }
}

/**
 * Voice-activity detection: tracks the noise floor, waits for speech (up to 4.5 s), and stops 0.75 s after the
 * speaker goes quiet (max 15 s) for snappy responses. Returns 16 kHz mono PCM, or null if nobody spoke.
 */
class CommandRecorder(private val ctx: Context, private val prefs: Prefs) {
    @Volatile private var cancelled = false
    @Volatile var failedToOpen = false; private set
    fun cancel() { cancelled = true }

    fun record(onLevel: (Float) -> Unit): ByteArray? {
        cancelled = false; failedToOpen = false
        val rate = 16000
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) { failedToOpen = true; return null }
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, max(minBuf, rate))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); failedToOpen = true; return null }
        if (prefs.micDeviceId != 0) {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == prefs.micDeviceId }?.let { rec.setPreferredDevice(it) }
        }
        val out = ByteArrayOutputStream()
        val frame = ShortArray(rate * 30 / 1000)
        val bytes = ByteArray(frame.size * 2)
        var noise = 400f
        var calibrated = 0
        var speechFrames = 0
        var started = false
        var silentMs = 0
        var elapsed = 0
        try {
            rec.startRecording()
            while (!cancelled && elapsed < 15_000) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) { failedToOpen = true; break }
                var sum = 0.0
                for (i in 0 until n) { val s = frame[i].toInt(); sum += (s * s).toDouble() }
                val rms = sqrt(sum / n).toFloat()
                elapsed += 30
                onLevel(min(1f, rms / 4000f))
                // Small calibration window so users speaking right after the wake chime aren't clipped.
                if (calibrated < 6) { noise = if (calibrated == 0) rms else min(noise, rms); calibrated++ }
                else if (!started) noise += (rms - noise) * 0.02f
                val threshold = min(3000f, max(520f, noise * 3f + 220f))
                for (i in 0 until n) { bytes[i * 2] = (frame[i].toInt() and 0xFF).toByte(); bytes[i * 2 + 1] = (frame[i].toInt() shr 8).toByte() }
                out.write(bytes, 0, n * 2)
                if (rms > threshold) { speechFrames++; silentMs = 0; if (speechFrames >= 2) started = true }
                else { if (started) silentMs += 30 else speechFrames = 0 }
                if (started && silentMs >= 750) break
                if (!started && elapsed >= 4500) return null
            }
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
        }
        return if (started && !cancelled) out.toByteArray() else null
    }
}
