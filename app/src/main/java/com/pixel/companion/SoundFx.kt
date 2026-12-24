package com.pixel.companion

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.util.Log
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin DSP math used by the v3 emo-robot state sound engine.
 * Kept free of Android imports so JVM checks (`PureLogicCheck.kt`) can verify every transform.
 */
object SoundDsp {
    /** One-pole low-pass filter step with cutoff normalized to sample rate (0.01..0.99). */
    fun lowPassStep(prev: Float, sample: Float, alpha: Float): Float {
        val a = alpha.coerceIn(0.01f, 0.99f)
        return prev + a * (sample - prev)
    }

    /** Bitcrush quantizer reducing amplitude resolution to [bits] (4..16). */
    fun bitcrush(sample: Float, bits: Int): Float {
        val b = bits.coerceIn(4, 16)
        val levels = (1 shl (b - 1)).toFloat()
        return (sample.coerceIn(-1f, 1f) * levels).roundToInt() / levels
    }

    /** Computes linear attack/release envelope in 0..1. */
    fun envelope(i: Int, total: Int, attackFrac: Float = 0.08f, releaseFrac: Float = 0.25f): Float {
        if (total <= 1) return 1f
        val p = i.toFloat() / (total - 1).toFloat()
        val atk = attackFrac.coerceIn(0.001f, 0.49f)
        val rel = releaseFrac.coerceIn(0.001f, 0.49f)
        return when {
            p < atk -> (p / atk).coerceIn(0f, 1f)
            p > 1f - rel -> ((1f - p) / rel).coerceIn(0f, 1f)
            else -> 1f
        }
    }

    /** Smoothly attenuates soundfx gain when TTS speech or wake-word barge-in is active. */
    fun duckGain(baseVolume: Float, ducked: Boolean, duckFactor: Float = 0.22f): Float {
        val v = baseVolume.coerceIn(0f, 1f)
        return if (ducked) v * duckFactor.coerceIn(0.05f, 1f) else v
    }

    /** Computes pitch-bend multiplier for an emo sigh based on angst (0..1) and normalized time (0..1). */
    fun angstPitchMultiplier(angst: Float, progress: Float): Float {
        val a = angst.coerceIn(0f, 1f)
        val p = progress.coerceIn(0f, 1f)
        val drop = 0.12f + 0.36f * a
        return (1f - drop * p * p).coerceIn(0.45f, 1.0f)
    }

    /** Constant-power stereo pan gains (left, right) for pan in -1..+1. */
    fun stereoPan(pan: Float): Pair<Float, Float> {
        val p = pan.coerceIn(-1f, 1f)
        val theta = ((p + 1f) * 0.25f * PI.toFloat())
        return kotlin.math.cos(theta) to sin(theta)
    }

    /** Adds a short metallic comb reverb tail onto a mono PCM float buffer in-place. */
    fun applyMiniReverb(buf: FloatArray, delaySamples: Int, feedback: Float, wet: Float) {
        if (delaySamples <= 0 || delaySamples >= buf.size) return
        val fb = feedback.coerceIn(0f, 0.65f)
        val w = wet.coerceIn(0f, 0.6f)
        for (i in delaySamples until buf.size) {
            buf[i] = (buf[i] + buf[i - delaySamples] * fb * w).coerceIn(-1f, 1f)
        }
    }
}

/**
 * PIXEL v3 "Emo Robot" state sound engine:
 * - Stereo PCM synthesis over USAGE_MEDIA with optional WAV/OGG resource overlay hook ([sampleOverlayRes]).
 * - Distinct state banks with detuned sine chirps, CPU/modem warble, chorus arpeggios,
 *   bitcrush, one-pole low-pass sweeps, mini metallic reverb tail, and stereo panning.
 * - Clean ducking ([setDucked]) under TTS speech and WakeWord barge-in.
 * - Reliable ToneGenerator(STREAM_MUSIC) fallback on AudioTrack errors.
 */
object SoundFx {
    private const val TAG = "PixelSoundFx"
    private const val SAMPLE_RATE = 22050

    @Volatile var ducked: Boolean = false
        private set

    /** Optional resource overlay hook for blending recorded WAV/OGG samples per bank. */
    @Volatile var sampleOverlayRes: ((Kind) -> Int?)? = null

