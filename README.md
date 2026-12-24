# PIXEL v4 - free, PC-powered EMO-style desk robot

Tablet app (Kotlin) + a small Python server on your PC. **Nothing paid, no API keys, no accounts.**

- **Brain:** Ollama on your PC (your Qwen model, auto-detected)
- **Ears:** Whisper on your PC (the tablet records after "Hey Pixel", sends only that clip to your PC)
- **Voice:** Microsoft neural voices via edge-tts on your PC (human-like, free); falls back to the tablet voice if the PC is off
- **Wake word:** Vosk, fully offline on the tablet
- **Weather / news / facts:** Open-Meteo, Google News RSS, Wikipedia (all keyless)
- **PC control:** open YouTube/Chrome/sites/apps, search/play on YouTube, volume, mute, media keys, lock
- **Face:** EMO-style squircle eyes, springy animation, 14 emotions + neutral + love + dizzy

Removed in v3: OpenAI, Claude, Gemini, ElevenLabs, Tavily, Brave, Picovoice, custom-URL AI, and all related settings.

## The "no speech recognizer" bug
Android 11+ hides other apps from an app unless it declares them. v1/v2 didn't declare Google's recognizer or the
text-to-speech engine, so Pixel could not see them. v3 declares both, and also uses your PC's Whisper as the recognizer
whenever the tablet is paired. Android's own recognizer is used only if no PC is paired yet.

## New in v4
- **Auto-connect:** the tablet reconnects by itself when the PC turns on (even if its IP changed); `install_autostart_windows.bat` starts the server at login.
- **More human voice:** Microsoft's "most human" voices by default, optional offline Kokoro, text cleanup ("12°C" -> "12 degrees Celsius"), Qwen prompted to talk like a friend, and a **Test voice** button that shows exactly why you'd be hearing the robotic fallback.
- **Qwen understands commands:** natural phrasing works; fast rules handle the common ones instantly.
- **My commands:** Settings -> My commands -> Add (say something / PC command / open website / play on YouTube / PC action / open tablet app).
- **YouTube plays directly** (first real video), not just search results.
- **Shutdown, restart, sleep, window shortcuts:** shutdown/restart ask "are you sure?" and have a 15-second cancel window.

## Setup
1. **PC:** see `pixel_pc/README_PC.md`: `python pixel_server.py --setup`, start the server, note the address and pairing code.
2. **Tablet:** install the APK, allow microphone, then Settings: Your PC -> Find my PC -> pairing code -> Test connection.
   Then Wake word -> Download wake-word model (40 MB, once). Use *Test voice* and *Test listening* to check everything.

## Honest status
| Item | Status |
|---|---|
| Whole tablet app type-checks against real Android API 33 | Yes, zero errors |
| 72 tablet logic/routing checks incl. custom commands and spoken-text cleanup (`tools/check/run_checks.sh`) | Pass |
| PC server: 52 tests (shutdown flow, YouTube parsing, Qwen interpreter with a fake model, startup files, voice fallback, auth/safety) + real-process test | Pass (Linux, dry-run) |
| Built and run on your tablet | You ran v2/v3. **v4 has not been run by me or you yet** |
| Ollama/Whisper/edge-tts/Kokoro calls, YouTube page parsing against the live site, Windows key presses and shutdown, macOS/Linux commands, auto-reconnect over real WiFi | Written to documented behaviour; **not executed in my sandbox** (YouTube parsing was tested on a sample page, not the live site) |

## Limits
- Vosk wake word uses more battery than a dedicated engine and can mishear; tap-to-talk is the fallback.
- If your PC is off, Pixel can still do timers, reminders, volume, apps, notes, to-dos, memory and weather, but cannot chat or understand speech (except via Android's recognizer when no PC is paired).
- Plain HTTP on your LAN, protected by the pairing code. Use a trusted network or USB.
- Small local models answer simple questions well but can be wrong on facts; Pixel adds live weather, headlines and Wikipedia snippets to help.
- Android needs a foreground "microphone" notification for background listening; open Pixel once after a reboot (Android 14+).
