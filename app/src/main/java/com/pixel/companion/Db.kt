package com.pixel.companion

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Memory(val id: Long, val text: String, val ts: Long)
data class ChatMsg(val role: String, val text: String)
data class Reminder(val id: Long, val text: String, val at: Long, val kind: String, val done: Boolean)
data class Todo(val id: Long, val text: String, val done: Boolean)
data class Note(val id: Long, val text: String, val ts: Long)
/** kind: say | tablet_app | pc_phrase | pc_url | pc_action | pc_youtube. */
data class CustomCmd(val id: Long, val phrase: String, val reply: String, val kind: String = "say", val arg: String = "")
data class DailyKoreanWord(
    val id: Long,
    val wordDate: String,
    val wordKr: String,
    val romanization: String,
    val meaningEnNe: String,
    val exampleKr: String,
    val learnedAt: Long,
    val reviewCount: Int
)
data class PerceptionLog(val id: Long, val eventType: String, val summary: String, val luminance: Float, val motionScore: Float, val ts: Long)
data class LinkLog(val id: Long, val backendMode: String, val event: String, val detail: String, val ts: Long)
data class RpsMatch(val id: Long, val userMove: String, val pixelMove: String, val outcome: String, val source: String, val ts: Long)

/** Plain SQLite (no Room/kapt), schema v4 adds `rps_stats` and `rps_matches`. */
open class Db(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "pixel.db", null, 4) {
    override fun onCreate(d: SQLiteDatabase) {
        d.execSQL("CREATE TABLE memories(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, ts INTEGER)")
        d.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT, text TEXT, ts INTEGER)")
        d.execSQL("CREATE TABLE reminders(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, at INTEGER, kind TEXT, done INTEGER DEFAULT 0)")
        d.execSQL("CREATE TABLE notes(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, ts INTEGER)")
        d.execSQL("CREATE TABLE todos(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, done INTEGER DEFAULT 0, ts INTEGER)")
        d.execSQL("CREATE TABLE custom(id INTEGER PRIMARY KEY AUTOINCREMENT, phrase TEXT, reply TEXT, kind TEXT DEFAULT 'say', arg TEXT DEFAULT '')")
        createV3Tables(d)
        createV4Tables(d)
    }

    private fun createV3Tables(d: SQLiteDatabase) {
        d.execSQL(
            """CREATE TABLE IF NOT EXISTS daily_korean_words(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                word_date TEXT NOT NULL UNIQUE,
                word_kr TEXT NOT NULL,
                romanization TEXT NOT NULL,
                meaning_en_ne TEXT NOT NULL,
                example_kr TEXT NOT NULL,
                learned_at INTEGER NOT NULL,
                review_count INTEGER NOT NULL DEFAULT 0
            )"""
        )
        d.execSQL(
            """CREATE TABLE IF NOT EXISTS perception_logs(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                event_type TEXT NOT NULL,
                summary TEXT NOT NULL,
                luminance REAL DEFAULT 0,
                motion_score REAL DEFAULT 0,
                ts INTEGER NOT NULL
            )"""
        )
        d.execSQL(
            """CREATE TABLE IF NOT EXISTS link_logs(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                backend_mode TEXT NOT NULL,
                event TEXT NOT NULL,
                detail TEXT DEFAULT '',
                ts INTEGER NOT NULL
            )"""
        )
    }

    private fun createV4Tables(d: SQLiteDatabase) {
        d.execSQL(
            """CREATE TABLE IF NOT EXISTS rps_stats(
                id INTEGER PRIMARY KEY CHECK (id = 1),
                user_wins INTEGER NOT NULL DEFAULT 0,
                pixel_wins INTEGER NOT NULL DEFAULT 0,
                draws INTEGER NOT NULL DEFAULT 0,
                current_streak INTEGER NOT NULL DEFAULT 0,
                best_streak INTEGER NOT NULL DEFAULT 0,
                last_winner TEXT NOT NULL DEFAULT 'none'
            )"""
        )
        d.execSQL(
            """CREATE TABLE IF NOT EXISTS rps_matches(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_move TEXT NOT NULL,
                pixel_move TEXT NOT NULL,
                outcome TEXT NOT NULL,
                source TEXT NOT NULL DEFAULT 'manual',
                ts INTEGER NOT NULL
            )"""
        )
    }

    override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) {
            d.execSQL("ALTER TABLE custom ADD COLUMN kind TEXT DEFAULT 'say'")
            d.execSQL("ALTER TABLE custom ADD COLUMN arg TEXT DEFAULT ''")
            d.execSQL("UPDATE custom SET kind='tablet_app', arg=substr(reply, 6) WHERE reply LIKE 'open:%'")
        }
        if (o < 3) {
            createV3Tables(d)
        }
        if (o < 4) {
            createV4Tables(d)
        }
    }

    // ---- memories ----
    open fun addMemory(text: String): Long {
        val t = text.trim(); if (t.isEmpty()) return -1
        readableDatabase.rawQuery("SELECT id FROM memories WHERE lower(text)=lower(?)", arrayOf(t)).use { if (it.moveToFirst()) return it.getLong(0) }
        return writableDatabase.insert("memories", null, ContentValues().apply { put("text", t); put("ts", System.currentTimeMillis()) })
    }
    open fun memories(): List<Memory> = readableDatabase.rawQuery("SELECT id,text,ts FROM memories ORDER BY id DESC", null).use { c ->
        val l = ArrayList<Memory>(); while (c.moveToNext()) l += Memory(c.getLong(0), c.getString(1), c.getLong(2)); l }
    fun deleteMemory(id: Long) { writableDatabase.delete("memories", "id=?", arrayOf(id.toString())) }
    fun clearMemories() { writableDatabase.delete("memories", null, null) }

    // ---- conversation history ----
    fun addMessage(role: String, text: String) {
        writableDatabase.insert("messages", null, ContentValues().apply { put("role", role); put("text", text); put("ts", System.currentTimeMillis()) })
        writableDatabase.execSQL("DELETE FROM messages WHERE id NOT IN (SELECT id FROM messages ORDER BY id DESC LIMIT 200)")
    }
    fun recentMessages(n: Int): List<ChatMsg> = readableDatabase.rawQuery(
        "SELECT role,text FROM messages ORDER BY id DESC LIMIT ?", arrayOf(n.toString())).use { c ->
        val l = ArrayList<ChatMsg>(); while (c.moveToNext()) l += ChatMsg(c.getString(0), c.getString(1)); l.reversed() }
    fun clearMessages() { writableDatabase.delete("messages", null, null) }

    // ---- reminders / timers / alarms ----
    fun addReminder(text: String, at: Long, kind: String): Long =
        writableDatabase.insert("reminders", null, ContentValues().apply { put("text", text); put("at", at); put("kind", kind); put("done", 0) })
    fun reminder(id: Long): Reminder? = readableDatabase.rawQuery("SELECT id,text,at,kind,done FROM reminders WHERE id=?", arrayOf(id.toString())).use {
        if (it.moveToFirst()) Reminder(it.getLong(0), it.getString(1), it.getLong(2), it.getString(3), it.getInt(4) == 1) else null }
    fun pendingReminders(): List<Reminder> = readableDatabase.rawQuery(
        "SELECT id,text,at,kind,done FROM reminders WHERE done=0 ORDER BY at", null).use { c ->
        val l = ArrayList<Reminder>(); while (c.moveToNext()) l += Reminder(c.getLong(0), c.getString(1), c.getLong(2), c.getString(3), false); l }
    fun markReminderDone(id: Long) { writableDatabase.execSQL("UPDATE reminders SET done=1 WHERE id=?", arrayOf<Any>(id)) }
    fun deleteReminder(id: Long) { writableDatabase.delete("reminders", "id=?", arrayOf(id.toString())) }

    // ---- notes / todos ----
    open fun addNote(text: String): Long = writableDatabase.insert("notes", null, ContentValues().apply { put("text", text.trim()); put("ts", System.currentTimeMillis()) })
    fun notes(): List<Note> = readableDatabase.rawQuery("SELECT id,text,ts FROM notes ORDER BY id DESC", null).use { c ->
        val l = ArrayList<Note>(); while (c.moveToNext()) l += Note(c.getLong(0), c.getString(1), c.getLong(2)); l }
    fun deleteNote(id: Long) { writableDatabase.delete("notes", "id=?", arrayOf(id.toString())) }

    open fun addTodo(text: String): Long = writableDatabase.insert("todos", null, ContentValues().apply { put("text", text.trim()); put("done", 0); put("ts", System.currentTimeMillis()) })
    open fun todos(includeDone: Boolean = false): List<Todo> = readableDatabase.rawQuery(
        "SELECT id,text,done FROM todos ${if (includeDone) "" else "WHERE done=0"} ORDER BY id", null).use { c ->
        val l = ArrayList<Todo>(); while (c.moveToNext()) l += Todo(c.getLong(0), c.getString(1), c.getInt(2) == 1); l }
    fun completeTodo(id: Long) { writableDatabase.execSQL("UPDATE todos SET done=1 WHERE id=?", arrayOf<Any>(id)) }
    fun deleteTodo(id: Long) { writableDatabase.delete("todos", "id=?", arrayOf(id.toString())) }

    // ---- custom commands ----
    fun addCustom(phrase: String, kind: String, arg: String, reply: String = ""): Long = writableDatabase.insert("custom", null, ContentValues().apply {
        put("phrase", phrase.lowercase().trim()); put("kind", kind); put("arg", arg.trim()); put("reply", reply.trim()) })
    open fun customs(): List<CustomCmd> = readableDatabase.rawQuery("SELECT id,phrase,reply,kind,arg FROM custom ORDER BY id", null).use { c ->
        val l = ArrayList<CustomCmd>(); while (c.moveToNext()) l += CustomCmd(c.getLong(0), c.getString(1), c.getString(2) ?: "", c.getString(3) ?: "say", c.getString(4) ?: ""); l }
    fun deleteCustom(id: Long) { writableDatabase.delete("custom", "id=?", arrayOf(id.toString())) }

    // ---- daily Korean words ----
    open fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    open fun getOrCreateTodayKoreanWord(dateKey: String = todayKey(), overrideSeed: KoreanWordSeed? = null): DailyKoreanWord {
        readableDatabase.rawQuery(
            "SELECT id,word_date,word_kr,romanization,meaning_en_ne,example_kr,learned_at,review_count FROM daily_korean_words WHERE word_date=?",
            arrayOf(dateKey)
        ).use { c ->
            if (c.moveToFirst()) {
                return DailyKoreanWord(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getLong(6), c.getInt(7))
            }
        }
        val seed = overrideSeed ?: run {
            val dayNum = try {
                (SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(dateKey)?.time ?: System.currentTimeMillis()) / 86_400_000L
            } catch (_: Exception) {
                System.currentTimeMillis() / 86_400_000L
            }
            DailyKoreanCurriculum.forDayIndex(dayNum)
        }
        val now = System.currentTimeMillis()
        val id = writableDatabase.insert("daily_korean_words", null, ContentValues().apply {
            put("word_date", dateKey)
            put("word_kr", seed.wordKr)
            put("romanization", seed.romanization)
            put("meaning_en_ne", seed.meaningEnNe)
            put("example_kr", seed.exampleKr)
            put("learned_at", now)
            put("review_count", 0)
        })
        return DailyKoreanWord(id, dateKey, seed.wordKr, seed.romanization, seed.meaningEnNe, seed.exampleKr, now, 0)
    }

    open fun bumpKoreanWordReview(wordDate: String) {
        writableDatabase.execSQL("UPDATE daily_korean_words SET review_count = review_count + 1 WHERE word_date=?", arrayOf<Any>(wordDate))
    }

    open fun dailyKoreanWords(limit: Int = 60): List<DailyKoreanWord> = readableDatabase.rawQuery(
        "SELECT id,word_date,word_kr,romanization,meaning_en_ne,example_kr,learned_at,review_count FROM daily_korean_words ORDER BY word_date DESC LIMIT ?",
        arrayOf(limit.toString())
    ).use { c ->
        val l = ArrayList<DailyKoreanWord>()
        while (c.moveToNext()) l += DailyKoreanWord(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getLong(6), c.getInt(7))
        l
    }

    fun deleteKoreanWord(id: Long) { writableDatabase.delete("daily_korean_words", "id=?", arrayOf(id.toString())) }

    // ---- perception & link logs ----
    fun logPerception(eventType: String, summary: String, luminance: Float, motionScore: Float) {
        writableDatabase.insert("perception_logs", null, ContentValues().apply {
            put("event_type", eventType); put("summary", summary); put("luminance", luminance); put("motion_score", motionScore); put("ts", System.currentTimeMillis())
        })
        writableDatabase.execSQL("DELETE FROM perception_logs WHERE id NOT IN (SELECT id FROM perception_logs ORDER BY id DESC LIMIT 200)")
    }

    fun perceptionLogs(limit: Int = 20): List<PerceptionLog> = readableDatabase.rawQuery(
        "SELECT id,event_type,summary,luminance,motion_score,ts FROM perception_logs ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())
    ).use { c ->
        val l = ArrayList<PerceptionLog>()
        while (c.moveToNext()) l += PerceptionLog(c.getLong(0), c.getString(1), c.getString(2), c.getFloat(3), c.getFloat(4), c.getLong(5))
        l
    }

    fun logLink(backendMode: BackendMode, event: String, detail: String = "") {
        writableDatabase.insert("link_logs", null, ContentValues().apply {
            put("backend_mode", backendMode.code); put("event", event); put("detail", detail.take(240)); put("ts", System.currentTimeMillis())
        })
        writableDatabase.execSQL("DELETE FROM link_logs WHERE id NOT IN (SELECT id FROM link_logs ORDER BY id DESC LIMIT 200)")
    }

    fun linkLogs(limit: Int = 20): List<LinkLog> = readableDatabase.rawQuery(
        "SELECT id,backend_mode,event,detail,ts FROM link_logs ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())
    ).use { c ->
        val l = ArrayList<LinkLog>()
        while (c.moveToNext()) l += LinkLog(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4))
        l
    }

    // ---- RPS stats & match history (v4) ----
    fun loadRpsScore(): RpsScore = readableDatabase.rawQuery(
        "SELECT user_wins,pixel_wins,draws,current_streak,best_streak,last_winner FROM rps_stats WHERE id=1", null
    ).use { c ->
        if (c.moveToFirst()) RpsScore(c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getString(5) ?: "none")
        else RpsScore()
    }

    fun recordRpsMatch(userMove: RpsMove, pixelMove: RpsMove, outcome: RpsOutcome, source: String, updated: RpsScore) {
        writableDatabase.insertWithOnConflict("rps_stats", null, ContentValues().apply {
            put("id", 1)
            put("user_wins", updated.userWins)
            put("pixel_wins", updated.pixelWins)
            put("draws", updated.draws)
            put("current_streak", updated.currentStreak)
            put("best_streak", updated.bestStreak)
            put("last_winner", updated.lastWinner)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.insert("rps_matches", null, ContentValues().apply {
            put("user_move", userMove.name.lowercase())
            put("pixel_move", pixelMove.name.lowercase())
            put("outcome", outcome.name.lowercase())
            put("source", source)
            put("ts", System.currentTimeMillis())
        })
        writableDatabase.execSQL("DELETE FROM rps_matches WHERE id NOT IN (SELECT id FROM rps_matches ORDER BY id DESC LIMIT 200)")
    }

    fun rpsMatches(limit: Int = 30): List<RpsMatch> = readableDatabase.rawQuery(
        "SELECT id,user_move,pixel_move,outcome,source,ts FROM rps_matches ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())
    ).use { c ->
        val l = ArrayList<RpsMatch>()
        while (c.moveToNext()) l += RpsMatch(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5))
        l
    }

    fun wipeAll() {
        for (t in listOf("memories", "messages", "reminders", "notes", "todos", "custom", "daily_korean_words", "perception_logs", "link_logs", "rps_stats", "rps_matches")) {
            writableDatabase.delete(t, null, null)
        }
    }

    /** Everything the user stored, as JSON (the pairing code is never included). */
    fun exportJson(): String {
        val o = JSONObject()
        o.put("memories", JSONArray().also { a -> memories().forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("ts", it.ts)) } })
        o.put("notes", JSONArray().also { a -> notes().forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("ts", it.ts)) } })
        o.put("todos", JSONArray().also { a -> todos(true).forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("done", it.done)) } })
        o.put("reminders", JSONArray().also { a -> pendingReminders().forEach { a.put(JSONObject().put("id", it.id).put("text", it.text).put("at", it.at).put("kind", it.kind)) } })
        o.put("custom_commands", JSONArray().also { a -> customs().forEach { a.put(JSONObject().put("phrase", it.phrase).put("kind", it.kind).put("arg", it.arg).put("reply", it.reply)) } })
        o.put("daily_korean_words", JSONArray().also { a -> dailyKoreanWords(365).forEach {
            a.put(JSONObject().put("word_date", it.wordDate).put("word_kr", it.wordKr).put("romanization", it.romanization)
                .put("meaning_en_ne", it.meaningEnNe).put("example_kr", it.exampleKr).put("review_count", it.reviewCount))
        } })
        o.put("perception_logs", JSONArray().also { a -> perceptionLogs(50).forEach {
            a.put(JSONObject().put("event_type", it.eventType).put("summary", it.summary).put("luminance", it.luminance.toDouble()).put("ts", it.ts))
        } })
        o.put("link_logs", JSONArray().also { a -> linkLogs(50).forEach {
            a.put(JSONObject().put("backend_mode", it.backendMode).put("event", it.event).put("detail", it.detail).put("ts", it.ts))
        } })
        val rs = loadRpsScore()
        o.put("rps_stats", JSONObject().put("user_wins", rs.userWins).put("pixel_wins", rs.pixelWins).put("draws", rs.draws)
            .put("current_streak", rs.currentStreak).put("best_streak", rs.bestStreak).put("last_winner", rs.lastWinner))
        o.put("rps_matches", JSONArray().also { a -> rpsMatches(100).forEach {
            a.put(JSONObject().put("user_move", it.userMove).put("pixel_move", it.pixelMove).put("outcome", it.outcome).put("source", it.source).put("ts", it.ts))
        } })
        return o.toString(2)
    }
}
