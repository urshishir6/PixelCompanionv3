import com.pixel.companion.*

// Fakes: instances are created with Unsafe (no constructor), so no Android runtime is needed.
class FakeDevice : Device(null as android.content.Context, null as Prefs) {
    var last = ""
    override fun perform(action: String, value: String?): Result { last = "perform:$action:${value ?: ""}"; return Result(true, "ok-$action") }
    override fun openApp(name: String): Result { last = "open:$name"; return Result(true, "Opening $name.") }
}
class FakeReminders : Reminders(null as android.content.Context, null as Db, null as Prefs) {
    var last = ""
    override fun add(text: String, at: Long, kind: String): Long { last = "add:$kind:$text:${Math.round((at - System.currentTimeMillis()) / 60000.0)}min"; return 1 }
    override fun cancelKind(kind: String): Int { last = "cancel:$kind"; return 1 }
}
val dbLog = ArrayList<String>()
class FakeDb : Db(null as android.content.Context) {
    val log: ArrayList<String> get() = dbLog
    override fun customs(): List<CustomCmd> = listOf(CustomCmd(1, "good night", "Sleep tight!"), CustomCmd(2, "work music", "", "pc_youtube", "lofi hip hop"), CustomCmd(3, "work", "", "pc_phrase", "open docs"))
    override fun addMemory(text: String): Long { log += "mem:$text"; return 1 }
    override fun memories(): List<Memory> = listOf(Memory(1, "Likes jazz", 0))
    override fun addTodo(text: String): Long { log += "todo:$text"; return 1 }
    override fun todos(includeDone: Boolean): List<Todo> = listOf(Todo(1, "buy milk", false))
    override fun addNote(text: String): Long { log += "note:$text"; return 1 }
    override fun getOrCreateTodayKoreanWord(dateKey: String, overrideSeed: KoreanWordSeed?): DailyKoreanWord =
        DailyKoreanWord(1, dateKey, "일정", "il-jeong", "schedule / itinerary (कार्यतालिका)", "오늘 일정이 어떻게 되나요?", 0, 0)
    override fun bumpKoreanWordReview(wordDate: String) { log += "kr_review:$wordDate" }
}

@Suppress("UNCHECKED_CAST")
fun <T> alloc(c: Class<T>): T {
    val f = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe"); f.isAccessible = true
    return (f.get(null) as sun.misc.Unsafe).allocateInstance(c) as T
}

