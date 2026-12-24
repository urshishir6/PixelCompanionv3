package com.pixel.companion

import java.util.Calendar
import java.util.Random
import java.util.regex.Pattern

/** Picks from a list without repeating the previous pick for the same key. */
object Pick {
    private val rnd = Random()
    private val last = HashMap<String, Int>()
    @Synchronized
    fun <T> of(key: String, list: List<T>): T {
        if (list.size == 1) return list[0]
        var i = rnd.nextInt(list.size)
        if (i == last[key]) i = (i + 1 + rnd.nextInt(list.size - 1)) % list.size
        last[key] = i
        return list[i]
    }
    fun chance(p: Double) = rnd.nextDouble() < p
}

object Emo {
    private val lead = Pattern.compile("^\\s*\\[([A-Za-z]+)]\\s*")
    private val any = Pattern.compile("\\[([A-Za-z]+)]")

    /** Extracts a leading [emotion] tag from a model reply. */
    fun parse(text: String): Pair<Emotion?, String> {
        var emo: Emotion? = null
        var s = text
        val m = lead.matcher(s)
        if (m.find()) {
            emo = Emotion.fromTag(m.group(1))
            if (emo != null) s = s.substring(m.end())
        }
        // remove any remaining stray emotion tags
        val sb = StringBuffer()
        val m2 = any.matcher(s)
        while (m2.find()) {
            m2.appendReplacement(sb, if (Emotion.fromTag(m2.group(1)) != null) "" else java.util.regex.Matcher.quoteReplacement(m2.group()))
        }
        m2.appendTail(sb)
        return emo to sb.toString().trim()
    }
}

object EmoGuess {
    /** Fallback when a (small, local) model forgot the [emotion] tag: a plain, explainable heuristic from the text. */
    fun of(text: String): Emotion {
        val t = text.lowercase()
        return when {
            Regex("\\b(sorry|unfortunately|can't|cannot|couldn't|unable|no luck)\\b|माफ|दुःख|죄송|미안").containsMatchIn(t) -> Emotion.SAD
            Regex("\\b(error|failed|retry|try again)\\b").containsMatchIn(t) -> Emotion.RETRY_ERROR
            Regex("\\b(urgent|warning|alert|battery low|careful|watch out)\\b|सावधान|주의|경고").containsMatchIn(t) -> Emotion.ALERT
            Regex("\\b(focus|focused|study|studying|coding|concentrate|deep work)\\b|ध्यान|집중|공부").containsMatchIn(t) -> Emotion.FOCUSED
            Regex("\\b(proud|nailed it|well done|great job)\\b|शाबास|잘했").containsMatchIn(t) -> Emotion.PROUD
            Regex("\\b(love|adore)\\b|माया|사랑").containsMatchIn(t) -> Emotion.LOVE
            Regex("\\b(haha|hehe|lol|funny|joke)\\b|하하|ㅋㅋ").containsMatchIn(t) -> Emotion.PLAYFUL
            Regex("\\b(wow|amazing|awesome|fantastic|congrat|yay)\\b|वाह|대박").containsMatchIn(t) || t.count { it == '!' } >= 2 -> Emotion.EXCITED
            Regex("\\b(great|glad|nice|good|sure|happy|welcome)\\b|नमस्ते|धन्यवाद|안녕|고마워").containsMatchIn(t) -> Emotion.HAPPY
            t.trimEnd().endsWith("?") -> Emotion.CURIOUS
            else -> Emotion.SPEAKING
        }
    }
}

object Clean {
    private val url = Regex("https?://\\S+")
    private val md = Regex("[*_`#>~]+")
    private val emoji = Regex("[\\u2600-\\u27BF\\uD83C-\\uDBFF\\uDC00-\\uDFFF\\uFE0F]+")
    private val spaces = Regex("[ \\t]{2,}")

