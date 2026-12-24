package com.pixel.companion

import android.app.Activity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast

/**
 * Modular settings section builder for PIXEL v3 emo-robot sound banks, per-state volumes,
 * mute toggles, emo angst slider, and sound preview pad.
 */
object SettingsSections {
    fun buildSoundBankSection(
        act: Activity,
        p: Prefs,
        header: (String) -> Unit,
        note: (String) -> Unit,
        toggle: (String, Boolean, (Boolean) -> Unit) -> Unit,
        slider: (String, Int, Int, Int, (Int) -> String, (Int) -> Unit) -> Unit,
        button: (String, () -> Unit) -> Button,
        box: LinearLayout
    ) {
        header("Emo-Robot State Sound System (v3)")
        note("Procedural stereo synth with pitch envelopes, bitcrush, low-pass sweep, mini metallic reverb, and automatic ducking under TTS speech & wake-word barge-in.")
        toggle("Enable emo-robot state sounds", p.soundFxEnabled) { p.soundFxEnabled = it }
        slider("Master sound volume", 0, 100, (p.soundFxVolume * 100).toInt(), { "$it%" }) { p.soundFxVolume = it / 100f }
        slider("Emo angst (pitch-drop & filter sweep)", 0, 100, (p.emoAngst * 100).toInt(), { "$it%" }) { p.emoAngst = it / 100f }

        slider("Wake / Listening volume", 0, 100, (p.sfxVolWake * 100).toInt(), { "$it%" }) { p.sfxVolWake = it / 100f }
        toggle("Mute Wake / Listening bank", p.sfxMuteWake) { p.sfxMuteWake = it }
        slider("Thinking volume", 0, 100, (p.sfxVolThinking * 100).toInt(), { "$it%" }) { p.sfxVolThinking = it / 100f }
        toggle("Mute Thinking bank", p.sfxMuteThinking) { p.sfxMuteThinking = it }
        slider("Happy / Win volume", 0, 100, (p.sfxVolHappy * 100).toInt(), { "$it%" }) { p.sfxVolHappy = it / 100f }
        toggle("Mute Happy / Win bank", p.sfxMuteHappy) { p.sfxMuteHappy = it }
        slider("Sad / Lose / Emo volume", 0, 100, (p.sfxVolSad * 100).toInt(), { "$it%" }) { p.sfxVolSad = it / 100f }
        toggle("Mute Sad / Lose / Emo bank", p.sfxMuteSad) { p.sfxMuteSad = it }
        slider("Surprised / Alert / Error volume", 0, 100, (p.sfxVolAlert * 100).toInt(), { "$it%" }) { p.sfxVolAlert = it / 100f }
        toggle("Mute Surprised / Alert / Error bank", p.sfxMuteAlert) { p.sfxMuteAlert = it }
        slider("Sleep / Idle volume", 0, 100, (p.sfxVolSleep * 100).toInt(), { "$it%" }) { p.sfxVolSleep = it / 100f }
        toggle("Mute Sleep / Idle bank", p.sfxMuteSleep) { p.sfxMuteSleep = it }

        note("Sound preview pad:")
        val pad = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        for ((lbl, kind) in listOf(
            "Wake" to SoundFx.Kind.WAKE,
            "Think" to SoundFx.Kind.THINKING,
            "Win" to SoundFx.Kind.HAPPY,
            "Sad" to SoundFx.Kind.SAD
        )) {
            pad.addView(Button(act).apply {
                text = lbl; isAllCaps = false
                setOnClickListener { SoundFx.previewBank(p, kind) { msg -> act.runOnUiThread { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show() } } }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        box.addView(pad)
        val pad2 = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        for ((lbl, kind) in listOf(
            "Reveal" to SoundFx.Kind.RPS_REVEAL,
            "Error" to SoundFx.Kind.ERROR,
            "Pop" to SoundFx.Kind.BALLOON_POP,
            "Sleep" to SoundFx.Kind.SLEEP
        )) {
            pad2.addView(Button(act).apply {
                text = lbl; isAllCaps = false
                setOnClickListener { SoundFx.previewBank(p, kind) { msg -> act.runOnUiThread { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show() } } }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        box.addView(pad2)

        button("Test full emo-robot sound sequence") {
            SoundFx.playTestSequence(p) { msg ->
                act.runOnUiThread { Toast.makeText(act, msg, Toast.LENGTH_LONG).show() }
            }
        }
    }
}