private var fails = 0
private fun check_r(name: String, ok: Boolean) { if (!ok) { fails++; println("FAIL $name") } else println("ok   $name") }
fun main() {
    val dev = alloc(FakeDevice::class.java); val rem = alloc(FakeReminders::class.java); val db = alloc(FakeDb::class.java)
    val router = LocalRouter(alloc(android.content.ContextWrapper::class.java), alloc(Prefs::class.java), db, dev, rem, alloc(WeatherService::class.java)) { true }

    fun expectDev(phrase: String, want: String) {
        dev.last = ""; val r = router.route(phrase, true, true)
        val ok = r != null && dev.last == want
        if (!ok) { fails++; println("FAIL '$phrase' -> dev='${dev.last}' reply=${r?.text} (wanted $want)") } else println("ok   '$phrase' -> $want")
    }
    fun expectRem(phrase: String, want: String) {
        rem.last = ""; val r = router.route(phrase, true, true)
        val ok = r != null && rem.last == want
        if (!ok) { fails++; println("FAIL '$phrase' -> rem='${rem.last}' reply=${r?.text} (wanted $want)") } else println("ok   '$phrase' -> $want  | \"${r?.text}\"")
    }
    fun expectAi(phrase: String) {
        val r = router.route(phrase, true, true)
        if (r != null) { fails++; println("FAIL '$phrase' should go to AI but got '${r.text}'") } else println("ok   '$phrase' -> AI")
    }
    fun expectText(phrase: String, contains: String, online: Boolean = true, ai: Boolean = true) {
        val r = router.route(phrase, online, ai)
        if (r == null || !r.text.contains(contains, true)) { fails++; println("FAIL '$phrase' -> '${r?.text}' (wanted '$contains')") } else println("ok   '$phrase' -> \"${r.text}\"")
    }

    expectDev("Pixel, increase volume.", "perform:volume_up:")
    expectDev("Hey Pixel, turn the volume down", "perform:volume_down:")
    expectDev("can you turn it up please", "perform:volume_up:")
    expectDev("set volume to 40 percent", "perform:volume_set:40")
    expectDev("Pixel, mute.", "perform:mute:")
    expectDev("unmute", "perform:unmute:")
    expectDev("Pixel, open YouTube.", "open:youtube")
    expectDev("open Chrome", "open:chrome")
    expectDev("launch the spotify app", "open:spotify")
    expectDev("Pixel, go home.", "perform:go_home:")
    expectDev("lock the screen", "perform:lock_screen:")
    expectDev("Pixel, turn the screen brightness down.", "perform:brightness_down:")
    expectDev("brightness to 30", "perform:brightness_set:30")
    expectDev("Pixel, play music.", "perform:media_play:")
    expectDev("pause", "perform:media_pause:")
    expectDev("Pixel, next song.", "perform:media_next:")
    expectDev("Pixel, previous song.", "perform:media_previous:")
    expectDev("skip", "perform:media_next:")

    expectRem("set a timer for 10 minutes", "add:timer:Timer:10min")
    expectRem("Hey Pixel, set a timer for twenty five minutes", "add:timer:Timer:25min")
    expectRem("timer 1 hour 30 minutes", "add:timer:Timer:90min")
    expectRem("remind me to stretch in 15 minutes", "add:reminder:stretch:15min")
    expectRem("cancel the timer", "cancel:alarm")  // last call wins (timer then alarm)

    expectText("what time is it", "M")   // any reply containing the AM/PM time
    expectText("what's the date", "It's")
    // custom commands are matched before everything else (Settings > My commands)
    fun custom(phrase: String, want: String?) {
        val c = router.matchCustom(phrase)
        val got = c?.let { "${it.kind}:${it.arg.ifEmpty { it.reply }}" }
        if (got != want) { fails++; println("FAIL custom '$phrase' -> $got (wanted $want)") } else println("ok   custom '$phrase' -> $got")
    }
    custom("good night", "say:Sleep tight!"); custom("Hey Pixel, good night!", "say:Sleep tight!")
    custom("pixel start my work music please", "pc_youtube:lofi hip hop")      // longest contained phrase beats the shorter "work"
    custom("work", "pc_phrase:open docs"); custom("I like to network", null); custom("what time is it", null)
    expectText("hello", "", online = false, ai = false)
    expectText("what's the weather", "weather", online = false, ai = false)
    expectText("explain quantum computing", "I can still do", online = false, ai = false)

    // must reach the AI when it is available
    expectAi("what's the weather like today")
    expectAi("what's the latest AI news")
    expectAi("tell me a joke")
    expectAi("how do I reverse a linked list in python")
    expectAi("open source software is great, tell me why")

    fun expectDb(phrase: String, want: String) {
        db.log.clear(); val r = router.route(phrase, true, true)
        if (r == null || db.log.lastOrNull() != want) { fails++; println("FAIL '$phrase' -> db=${db.log} reply=${r?.text} (wanted $want)") } else println("ok   '$phrase' -> $want | \"${r.text}\"")
    }
    expectDb("Pixel, remember that my favorite color is blue", "mem:My favorite color is blue")
    expectDb("add buy milk to my to-do list", "todo:buy milk")
    expectDb("add a task: call mom", "todo:call mom")
    expectDb("take a note that the wifi password is on the fridge", "note:the wifi password is on the fridge")
    expectText("what's on my to do list", "buy milk")
    expectText("what do you remember", "jazz")

    // reminder with clock time goes local and says the time
    val r = router.route("remind me to study at 8 PM", true, true)
    val ok = r != null && r.text.contains("8 PM") && rem.last.startsWith("add:reminder:study")
    if (!ok) { fails++; println("FAIL remind clock -> ${r?.text} / ${rem.last}") } else println("ok   'remind me to study at 8 PM' -> \"${r!!.text}\" (${rem.last})")

    // Daily Korean word triggers (English, Korean, Nepali)
    expectText("Korean word of today", "일정")
    expectText("today's Korean word", "il-jeong")
    expectText("오늘의 한국어 단어", "schedule")
    expectText("आजको कोरियन शब्द", "일정")

    // Nepali & Korean greetings
    expectText("नमस्ते", "पिक्सेल", online = false, ai = false)
    expectText("안녕하세요", "픽셀", online = false, ai = false)

    // Camera look trigger when unhooked reports clearly
    expectText("what do you see", "camera", online = false, ai = false)

    // v2.0.1 overlay & RPS triggers
    val wt = router.route("what is weather and time", false, false)
    check_r("weather_time overlay", wt != null && wt.overlay == "weather_time")
    val kw = router.route("What's today korean word?", false, false)
    check_r("korean_word overlay", kw != null && kw.overlay == "korean_word")
    val rps = router.route("play rock paper scissors", false, false)
    check_r("rps overlay", rps != null && rps.overlay == "rps")
    val rpsNe = router.route("ढुङ्गा कागज कैंची", false, false)
    check_r("rps nepali", rpsNe != null && rpsNe.overlay == "rps")
    val neTime = router.route("समय कति भयो", false, false)
    check_r("nepali time overlay", neTime != null && neTime.overlay == "weather_time")

    // v3 rematch / quit & expressive emotions
    val rematch = router.route("rematch", false, false)
    check_r("rps rematch", rematch != null && rematch.overlay == "rps")
    val quitRps = router.route("quit game", false, false)
    check_r("rps quit", quitRps != null && quitRps.text.contains("game over", true))
    check_r("emo smug trigger", router.route("smug face", false, false)?.emotion == Emotion.SMUG)
    check_r("emo shocked trigger", router.route("act shocked", false, false)?.emotion == Emotion.SHOCKED)
    check_r("emo sulking trigger", router.route("emo mode", false, false)?.emotion == Emotion.SULKING)
    check_r("emo hyped trigger", router.route("get hyped", false, false)?.emotion == Emotion.HYPED)
    println(if (fails == 0) "ROUTER: ALL PASSED" else "ROUTER: $fails FAILED")
}