    /** Makes model output safe/pleasant for text-to-speech. */
    fun forSpeech(s: String): String = speakable(
        s.replace('\u202f', ' ').replace('\u00a0', ' ').replace(url, "").replace(md, "").replace(emoji, "").replace(spaces, " ")
            .replace(Regex("\\n{2,}"), ". ").replace('\n', ' ').trim())

    private val units = listOf(
        Regex("(\\d)\\s*°\\s*C\\b") to "$1 degrees Celsius", Regex("(\\d)\\s*°\\s*F\\b") to "$1 degrees Fahrenheit", Regex("(\\d)\\s*°") to "$1 degrees",
        Regex("(\\d)\\s*%") to "$1 percent", Regex("(\\d)\\s*km/h\\b", RegexOption.IGNORE_CASE) to "$1 kilometers per hour",
        Regex("(\\d)\\s*mph\\b", RegexOption.IGNORE_CASE) to "$1 miles per hour", Regex("(\\d)\\s*km\\b") to "$1 kilometers",
        Regex("(\\d)\\s*kg\\b") to "$1 kilograms", Regex("(\\d)\\s*GB\\b") to "$1 gigabytes", Regex("(\\d)\\s*MB\\b") to "$1 megabytes",
        Regex("\\be\\.g\\.", RegexOption.IGNORE_CASE) to "for example", Regex("\\bi\\.e\\.", RegexOption.IGNORE_CASE) to "that is",
        Regex("\\bvs\\.?(?=\\s)", RegexOption.IGNORE_CASE) to "versus", Regex("\\betc\\.") to "and so on",
        Regex("\\s*&\\s*") to " and ", Regex("(\\d)\\s*/\\s*(\\d)") to "$1 out of $2", Regex("\\s+-\\s+") to ", ", Regex("\\bAI\\b") to "A I")

    /** Text-to-speech reads "12°C" and "km/h" badly. This rewrites written shorthand the way a person would say it. */
    fun speakable(s: String): String {
        var t = s
        for ((r, w) in units) t = t.replace(r, w)
        return t.replace(Regex("\\s{2,}"), " ").trim()
    }
}

object Chunker {
    private val split = Regex("(?<=[.!?\u0964\u3002\uFF01\uFF1F\u2026])\\s+")

    /** First sentence alone (fast first audio), the rest merged into ~170 char pieces. */
    fun split(text: String): List<String> {
        val sentences = text.trim().split(split).map { it.trim() }.filter { it.isNotEmpty() }
        if (sentences.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        out += hardCap(sentences[0])
        var buf = StringBuilder()
        for (s in sentences.drop(1)) {
            if (buf.isNotEmpty() && buf.length + s.length > 170) { out += hardCap(buf.toString()); buf = StringBuilder() }
            if (buf.isNotEmpty()) buf.append(' ')
            buf.append(s)
        }
        if (buf.isNotEmpty()) out += hardCap(buf.toString())
        return out.flatMap { if (it.length <= 400) listOf(it) else it.chunked(380) }
    }
    private fun hardCap(s: String) = s
}

object TimeParse {
    private val ones = mapOf("a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
        "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17,
        "eighteen" to 18, "nineteen" to 19)
    private val tens = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "ninety" to 90)

    private const val NUM_WORD = "(?:(?:twenty|thirty|forty|fifty|sixty|ninety)(?:[ -](?:one|two|three|four|five|six|seven|eight|nine))?|" +
        "thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|eleven|twelve|ten|nine|eight|seven|six|five|four|three|two|one|an|a)"
    private val durRe = Regex("(\\d+(?:\\.\\d+)?|$NUM_WORD)\\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)\\b")
    private val halfHour = Regex("\\bhalf an? hour\\b")

    fun number(tok: String): Double? {
        tok.toDoubleOrNull()?.let { return it }
        val parts = tok.split(' ', '-').filter { it.isNotEmpty() }
        var total = 0
        for (p in parts) total += ones[p] ?: tens[p] ?: return null
        return total.toDouble()
    }

    class Dur(val ms: Long, val spoken: String)