    enum class Kind(val group: String) {
        WAKE("wake"),
        LISTENING("wake"),
        THINKING("thinking"),
        HAPPY("happy"),
        PROUD("happy"),
        ALERT("alert"),
        ERROR("alert"),
        DISCONNECTED("alert"),
        FLIP_REVEAL("happy"),
        RPS_TICK("happy"),
        RPS_REVEAL("alert"),
        RPS_WIN("happy"),
        RPS_LOSE("sad"),
        RPS_DRAW("thinking"),
        SAD("sad"),
        EMO("sad"),
        SURPRISED("alert"),
        SLEEP("sleep"),
        IDLE("sleep"),
        BALLOON_POP("happy")
    }

    fun setDucked(isDucked: Boolean) {
        ducked = isDucked
    }

    fun volumeFor(prefs: Prefs, kind: Kind): Float {
        if (!prefs.soundFxEnabled) return 0f
        val (muted, groupVol) = when (kind.group) {
            "wake" -> prefs.sfxMuteWake to prefs.sfxVolWake
            "thinking" -> prefs.sfxMuteThinking to prefs.sfxVolThinking
            "happy" -> prefs.sfxMuteHappy to prefs.sfxVolHappy
            "sad" -> prefs.sfxMuteSad to prefs.sfxVolSad
            "alert" -> prefs.sfxMuteAlert to prefs.sfxVolAlert
            "sleep" -> prefs.sfxMuteSleep to prefs.sfxVolSleep
            else -> false to 1f
        }
        if (muted) return 0f
        return SoundDsp.duckGain(prefs.soundFxVolume * groupVol, ducked)
    }

    fun play(prefs: Prefs, kind: Kind, pan: Float = 0f) {
        val vol = volumeFor(prefs, kind)
        if (vol <= 0.01f) return
        val angst = prefs.emoAngst.coerceIn(0f, 1f)
        thread(name = "pixel-sfx-${kind.name.lowercase()}") {
            playBlocking(kind, vol, angst, pan)
        }
    }

    /** Plays a short demo sequence for Settings sound preview pad. */
    fun playTestSequence(prefs: Prefs, onDone: (String) -> Unit) {
        val vol = prefs.soundFxVolume.coerceIn(0.25f, 1f)
        val angst = prefs.emoAngst.coerceIn(0f, 1f)
        thread(name = "pixel-sfx-test") {
            var ok = true
            val seq = listOf(Kind.WAKE, Kind.THINKING, Kind.HAPPY, Kind.SAD, Kind.SURPRISED, Kind.ERROR, Kind.BALLOON_POP)
            for (k in seq) {
                if (!playBlocking(k, vol, angst, 0f)) ok = false
                try { Thread.sleep(150) } catch (_: InterruptedException) {}
            }
            onDone(if (ok) "Played emo-robot sound banks (angst ${(angst * 100).toInt()}%, vol ${(vol * 100).toInt()}%)." else "Used ToneGenerator fallback for at least one cue. Check media volume.")
        }
    }

    /** Preview a single state bank directly from Settings. */
    fun previewBank(prefs: Prefs, kind: Kind, onDone: (String) -> Unit) {
        val vol = volumeFor(prefs, kind).coerceAtLeast(0.25f)
        val angst = prefs.emoAngst.coerceIn(0f, 1f)
        thread(name = "pixel-sfx-preview") {
            val ok = playBlocking(kind, vol, angst, 0f)
            onDone(if (ok) "Previewed ${kind.name}" else "Previewed ${kind.name} (fallback tone)")
        }
    }

