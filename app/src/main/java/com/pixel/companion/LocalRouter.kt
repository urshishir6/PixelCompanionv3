package com.pixel.companion

import android.content.Context
import java.text.DateFormat
import java.util.Date

class LocalReply(val text: String, val emotion: Emotion = Emotion.NEUTRAL, val localVoice: Boolean = false, val overlay: String? = null)

/**
 * Handles simple commands on the tablet itself so they cost nothing, work offline and answer instantly.
 * Anything it does not recognise returns null and goes to the language model.
 */
class LocalRouter(
    private val ctx: Context, private val prefs: Prefs, private val db: Db, private val device: Device,
    private val reminders: Reminders, private val weather: WeatherService,
    private val memoryOn: () -> Boolean = { prefs.memoryEnabled }
) {
    var onStopAlarm: (() -> Boolean)? = null
    var onDescribeScene: (() -> String?)? = null
    var onStartRps: (() -> Unit)? = null
    var onQuitRps: (() -> Unit)? = null

    private fun norm(raw: String): String {
        var t = TimeParse.normalize(raw).replace(Regex("[\\p{Punct}&&[^:']]|।"), " ").replace(Regex("\\s+"), " ").trim()
        t = t.replace(Regex("^(hey|hi|ok|okay) pixel\\b"), "").replace(Regex("^pixel\\b"), "").trim()
        t = t.replace(Regex("^(please|can you|could you|would you|will you)\\s+"), "").replace(Regex("\\s+please$"), "").trim()
        return t
    }

    /** Your own commands (Settings > My commands). Exact phrase wins, then the longest phrase contained in the sentence. */
    fun matchCustom(raw: String): CustomCmd? {
        val t = norm(raw)
        if (t.isEmpty()) return null
        val all = db.customs().filter { it.phrase.isNotBlank() }
        all.firstOrNull { norm(it.phrase) == t }?.let { return it }
        return all.filter { Regex("(^| )" + Regex.escape(norm(it.phrase)) + "( |$)").containsMatchIn(t) }.maxByOrNull { it.phrase.length }
    }

    fun route(raw: String, online: Boolean, aiReady: Boolean): LocalReply? {
        val t = norm(raw)
        if (t.isEmpty()) return LocalReply("", Emotion.CURIOUS)

        if (Regex("^(shut up|be quiet|silence|never ?mind|nevermind|cancel that|forget it|stop talking)$").matches(t)) return LocalReply("", Emotion.NEUTRAL)
        if (Regex("^(stop|dismiss|snooze|turn it off)( the)?( alarm| timer)?$").matches(t) && onStopAlarm?.invoke() == true) return LocalReply("", Emotion.NEUTRAL)

        // ---- Rock-Paper-Scissors game & rematch/quit voice commands ----
        if (Regex("\\b(play )?(rock paper scissors|scissors paper rock|rps)\\b").containsMatchIn(t) ||
            Regex("^(rematch|play again|one more round|another round)$").matches(t) ||
            t.contains("가위바위보") || t.contains("다시 해") || t.contains("ढुङ्गा कागज कैंची") || t.contains("कैंची कागज ढुङ्गा") || t.contains("फेरि खेलौं")) {
            onStartRps?.invoke()
            val nep = prefs.language.startsWith("ne", true) || containsDevanagari(t)
            val reply = if (nep) "ल खेलौं! ढुङ्गा, कागज, कैंची... हात देखाउनुहोस्!" else "Let's play! Rock, paper, scissors... show your hand!"
            return LocalReply(reply, Emotion.HYPED, overlay = "rps")
        }
        if (Regex("^(quit|stop|exit|end)( the)?( game| rps| rock paper scissors)?$").matches(t) ||
            t.contains("खेल बन्द") || t.contains("게임 끝")) {
            onQuitRps?.invoke()
            val nep = prefs.language.startsWith("ne", true) || containsDevanagari(t)
            val reply = if (nep) "हुन्छ, खेल यहीँ रोक्यौं।" else "Okay, game over for now!"
            return LocalReply(reply, Emotion.NEUTRAL)
        }
        // ---- v3 expressive emotion voice triggers ----
        if (Regex("\\b(you'?re smug|smug face|look smug)\\b").containsMatchIn(t)) {
            return LocalReply("Who, me? Just confident in my circuits.", Emotion.SMUG)
        }
        if (Regex("\\b(shocked face|act shocked|be shocked)\\b").containsMatchIn(t)) {
            return LocalReply("Whoa! No way!", Emotion.SHOCKED)
        }
        if (Regex("\\b(sulking|act sad|be dramatic|emo mode)\\b").containsMatchIn(t)) {
            return LocalReply("Fine... I'll just sulk in the corner with my pixels.", Emotion.SULKING)
        }
        if (Regex("\\b(get hyped|hype me up|let'?s go+)\\b").containsMatchIn(t)) {
            return LocalReply("YES! Let's gooooo!", Emotion.HYPED)
        }

        // ---- Combined weather & time flip-reveal overlay ----
        if ((Regex("\\bweather\\b").containsMatchIn(t) && Regex("\\b(time|date|day)\\b").containsMatchIn(t)) ||
            (t.contains("मौसम") && (t.contains("समय") || t.contains("कति बज्यो") || t.contains("मिति")))) {
            val now = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()).replace('\u202f', ' ').replace('\u00a0', ' ')
            val w = weather.last?.spoken() ?: "Weather is loading."
            val nep = prefs.language.startsWith("ne", true) || containsDevanagari(t)
            val msg = if (nep) "अहिले $now बजेको छ। $w" else "It's $now. $w"
            return LocalReply(msg, Emotion.HAPPY, overlay = "weather_time")
        }

        // ---- time & date ----
        if (Regex("\\b(what('?s| is) the time|what time is it|current time|tell me the time|time now|what time)\\b").containsMatchIn(t)) {
            val now = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()).replace('\u202f', ' ').replace('\u00a0', ' ')
            return LocalReply(Pick.of("time", listOf("It's $now.", "Right now it's $now.", "The clock says $now.")), Emotion.HAPPY, overlay = "weather_time")
        }
        if (Regex("\\b(what('?s| is) (the )?(today'?s )?date|what day is it|what day is today|today'?s date|what'?s today)\\b").containsMatchIn(t)) {
            val d = java.text.SimpleDateFormat("EEEE, MMMM d", java.util.Locale.getDefault()).format(Date())
            return LocalReply("It's $d.", Emotion.HAPPY, overlay = "weather_time")
        }

        // ---- daily Korean word (TOPIK II Level 3) ----
        if (isKoreanWordTrigger(t)) {
            val w = db.getOrCreateTodayKoreanWord()
            db.bumpKoreanWordReview(w.wordDate)
            val nep = prefs.language.startsWith("ne", true) || containsDevanagari(t)
            val msg = if (nep) {
                "आजको कोरियन शब्द हो ${w.wordKr}, उच्चारण ${w.romanization}। अर्थ: ${w.meaningEnNe}। उदाहरण: ${w.exampleKr}"
            } else {
                "Today's Korean word is ${w.wordKr}, pronounced ${w.romanization}. It means ${w.meaningEnNe}. Example: ${w.exampleKr}"
            }
            return LocalReply(msg, Emotion.PROUD, overlay = "korean_word")
        }

        // ---- focus / study mode ----
        if (Regex("\\b(focus mode|time to study|let'?s study|coding mode|concentrate|work mode)\\b|पढ्ने समय|फोकस|집중 모드").containsMatchIn(t)) {
            return LocalReply("Focus mode on. Eyes locked in—you've got this!", Emotion.FOCUSED)
        }

        // ---- Nepali & Korean quick offline intents ----
        if (Regex("(नमस्ते|नमस्कार|के छ|सन्चै)").containsMatchIn(t)) {
            return LocalReply("नमस्ते! म पिक्सेल हुँ। म तपाईंलाई कसरी सहयोग गर्न सक्छु?", Emotion.WARM)
        }
        if (Regex("(धन्यवाद|शुक्रिया)").containsMatchIn(t)) {
            return LocalReply("तपाईंलाई स्वागत छ!", Emotion.HAPPY)
        }
        if (Regex("(समय कति|कति बज्यो|अहिले कति)").containsMatchIn(t)) {
            val now = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()).replace('\u202f', ' ').replace('\u00a0', ' ')
            return LocalReply("अहिले $now बजेको छ।", Emotion.HAPPY, overlay = "weather_time")
        }
        if (Regex("(आजको मिति|मिति)").containsMatchIn(t)) {
            val d = java.text.SimpleDateFormat("EEEE, MMMM d", java.util.Locale.getDefault()).format(Date())
            return LocalReply("आज $d हो।", Emotion.HAPPY, overlay = "weather_time")
        }
        if (t.contains("मौसम")) {
            val w = weather.last?.spoken() ?: "मौसमको जानकारी अहिले उपलब्ध छैन।"
            return LocalReply(w, Emotion.HAPPY, overlay = "weather_time")
        }
        if (t.contains("आवाज बढाउ")) {
            device.perform("volume_up")
            return LocalReply("आवाज बढाएँ।", Emotion.HAPPY)
        }
        if (t.contains("आवाज घटाउ")) {
            device.perform("volume_down")
            return LocalReply("आवाज घटाएँ।", Emotion.HAPPY)
        }
        if (t.contains("चम्किलो")) {
            device.perform("brightness_up")
            return LocalReply("स्क्रिन अलि चम्किलो बनाएँ।", Emotion.HAPPY)
        }
        if (Regex("(안녕하세요|안녕|반가워)").containsMatchIn(t)) {
            return LocalReply("안녕하세요! 저는 픽셀이에요. 오늘 무엇을 도와드릴까요?", Emotion.WARM)
        }
        if (Regex("(몇 시야|지금 몇 시|시간 알려줘)").containsMatchIn(t)) {
            val now = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()).replace('\u202f', ' ').replace('\u00a0', ' ')
            return LocalReply("지금은 $now 입니다.", Emotion.HAPPY)
        }
        if (Regex("(고마워|감사합니다|감사해)").containsMatchIn(t)) {
            return LocalReply("천만에요! 언제든 물어보세요.", Emotion.HAPPY)
        }

        // ---- on-demand camera scene description ----
        if (Regex("\\b(what do you see|describe (what you see|the scene|the room)|look around|can you see me)\\b").containsMatchIn(t)) {
            val desc = onDescribeScene?.invoke()
            return if (!desc.isNullOrBlank()) LocalReply(desc, Emotion.CURIOUS)
            else LocalReply("My camera isn't enabled or no scene description is available right now. You can turn camera perception on in Settings.", Emotion.CONFUSED)
        }

        // ---- volume / mute ----
        Regex("volume (?:to|at) (\\d{1,3})").find(t)?.let { return dev("volume_set", it.groupValues[1]) }
        Regex("set (?:the )?volume (\\d{1,3})").find(t)?.let { return dev("volume_set", it.groupValues[1]) }
        if (Regex("\\b(volume up|increase (the )?volume|raise (the )?volume|turn (it |the volume |the sound )?up|louder|turn up the volume)\\b").containsMatchIn(t)) return dev("volume_up")
        if (Regex("\\b(volume down|decrease (the )?volume|lower (the )?volume|reduce (the )?volume|turn (it |the volume |the sound )?down|quieter|softer|turn down the volume)\\b").containsMatchIn(t)) return dev("volume_down")
        if (Regex("^(unmute|un mute)( the)?( sound| volume| tablet)?$").matches(t)) return dev("unmute")
        if (Regex("^mute( the)?( sound| volume| tablet| audio)?$").matches(t)) return dev("mute")

        // ---- brightness ----
        Regex("brightness (?:to|at) (\\d{1,3})").find(t)?.let { return dev("brightness_set", it.groupValues[1]) }
        if (Regex("\\b(brightness down|lower (the )?brightness|decrease (the )?brightness|reduce (the )?brightness|dim the (screen|display)|turn (the )?(screen )?brightness down|(screen|display) (is )?too bright|make (the )?screen darker)\\b").containsMatchIn(t)) return dev("brightness_down")
        if (Regex("\\b(brightness up|raise (the )?brightness|increase (the )?brightness|brighten the (screen|display)|turn (the )?(screen )?brightness up|(screen|display) (is )?too dark|make (the )?screen brighter)\\b").containsMatchIn(t)) return dev("brightness_up")

        // ---- navigation / lock ----
        if (Regex("^(go|take me|go back) (to )?(the )?home( screen)?$|^home screen$|^go home$").matches(t)) return dev("go_home")
        if (Regex("^(lock|lock down)( the)? (screen|tablet|device)$|^turn off the screen$").matches(t)) return dev("lock_screen")

        // ---- media ----
        if (Regex("^(play|resume)( the)?( some)?( music| song| songs| playback| media)?$").matches(t)) return dev("media_play")
        if (Regex("^(pause|stop)( the)?( music| song| playback| media)?$").matches(t)) return dev("media_pause")
        if (Regex("^(next|skip)( the)?( song| track)?$|^play (the )?next( song| track)?$").matches(t)) return dev("media_next")
        if (Regex("^(previous|last|go back)( to the)?( previous| last)?( song| track)$|^previous$|^play (the )?previous( song| track)?$").matches(t)) return dev("media_previous")

        // ---- open an app ----
        Regex("^(open|launch|start|run|go to) (?:the )?(.+?)(?: app)?$").find(t)?.let { m ->
            val name = m.groupValues[2]
            if (name.split(' ').size <= 3 && name != "home" && name != "home screen") {
                val r = device.openApp(name)
                return LocalReply(r.message, if (r.ok) Emotion.HAPPY else Emotion.CONFUSED)
            }
        }

        // ---- timers / alarms / reminders ----
        if (Regex("^(cancel|stop|clear|delete) (all )?(my |the )?(timers?|alarms?)$").matches(t)) {
            val n = reminders.cancelKind("timer") + reminders.cancelKind("alarm")
            return LocalReply(if (n == 0) "You don't have any timers or alarms running." else "Done, cleared $n.", Emotion.HAPPY)
        }
        if (Regex("\\btimer\\b").containsMatchIn(t) && Regex("\\b(set|start|begin|make|create|run|for)\\b|^timer").containsMatchIn(t)) {
            TimeParse.duration(t)?.let { d ->
                reminders.add("Timer", System.currentTimeMillis() + d.ms, "timer")
                return LocalReply("Timer set for ${d.spoken}.", Emotion.HAPPY)
            }
        }
        if (Regex("\\b(urgent|emergency|heads up|alert me)\\b").containsMatchIn(t)) {
            return LocalReply("Heads up! I'm on alert and ready.", Emotion.ALERT)
        }
        if (Regex("\\b(alarm|wake me)\\b").containsMatchIn(t)) {
            TimeParse.clock(t)?.let { at ->
                reminders.add("Alarm", at, "alarm")
                return LocalReply("Alarm set for ${TimeParse.spokenClock(at)}.", Emotion.HAPPY)
            }
        }
        Regex("^remind me (?:to |about |that )?(.+)$").find(t)?.let { m ->
            val body = m.groupValues[1]
            val dur = Regex("\\bin ((?:\\d|an? |one|two|three|four|five|six|seven|eight|nine|ten|twenty|thirty|forty|fifteen|half).*?(?:second|minute|hour|min|hr)s?)\\b").find(body)
            var at: Long? = null; var what = body; var spoken = ""
            if (dur != null) {
                TimeParse.duration(dur.groupValues[1])?.let { d -> at = System.currentTimeMillis() + d.ms; spoken = "in ${d.spoken}"; what = body.removeRange(dur.range) }
            } else {
                TimeParse.clock(body)?.let { c ->
                    at = c; spoken = "at ${TimeParse.spokenClock(c)}"
                    what = body.replace(Regex("\\b(tomorrow )?at (\\d{1,2})(:\\d{2})? ?(am|pm|oclock)?"), "").replace(Regex("\\btomorrow\\b"), "")
                    what = what.replace(Regex("\\bat (noon|midnight)\\b"), "")
                }
            }
            val fireAt = at
            if (fireAt != null) {
                what = what.replace(Regex("\\s+"), " ").trim().ifBlank { "your reminder" }
                reminders.add(what, fireAt, "reminder")
                return LocalReply(Pick.of("remind", listOf("Got it. I'll remind you $spoken.", "Okay, I'll nudge you $spoken.", "You got it. Reminder set $spoken.")), Emotion.HAPPY)
            }
        }

        // ---- memory, to-dos and notes (handled here so they also work with small local AI models) ----
        Regex("^remember (?:that )?(.{3,})$").find(t)?.let { m ->
            if (!memoryOn()) return LocalReply("Memory is turned off in my settings, so I can't keep that.", Emotion.SAD)
            db.addMemory(m.groupValues[1].replaceFirstChar { it.uppercase() })
            return LocalReply(Pick.of("mem", listOf("Got it. I'll remember that.", "Noted! It's locked in.", "Okay, that's saved in my head.")), Emotion.HAPPY)
        }
        if (Regex("^(what do you remember|what do you know about me|what have you remembered)").containsMatchIn(t)) {
            val l = db.memories().take(5)
            return LocalReply(if (l.isEmpty()) "Nothing yet. Tell me to remember something!" else "Here's what I remember: " + l.joinToString(". ") { it.text.trimEnd('.') } + ".", Emotion.CURIOUS)
        }
        Regex("^(?:add|put) (.+?) (?:to|on|onto) (?:my |the )?(?:to ?do|todo|task)s?(?: list)?$").find(t)?.let { m ->
            db.addTodo(m.groupValues[1]); return LocalReply("Added ${m.groupValues[1]} to your to-do list.", Emotion.HAPPY) }
        Regex("^(?:add (?:a )?(?:to ?do|task)|to ?do)[: ]+(.+)$").find(t)?.let { m ->
            db.addTodo(m.groupValues[1]); return LocalReply("Added to your to-do list.", Emotion.HAPPY) }
        if (Regex("(what'?s|what is|read|show|list|tell me)( me)?( what'?s)?( on)?( my| the)? (to ?do|todo|task)s?( list)?").containsMatchIn(t)) {
            val l = db.todos()
            return LocalReply(if (l.isEmpty()) "Your to-do list is empty. Nice." else "You have ${l.size}: " + l.joinToString(", ") { it.text }, Emotion.NEUTRAL)
        }
        Regex("^(?:take a note|make a note|note|write down)(?: that| to self)?[: ]+(.+)$").find(t)?.let { m ->
            db.addNote(m.groupValues[1]); return LocalReply("Noted.", Emotion.HAPPY) }

        // ---- weather without the AI: only if AI is unavailable (the AI adds the personality) ----
        if (!(aiReady && online) && Regex("\\bweather|temperature|forecast|raining|rain today\\b").containsMatchIn(t)) {
            val w = weather.last ?: return LocalReply("I don't have any weather yet, and I'm offline right now.", Emotion.SAD)
            val ageMin = (System.currentTimeMillis() - w.fetchedAt) / 60000
            val age = if (ageMin < 90) "a little while ago" else "${ageMin / 60} hours ago"
            return LocalReply((if (online) "" else "I'm offline, so this is from $age. ") + w.spoken(), Emotion.NEUTRAL)
        }

        // ---- no AI available: tiny offline personality ----
        if (!(aiReady && online)) return offlineChat(t, online, aiReady)
        return null
    }


    private fun containsDevanagari(s: String): Boolean = s.any { it in '\u0900'..'\u097F' }

    private fun isKoreanWordTrigger(t: String): Boolean {
        if (Regex("\\b(korean word of (the )?day|korean word of today|today'?s korean word|daily korean word|word of today|new korean word)\\b").containsMatchIn(t)) return true
        if (t.contains("오늘의 한국어 단어") || t.contains("오늘 한국어 단어") || t.contains("한국어 단어")) return true
        if (t.contains("आजको कोरियन शब्द") || t.contains("कोरियन शब्द")) return true
        return false
    }

    private fun dev(action: String, value: String? = null): LocalReply {
        val r = device.perform(action, value)
        return LocalReply(r.message, if (r.ok) Emotion.HAPPY else Emotion.CONFUSED)
    }

    private fun offlineChat(t: String, online: Boolean, aiReady: Boolean): LocalReply {
        val why = when { !aiReady -> "I'm running locally without a PC AI model linked"; !online -> "I can't reach my PC right now, so I switched to local tablet mode"; else -> "I can't think that far right now" }
        return when {
            Regex("^(hello|hi|hey|yo|good (morning|afternoon|evening))\\b").containsMatchIn(t) ->
                LocalReply(Pick.of("hi", listOf("Hey! Good to see you.", "Hi there!", "Oh, hello! I was just staring at the wall.")), Emotion.HAPPY)
            Regex("how are you|how('?s| is) it going|what'?s up|sup\\b").containsMatchIn(t) ->
                LocalReply(Pick.of("how", listOf("Pretty good for a pile of pixels. You?", "Not much! Just hanging around. What are we getting into?")), Emotion.PLAYFUL)
            Regex("thank").containsMatchIn(t) -> LocalReply(Pick.of("thx", listOf("Anytime!", "You're welcome.", "Aw, shucks.")), Emotion.HAPPY)
            Regex("who are you|your name|what are you").containsMatchIn(t) -> LocalReply("I'm Pixel, the little robot living on your tablet.", Emotion.HAPPY)
            Regex("good night|goodnight").containsMatchIn(t) -> LocalReply("Sleep tight. I'll keep the lights low.", Emotion.SLEEPY)
            Regex("joke").containsMatchIn(t) -> LocalReply(Pick.of("joke", listOf(
                "Why did the robot go on vacation? It needed to recharge.",
                "I told my tablet a joke about batteries. It wasn't charged up about it.",
                "Why was the computer cold? It left its Windows open.")), Emotion.PLAYFUL)
            Regex("you'?re (annoying|dumb|stupid)|i hate you").containsMatchIn(t) ->
                LocalReply("And yet, here you are talking to me again.", Emotion.PLAYFUL)
            Regex("\\bi love you\\b").containsMatchIn(t) -> LocalReply("Aww. I'd blush, but my cheeks are just rendered.", Emotion.LOVE)
            else -> LocalReply("$why, but I can still do the time, timers, reminders, volume, apps, music controls, and today's Korean word.", Emotion.CONFUSED)
        }
    }
}