    /** Sums every "<number> <unit>" in the text: "1 hour 30 minutes", "ten minutes", "half an hour". */
    fun duration(text: String): Dur? {
        var t = text.lowercase()
        var ms = 0L
        var found = false
        if (halfHour.containsMatchIn(t)) { ms += 1_800_000L; found = true; t = halfHour.replace(t, " ") }
        for (m in durRe.findAll(t)) {
            val n = number(m.groupValues[1]) ?: continue
            val u = m.groupValues[2]
            ms += when {
                u.startsWith("s") -> (n * 1000).toLong()
                u.startsWith("m") -> (n * 60_000).toLong()
                else -> (n * 3_600_000).toLong()
            }
            found = true
        }
        if (!found || ms <= 0) return null
        return Dur(ms, spokenDuration(ms))
    }

    fun spokenDuration(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        val parts = ArrayList<String>()
        if (h > 0) parts += "$h hour${if (h == 1L) "" else "s"}"
        if (m > 0) parts += "$m minute${if (m == 1L) "" else "s"}"
        if (sec > 0 && h == 0L) parts += "$sec second${if (sec == 1L) "" else "s"}"
        return parts.joinToString(" and ")
    }

    private val clockRe = Regex("\\bat (\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|o'?clock)?(?!\\w)")
    private val noonRe = Regex("\\bat (noon|midnight)\\b")

    fun normalize(s: String): String = s.lowercase()
        .replace(Regex("\\b([ap])\\.?\\s?m\\.?(?=\\s|$|[,.!?])")) { "${it.groupValues[1]}m" }
        .replace("o clock", "oclock").replace("o'clock", "oclock")

    /** Next wall-clock occurrence for phrases like "at 8 pm", "tomorrow at 7:30", "at noon". */
    fun clock(text: String, now: Long = System.currentTimeMillis()): Long? {
        val t = normalize(text)
        val tomorrow = Regex("\\btomorrow\\b").containsMatchIn(t)
        var hour: Int; var min = 0; var mer: String? = null
        val nm = noonRe.find(t)
        if (nm != null) {
            hour = if (nm.groupValues[1] == "noon") 12 else 0
            mer = if (hour == 12) "pm" else "am"
            if (hour == 0) hour = 12
        } else {
            val m = clockRe.find(t) ?: return null
            hour = m.groupValues[1].toInt()
            min = m.groupValues[2].ifEmpty { "0" }.toInt()
            mer = m.groupValues[3].takeIf { it == "am" || it == "pm" }
            if (min > 59 || hour > 24) return null
        }
        val base = Calendar.getInstance().apply { timeInMillis = now }
        fun at(h24: Int, dayShift: Int): Long = (base.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, dayShift)
            set(Calendar.HOUR_OF_DAY, h24); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val candidates = ArrayList<Long>()
        if (mer != null) {
            val h24 = when { mer == "am" && hour == 12 -> 0; mer == "am" -> hour; hour == 12 -> 12; else -> hour % 12 + 12 }
            candidates += at(h24, if (tomorrow) 1 else 0); candidates += at(h24, if (tomorrow) 2 else 1)
        } else if (hour >= 13 || hour == 0) {
            candidates += at(hour % 24, if (tomorrow) 1 else 0); candidates += at(hour % 24, if (tomorrow) 2 else 1)
        } else if (tomorrow) {
            candidates += at(if (hour == 12) 12 else hour, 1)   // "tomorrow at 7" -> morning
        } else {
            val am = hour % 12; val pm = am + 12
            candidates += at(am, 0); candidates += at(pm, 0); candidates += at(am, 1)
        }
        return candidates.filter { it > now + 5_000 }.minOrNull()
    }

    fun spokenClock(ms: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        val h = c.get(Calendar.HOUR); val hh = if (h == 0) 12 else h
        val m = c.get(Calendar.MINUTE)
        val ap = if (c.get(Calendar.AM_PM) == Calendar.AM) "AM" else "PM"
        return if (m == 0) "$hh $ap" else "$hh:${m.toString().padStart(2, '0')} $ap"
    }
}
