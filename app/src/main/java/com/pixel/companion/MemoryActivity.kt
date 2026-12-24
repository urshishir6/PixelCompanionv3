package com.pixel.companion

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

/** See, add, delete and export everything Pixel remembers. */
class MemoryActivity : Activity() {
    private lateinit var core: PixelCore
    private lateinit var pal: Palette
    private lateinit var box: LinearLayout
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        core = (application as PixelApp).core; pal = Themes.resolve(core.prefs.theme)
        val sv = ScrollView(this).apply { setBackgroundColor(pal.bg) }
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(48)) }
        sv.addView(box); setContentView(sv)
        render()
    }

    private fun title(t: String) = box.addView(TextView(this).apply { text = t; textSize = 18f; setTextColor(pal.accent); setPadding(0, dp(22), 0, dp(4)) })

    private fun row(text: String, sub: String? = null, onDelete: () -> Unit) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
        val tv = TextView(this).apply { this.text = if (sub != null) "$text\n$sub" else text; setTextColor(pal.text); textSize = 15f }
        r.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(Button(this).apply { this.text = "Delete"; isAllCaps = false; setOnClickListener { onDelete(); render() } })
        box.addView(r)
    }

    private fun empty() = box.addView(TextView(this).apply { text = "Nothing here."; setTextColor(pal.sub) })

    private fun render() {
        box.removeAllViews()
        box.addView(TextView(this).apply { text = "What Pixel remembers"; textSize = 24f; setTextColor(pal.text) })
        if (!core.prefs.memoryEnabled) box.addView(TextView(this).apply { text = "Memory is turned off: nothing new is being saved."; setTextColor(Color.parseColor("#FFB45E")) })
        val df = DateFormat.getDateInstance(DateFormat.MEDIUM)

        title("Facts & preferences")
        val mem = core.db.memories(); if (mem.isEmpty()) empty()
        mem.forEach { m -> row(m.text, df.format(Date(m.ts))) { core.db.deleteMemory(m.id) } }
        box.addView(Button(this).apply { text = "Add a memory"; isAllCaps = false; setOnClickListener { prompt("Something for Pixel to remember") { core.db.addMemory(it); render() } } })

        title("To-do list")
        val td = core.db.todos(); if (td.isEmpty()) empty()
        td.forEach { t -> row(t.text) { core.db.deleteTodo(t.id) } }

        title("Notes")
        val nt = core.db.notes(); if (nt.isEmpty()) empty()
        nt.forEach { n -> row(n.text, df.format(Date(n.ts))) { core.db.deleteNote(n.id) } }

        title("Pending reminders, timers & alarms")
        val rs = core.db.pendingReminders(); if (rs.isEmpty()) empty()
        val tf = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        rs.forEach { r -> row("${r.kind}: ${r.text}", tf.format(Date(r.at))) { core.reminders.cancel(r.id) } }

        title("My commands")
        val cc = core.db.customs(); if (cc.isEmpty()) empty()
        cc.forEach { c -> row("\"${c.phrase}\"", CommandEditor.describe(c)) { core.db.deleteCustom(c.id) } }
        box.addView(Button(this).apply { text = "+ Add a command"; isAllCaps = false; setOnClickListener { CommandEditor.showAdd(this@MemoryActivity, core.db) { render() } } })

        title("Daily Korean Words (TOPIK II Level 3)")
        val words = core.db.dailyKoreanWords(20)
        if (words.isEmpty()) empty()
        words.forEach { w ->
            row("${w.wordDate}  •  ${w.wordKr} (${w.romanization})", "${w.meaningEnNe}\nExample: ${w.exampleKr}  •  Reviews: ${w.reviewCount}") {
                core.db.deleteKoreanWord(w.id)
            }
        }
        box.addView(Button(this).apply {
            text = "Add / show today's Korean word"
            isAllCaps = false
            setOnClickListener { core.db.getOrCreateTodayKoreanWord(); render() }
        })

        title("Manage")
        box.addView(Button(this).apply { text = "Export everything (JSON)"; isAllCaps = false; setOnClickListener {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Pixel memory export").putExtra(Intent.EXTRA_TEXT, core.db.exportJson()), "Export")) } })
        box.addView(Button(this).apply { text = "Clear conversation history"; isAllCaps = false; setOnClickListener { core.clearHistory(); Toast.makeText(context, "History cleared", Toast.LENGTH_SHORT).show() } })
        box.addView(Button(this).apply { text = "Delete all memories"; isAllCaps = false; setOnClickListener {
            AlertDialog.Builder(context).setMessage("Delete every saved memory?").setPositiveButton("Delete") { _, _ -> core.db.clearMemories(); render() }.setNegativeButton("Cancel", null).show() } })
    }

    private fun prompt(title: String, done: (String) -> Unit) {
        val et = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        AlertDialog.Builder(this).setTitle(title).setView(et).setPositiveButton("OK") { _, _ -> if (et.text.isNotBlank()) done(et.text.toString()) }.setNegativeButton("Cancel", null).show()
    }
}
