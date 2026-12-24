import com.pixel.companion.*
import java.util.Calendar

private var fails = 0
private fun check(name: String, ok: Boolean, extra: String = "") { if (!ok) { fails++; println("FAIL $name $extra") } else println("ok   $name") }

fun main() {
    // durations
    check("10 min", TimeParse.duration("set a timer for 10 minutes")?.ms == 600_000L)
    check("1h30", TimeParse.duration("timer for 1 hour 30 minutes")?.ms == 5_400_000L)
    check("words", TimeParse.duration("a timer for twenty five minutes")?.ms == 1_500_000L)
    check("an hour", TimeParse.duration("in an hour")?.ms == 3_600_000L)
    check("half hour", TimeParse.duration("half an hour")?.ms == 1_800_000L)
    check("45 sec", TimeParse.duration("45 seconds")?.ms == 45_000L)
    check("none", TimeParse.duration("what is the weather") == null)
    check("spoken", TimeParse.spokenDuration(5_400_000) == "1 hour and 30 minutes", TimeParse.spokenDuration(5_400_000))

    // clock: fixed "now" = 2026-12-09 15:00 local
    val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 9, 15, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    fun hm(ms: Long?): String { if (ms == null) return "null"; val c = Calendar.getInstance().apply { timeInMillis = ms }; return "${c.get(Calendar.DAY_OF_MONTH)} ${c.get(Calendar.HOUR_OF_DAY)}:${c.get(Calendar.MINUTE)}" }
    check("8 pm", hm(TimeParse.clock("remind me to study at 8 PM", now)) == "9 20:0", hm(TimeParse.clock("remind me to study at 8 PM", now)))
    check("8 p.m.", hm(TimeParse.clock("at 8 p.m.", now)) == "9 20:0", hm(TimeParse.clock("at 8 p.m.", now)))
    check("7:30 am next day", hm(TimeParse.clock("at 7:30 am", now)) == "10 7:30", hm(TimeParse.clock("at 7:30 am", now)))
    check("at 8 ambiguous -> 8pm today", hm(TimeParse.clock("at 8", now)) == "9 20:0", hm(TimeParse.clock("at 8", now)))
    check("at 4 ambiguous -> 4pm today", hm(TimeParse.clock("at 4", now)) == "9 16:0", hm(TimeParse.clock("at 4", now)))
    check("tomorrow at 7", hm(TimeParse.clock("tomorrow at 7", now)) == "10 7:0", hm(TimeParse.clock("tomorrow at 7", now)))
    check("20:15", hm(TimeParse.clock("at 20:15", now)) == "9 20:15", hm(TimeParse.clock("at 20:15", now)))
    check("noon", hm(TimeParse.clock("at noon", now)) == "10 12:0", hm(TimeParse.clock("at noon", now)))
    check("12 am", hm(TimeParse.clock("at 12 am", now)) == "10 0:0", hm(TimeParse.clock("at 12 am", now)))
    check("no clock", TimeParse.clock("remind me later", now) == null)
    check("spokenClock", TimeParse.spokenClock(now) == "3 PM", TimeParse.spokenClock(now))

    // emotion tags
    val (e1, t1) = Emo.parse("[excited] Wow, that's great! [happy]")
    check("emo lead", e1 == Emotion.EXCITED && t1 == "Wow, that's great!", "$e1 '$t1'")
    val (e2, t2) = Emo.parse("No tag here [link]")
    check("emo none", e2 == null && t2 == "No tag here [link]", "$e2 '$t2'")

    // cleaning
    check("clean", Clean.forSpeech("**Hi** there! See https://x.com/a for `more` \uD83D\uDE00") == "Hi there! See for more", "'" + Clean.forSpeech("**Hi** there! See https://x.com/a for `more` \uD83D\uDE00") + "'")

    // spoken-text cleanup: written shorthand becomes words a voice can say naturally
    check("speakable temp", Clean.forSpeech("It's 12°C and 45% humid, wind 8 km/h.") == "It's 12 degrees Celsius and 45 percent humid, wind 8 kilometers per hour.", Clean.forSpeech("It's 12°C and 45% humid, wind 8 km/h."))
    check("speakable misc", Clean.forSpeech("Tom & Jerry, e.g. cats vs. dogs, 3/4 AI") == "Tom and Jerry, for example cats versus dogs, 3 out of 4 A I", Clean.forSpeech("Tom & Jerry, e.g. cats vs. dogs, 3/4 AI"))
    check("speakable plain text untouched", Clean.forSpeech("Hey, how's it going?") == "Hey, how's it going?")

    // chunker
    val ch = Chunker.split("Hello there. This is a second sentence. And a third one! Is it done? Yes.")
    check("chunk first alone", ch[0] == "Hello there." && ch.size == 2, ch.toString())
    check("chunk empty", Chunker.split("  ").isEmpty())

    // faces: every emotion has a face; interpolation converges
    val f = Face(); Emotion.values().forEach { Faces.of(it) }
    repeat(60) { f.lerpTo(Faces.of(Emotion.ANGRY), 0.2f, Faces.of(Emotion.ANGRY).color) }
    check("lerp", Math.abs(f.slant - 0.7f) < 0.01f && f.color == Faces.of(Emotion.ANGRY).color)
    check("26 emotions including v3 RPS emotions", Emotion.values().size == 26 && Emotion.fromTag("smug") == Emotion.SMUG && Emotion.fromTag("shocked") == Emotion.SHOCKED && Emotion.fromTag("sulking") == Emotion.SULKING && Emotion.fromTag("hyped") == Emotion.HYPED)
    check("new micro-emotion tags", Emotion.fromTag("focused") == Emotion.FOCUSED &&
        Emotion.fromTag("proud") == Emotion.PROUD &&
        Emotion.fromTag("alert") == Emotion.ALERT &&
        Emotion.fromTag("warm") == Emotion.WARM &&
        Emotion.fromTag("retry_error") == Emotion.RETRY_ERROR)
    check("backend mode codes", BackendMode.fromCode("PC_HYBRID") == BackendMode.PC_HYBRID &&
        BackendMode.fromCode("ESP32_BRIDGE") == BackendMode.ESP32_BRIDGE &&
        BackendMode.fromCode("unknown") == BackendMode.LOCAL_TABLET)
    check("thermal guard low ram", ThermalGuard.evaluate(100, true, 3, 8).maxVisionFps == 0 &&
        ThermalGuard.evaluate(100, true, 3, 8).maxContextTurns == 2)
    check("thermal guard normal", ThermalGuard.evaluate(600, false, 3, 8).maxVisionFps == 3)
    check("daily korean curriculum seeded", DailyKoreanCurriculum.words.size >= 30 &&
        DailyKoreanCurriculum.forDayIndex(0).wordKr.isNotBlank() &&
        DailyKoreanCurriculum.forDayIndex(1).wordKr != DailyKoreanCurriculum.forDayIndex(0).wordKr)
    check("nepali danda chunker", Chunker.split("नमस्ते। तपाईंलाई कस्तो छ?").size == 2)
    check("nepali emotion guess", EmoGuess.of("नमस्ते साथी!") == Emotion.HAPPY && EmoGuess.of("माफ गर्नुहोस्") == Emotion.SAD)
    check("emotion guess", EmoGuess.of("Sorry, I can't do that") == Emotion.SAD && EmoGuess.of("Wow that is amazing!!") == Emotion.EXCITED && EmoGuess.of("ok") == Emotion.SPEAKING)
    // Rock-Paper-Scissors pure logic
    check("rps rock beats scissors", RpsJudge.decide(RpsMove.ROCK, RpsMove.SCISSORS) == RpsOutcome.USER_WIN)
    check("rps paper beats rock", RpsJudge.decide(RpsMove.PAPER, RpsMove.ROCK) == RpsOutcome.USER_WIN)
    check("rps draw", RpsJudge.decide(RpsMove.SCISSORS, RpsMove.SCISSORS) == RpsOutcome.DRAW)
    check("rps pixel win", RpsJudge.decide(RpsMove.ROCK, RpsMove.PAPER) == RpsOutcome.PIXEL_WIN)
    check("rps nepali tag", RpsMove.fromTag("ढुङ्गा") == RpsMove.ROCK && RpsMove.fromTag("가위") == RpsMove.SCISSORS)
    check("emo guess focused/alert", EmoGuess.of("time for deep work and coding") == Emotion.FOCUSED && EmoGuess.of("urgent warning!") == Emotion.ALERT)

    // v3 21-landmark hand classification edge cases
    fun mkHand(extIndex: Boolean, extMiddle: Boolean, extRing: Boolean, extPinky: Boolean, extThumb: Boolean = false, tiltZ: Float = 0f): List<HandLandmark> {
        val pts = MutableList(21) { HandLandmark(0f, 0f, tiltZ) }
        pts[0] = HandLandmark(0f, 0f, 0f)           // wrist
        pts[3] = HandLandmark(-0.1f, -0.1f, tiltZ)  // thumb IP
        pts[4] = if (extThumb) HandLandmark(-0.45f, -0.18f, tiltZ) else HandLandmark(-0.08f, -0.12f, tiltZ)
        pts[5] = HandLandmark(-0.1f, -0.3f, tiltZ)  // index MCP
        pts[17] = HandLandmark(0.1f, -0.3f, tiltZ)  // pinky MCP
        fun setFinger(mcp: Int, pip: Int, tip: Int, x: Float, ext: Boolean) {
            pts[mcp] = HandLandmark(x, -0.3f, tiltZ)
            pts[pip] = HandLandmark(x, -0.5f, tiltZ)
            pts[tip] = if (ext) HandLandmark(x, -0.82f, tiltZ) else HandLandmark(x, -0.35f, tiltZ)
        }
        setFinger(5, 6, 8, -0.12f, extIndex)
        setFinger(9, 10, 12, -0.04f, extMiddle)
        setFinger(13, 14, 16, 0.04f, extRing)
        setFinger(17, 18, 20, 0.12f, extPinky)
        return pts
    }
    check("lm rock", HandLandmarkClassifier.classify(mkHand(false, false, false, false)).move == RpsMove.ROCK)
    check("lm paper", HandLandmarkClassifier.classify(mkHand(true, true, true, true, true)).move == RpsMove.PAPER)
    check("lm scissors", HandLandmarkClassifier.classify(mkHand(true, true, false, false)).move == RpsMove.SCISSORS)
    check("lm tilted palm ok", HandLandmarkClassifier.classify(mkHand(true, true, false, false, tiltZ = 0.08f)).move == RpsMove.SCISSORS)
    check("lm low confidence gated", HandLandmarkClassifier.classify(mkHand(true, true, true, true), handednessConfidence = 0.30f).move == null)
    check("lm low light flagged", HandLandmarkClassifier.classify(mkHand(false, false, false, false), ambientLuminance = 0.08f).lowLight)

    // 5/7 consensus window
    val cw = ConsensusWindow(7, 5)
    repeat(4) { cw.push(RpsMove.ROCK) }
    check("cw not yet 5", cw.push(RpsMove.PAPER) == null)
    check("cw reaches 5/7", cw.push(RpsMove.ROCK) == RpsMove.ROCK)

    // v3 SoundDsp math checks
    check("dsp lp converges", SoundDsp.lowPassStep(0f, 1f, 0.5f) == 0.5f)
    check("dsp bitcrush bounds", kotlin.math.abs(SoundDsp.bitcrush(0.73f, 8)) <= 1f)
    check("dsp envelope fade", SoundDsp.envelope(0, 100) < 0.1f && SoundDsp.envelope(50, 100) == 1f)
    check("dsp duck attenuates", SoundDsp.duckGain(0.8f, true) < SoundDsp.duckGain(0.8f, false))
    check("dsp angst drops pitch", SoundDsp.angstPitchMultiplier(1.0f, 1.0f) < SoundDsp.angstPitchMultiplier(0.0f, 1.0f))
    val (panL, panR) = SoundDsp.stereoPan(1f)
    check("dsp pan hard right", panR > panL && panR > 0.9f)
    val revBuf = FloatArray(100) { if (it == 0) 1f else 0f }
    SoundDsp.applyMiniReverb(revBuf, 10, 0.5f, 0.4f)
    check("dsp reverb echo", revBuf[10] > 0.1f)
    println(if (fails == 0) "ALL PASSED" else "$fails FAILED")
}
