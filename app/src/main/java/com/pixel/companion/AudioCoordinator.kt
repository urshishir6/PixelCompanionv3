package com.pixel.companion

/**
 * Coordinates TTS speech, WakeWord barge-in, and Emo-Robot SoundFx ducking so background
 * cues cleanly attenuate while Pixel is listening or speaking.
 */
class AudioCoordinator(private val prefs: Prefs, private val speaker: Speaker) {
    fun onListeningStarted() {
        SoundFx.setDucked(true)
        SoundFx.play(prefs, SoundFx.Kind.LISTENING)
    }

    fun onWakeTriggered() {
        SoundFx.setDucked(true)
        SoundFx.play(prefs, SoundFx.Kind.WAKE)
    }

    fun onThinkingStarted() {
        SoundFx.setDucked(false)
        SoundFx.play(prefs, SoundFx.Kind.THINKING)
    }

    fun onSpeechStarted() {
        SoundFx.setDucked(true)
    }

    fun onSpeechFinished() {
        SoundFx.setDucked(false)
    }

    fun onEmotionCue(emotion: Emotion) {
        when (emotion) {
            Emotion.PROUD, Emotion.HYPED -> SoundFx.play(prefs, SoundFx.Kind.PROUD)
            Emotion.SMUG -> SoundFx.play(prefs, SoundFx.Kind.HAPPY)
            Emotion.SHOCKED, Emotion.SURPRISED -> SoundFx.play(prefs, SoundFx.Kind.SURPRISED)
            Emotion.SULKING -> SoundFx.play(prefs, SoundFx.Kind.EMO)
            Emotion.ALERT -> SoundFx.play(prefs, SoundFx.Kind.ALERT)
            Emotion.RETRY_ERROR -> SoundFx.play(prefs, SoundFx.Kind.ERROR)
            else -> {}
        }
    }

    fun stopSpeechAndUnduck() {
        speaker.stop()
        SoundFx.setDucked(false)
    }
}