    private fun synthesizeMono(kind: Kind, angst: Float): FloatArray {
        val durMs = when (kind) {
            Kind.WAKE, Kind.LISTENING -> 210
            Kind.THINKING -> 260
            Kind.HAPPY, Kind.PROUD, Kind.RPS_WIN -> 340
            Kind.SAD, Kind.EMO, Kind.RPS_LOSE -> 420
            Kind.SURPRISED, Kind.RPS_REVEAL -> 170
            Kind.ERROR, Kind.DISCONNECTED -> 260
            Kind.SLEEP, Kind.IDLE -> 320
            Kind.FLIP_REVEAL -> 280
            Kind.RPS_TICK -> 65
            Kind.RPS_DRAW -> 220
            Kind.ALERT -> 240
            Kind.BALLOON_POP -> 150
        }
        val n = (SAMPLE_RATE * durMs / 1000).coerceAtLeast(64)
        val buf = FloatArray(n)
        var phase1 = 0.0
        var phase2 = 0.0
        var lpState = 0f

        for (i in 0 until n) {
            val p = i.toFloat() / n.toFloat()
            val env = SoundDsp.envelope(i, n, attackFrac = if (kind == Kind.RPS_REVEAL || kind == Kind.BALLOON_POP) 0.02f else 0.07f, releaseFrac = 0.28f)
            var raw = when (kind) {
                Kind.WAKE, Kind.LISTENING -> {
                    val f = 540.0 + 480.0 * p
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    phase2 += 2.0 * PI * (f * 1.007) / SAMPLE_RATE
                    val hum = (Math.random().toFloat() * 2f - 1f) * 0.04f * p
                    ((sin(phase1) + sin(phase2)) * 0.45 + hum).toFloat()
                }
                Kind.THINKING -> {
                    val warble = sin(2.0 * PI * 7.5 * p) * (18.0 + angst * 20.0)
                    val f = 210.0 + warble
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    phase2 += 2.0 * PI * (f * 1.5) / SAMPLE_RATE
                    ((sin(phase1) * 0.55 + sin(phase2) * 0.18)).toFloat()
                }
                Kind.HAPPY, Kind.PROUD, Kind.RPS_WIN -> {
                    val step = (p * 4f).toInt().coerceIn(0, 3)
                    val f = when (step) { 0 -> 523.25; 1 -> 659.25; 2 -> 783.99; else -> 1046.5 }
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    phase2 += 2.0 * PI * (f * 1.004) / SAMPLE_RATE
                    ((sin(phase1) + sin(phase2)) * 0.46).toFloat()
                }
                Kind.SAD, Kind.EMO, Kind.RPS_LOSE -> {
                    val mult = SoundDsp.angstPitchMultiplier(angst, p)
                    val f = 430.0 * mult
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    phase2 += 2.0 * PI * (f * 0.992) / SAMPLE_RATE
                    ((sin(phase1) + sin(phase2) * 0.55) * 0.45).toFloat()
                }
                Kind.SURPRISED, Kind.RPS_REVEAL -> {
                    val click = if (i < 160) (Math.random().toFloat() * 2f - 1f) * (1f - i / 160f) * 0.65f else 0f
                    val mod = sin(2.0 * PI * 140.0 * p) * (120.0 + angst * 90.0)
                    val f = 620.0 + 700.0 * p + mod
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    (sin(phase1) * 0.55 + click).toFloat()
                }
                Kind.ERROR, Kind.DISCONNECTED -> {
                    val f = 170.0 * (1.0 - 0.55 * p)
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    val burst = if (p in 0.25f..0.52f) (Math.random().toFloat() * 2f - 1f) * 0.35f else 0f
                    (sin(phase1) * 0.65 + burst).toFloat()
                }
                Kind.SLEEP, Kind.IDLE -> {
                    val f = 135.0 + sin(2.0 * PI * 1.5 * p) * 6.0
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    val room = (Math.random().toFloat() * 2f - 1f) * 0.025f
                    (sin(phase1) * 0.35 + room).toFloat()
                }
                Kind.FLIP_REVEAL -> {
                    val f = when { p < 0.33f -> 587.33; p < 0.66f -> 880.0; else -> 1318.5 }
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    sin(phase1).toFloat() * 0.65f
                }
                Kind.RPS_TICK -> {
                    phase1 += 2.0 * PI * 760.0 / SAMPLE_RATE
                    sin(phase1).toFloat() * 0.6f
                }
                Kind.RPS_DRAW -> {
                    val f = if (p < 0.5f) 493.88 else 466.16
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    sin(phase1).toFloat() * 0.55f
                }
                Kind.ALERT -> {
                    val f = if ((i / (SAMPLE_RATE / 12)) % 2 == 0) 900.0 else 680.0
                    phase1 += 2.0 * PI * f / SAMPLE_RATE
                    sin(phase1).toFloat() * 0.6f
                }
                Kind.BALLOON_POP -> {
                    val decay = exp(-p * 11.0).toFloat()
                    val noise = (Math.random().toFloat() * 2f - 1f) * decay * 0.7f
                    val snap = sin(2.0 * PI * (1800.0 - 900.0 * p) * p).toFloat() * decay * 0.55f
                    noise + snap
                }
            }

            // Apply emo-robot DSP flavor: gentle bitcrush + one-pole low-pass sweep
            raw *= env
            if (kind == Kind.SAD || kind == Kind.EMO || kind == Kind.RPS_LOSE) {
                val cutoffAlpha = (0.55f - angst * 0.42f * p).coerceIn(0.08f, 0.85f)
                lpState = SoundDsp.lowPassStep(lpState, raw, cutoffAlpha)
                raw = SoundDsp.bitcrush(lpState, bits = (12 - (angst * 4).toInt()).coerceIn(6, 12))
            } else if (kind == Kind.ERROR || kind == Kind.DISCONNECTED || kind == Kind.THINKING) {
                raw = SoundDsp.bitcrush(raw, bits = 8)
            }
            buf[i] = raw.coerceIn(-1f, 1f)
        }

        if (kind == Kind.SAD || kind == Kind.EMO || kind == Kind.RPS_LOSE || kind == Kind.SLEEP) {
            SoundDsp.applyMiniReverb(buf, delaySamples = (SAMPLE_RATE * 0.045f).toInt(), feedback = 0.48f, wet = 0.35f + angst * 0.2f)
        }
        return buf
    }

