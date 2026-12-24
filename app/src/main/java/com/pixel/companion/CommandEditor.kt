package com.pixel.companion

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/** The "Add a command" form shared by Settings and the Memory screen. */
object CommandEditor {
    private val kinds = listOf(
        "say" to "Say something",
        "pc_phrase" to "Do something on my PC (e.g. play lofi on YouTube)",
        "pc_youtube" to "Play something on YouTube (PC)",
        "pc_url" to "Open a website on my PC",
        "pc_action" to "Run a PC action (volume, lock, shutdown...)",
        "tablet_app" to "Open an app on this tablet")

    private val pcActions = listOf(
        "volume_up" to "Volume up", "volume_down" to "Volume down", "mute" to "Mute", "unmute" to "Unmute",
        "media_play" to "Play / resume", "media_pause" to "Pause", "media_next" to "Next track", "media_prev" to "Previous track",
        "lock" to "Lock the PC", "sleep" to "Put the PC to sleep", "shutdown" to "Shut down (asks \"are you sure?\" first)",
        "restart" to "Restart (asks first)", "show_desktop" to "Show desktop", "switch_window" to "Switch window",
        "new_tab" to "New browser tab", "close_tab" to "Close browser tab", "refresh" to "Refresh page",
        "fullscreen" to "Full screen", "screenshot" to "Screenshot")

    private val hints = mapOf(
        "say" to "", "pc_phrase" to "What the PC should do, e.g. play lofi hip hop on YouTube",
        "pc_youtube" to "What to play, e.g. lofi hip hop radio", "pc_url" to "Web address, e.g. https://github.com",
        "pc_action" to "", "tablet_app" to "App name, e.g. Spotify")

    fun describe(c: CustomCmd): String = when (c.kind) {
        "say" -> "says \"${c.reply}\""
        "pc_phrase" -> "asks the PC: ${c.arg}"
        "pc_youtube" -> "plays on YouTube: ${c.arg}"
        "pc_url" -> "opens ${c.arg} on the PC"
        "pc_action" -> "PC: ${pcActions.firstOrNull { it.first == c.arg }?.second ?: c.arg}"
        "tablet_app" -> "opens ${c.arg} on the tablet"
        else -> c.reply
    }

    fun showAdd(a: Activity, db: Db, onSaved: () -> Unit) {
        val dp = a.resources.displayMetrics.density
        fun pad(v: Int) = (v * dp).toInt()
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(pad(20), pad(8), pad(20), 0) }
        fun label(t: String) = TextView(a).apply { text = t; textSize = 13f; setPadding(0, pad(12), 0, 0) }
        val phrase = EditText(a).apply { hint = "e.g. work music"; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine() }
        val kind = Spinner(a).apply { adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, kinds.map { it.second }).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) } }
        val arg = EditText(a).apply { inputType = InputType.TYPE_CLASS_TEXT; setSingleLine(); visibility = View.GONE }
        val act = Spinner(a).apply { adapter = ArrayAdapter(a, android.R.layout.simple_spinner_item, pcActions.map { it.second }).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }; visibility = View.GONE }
        val reply = EditText(a).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; hint = "Okay!" }
        val replyLabel = label("Pixel says (optional)")
        box.addView(label("When I say:")); box.addView(phrase)
        box.addView(label("Pixel should:")); box.addView(kind)
        box.addView(arg); box.addView(act)
        box.addView(replyLabel); box.addView(reply)
        kind.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val k = kinds[pos].first
                arg.visibility = if (k == "say" || k == "pc_action") View.GONE else View.VISIBLE
                act.visibility = if (k == "pc_action") View.VISIBLE else View.GONE
                arg.hint = hints[k]
                replyLabel.text = if (k == "say") "What Pixel says" else "Pixel says (optional)"
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        val dlg = AlertDialog.Builder(a).setTitle("New command").setView(android.widget.ScrollView(a).apply { addView(box) })
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val k = kinds[kind.selectedItemPosition].first
            val ph = phrase.text.toString().trim()
            var a1 = arg.text.toString().trim()
            val say = reply.text.toString().trim()
            val problem = when {
                ph.length < 2 -> "Type what you will say."
                k == "say" && say.isEmpty() -> "Type what Pixel should say."
                k != "say" && k != "pc_action" && a1.isEmpty() -> "Fill in the box above."
                else -> null
            }
            if (problem != null) { Toast.makeText(a, problem, Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            if (k == "pc_action") a1 = pcActions[act.selectedItemPosition].first
            if (k == "pc_url" && !a1.startsWith("http://") && !a1.startsWith("https://")) a1 = "https://$a1"
            db.addCustom(ph, k, a1, say)
            dlg.dismiss(); onSaved()
        }
    }
}