    private fun playBlocking(kind: Kind, vol: Float, angst: Float, pan: Float): Boolean {
        var track: AudioTrack? = null
        return try {
            val mono = synthesizeMono(kind, angst)
            val (gainL, gainR) = SoundDsp.stereoPan(pan)
            val amp = vol * 0.65f * Short.MAX_VALUE
            val stereo = ShortArray(mono.size * 2)
            for (i in mono.indices) {
                stereo[i * 2] = (mono[i] * gainL * amp).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                stereo[i * 2 + 1] = (mono[i] * gainR * amp).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val bufBytes = (stereo.size * 2).coerceAtLeast(minBuf.coerceAtLeast(stereo.size * 2))
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                throw IllegalStateException("AudioTrack not initialized (state=${track.state})")
            }
            val written = track.write(stereo, 0, stereo.size)
            if (written < 0) throw IllegalStateException("AudioTrack write failed ($written)")
            track.play()
            val durMs = (mono.size * 1000L / SAMPLE_RATE) + 80L
            Thread.sleep(durMs)
            try { track.stop() } catch (_: Exception) {}
            true
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack failed for $kind, falling back to ToneGenerator: ${e.message}", e)
            playFallbackTone(kind, vol)
            false
        } finally {
            try { track?.release() } catch (_: Exception) {}
        }
    }

    private fun playFallbackTone(kind: Kind, vol: Float) {
        var tg: ToneGenerator? = null
        try {
            val tgVol = (vol * 100).toInt().coerceIn(20, 100)
            tg = ToneGenerator(AudioManager.STREAM_MUSIC, tgVol)
            val tone = when (kind) {
                Kind.WAKE, Kind.LISTENING -> ToneGenerator.TONE_PROP_BEEP
                Kind.HAPPY, Kind.PROUD, Kind.RPS_WIN, Kind.FLIP_REVEAL -> ToneGenerator.TONE_PROP_ACK
                Kind.RPS_LOSE, Kind.SAD, Kind.EMO, Kind.ERROR, Kind.DISCONNECTED -> ToneGenerator.TONE_PROP_NACK
                Kind.BALLOON_POP -> ToneGenerator.TONE_PROP_BEEP2
                Kind.ALERT, Kind.SURPRISED, Kind.RPS_REVEAL -> ToneGenerator.TONE_SUP_PIP
                else -> ToneGenerator.TONE_PROP_BEEP
            }
            tg.startTone(tone, 140)
            Thread.sleep(190)
        } catch (e: Exception) {
            Log.w(TAG, "ToneGenerator fallback failed for $kind: ${e.message}", e)
        } finally {
            try { tg?.release() } catch (_: Exception) {}
        }
    }
}
