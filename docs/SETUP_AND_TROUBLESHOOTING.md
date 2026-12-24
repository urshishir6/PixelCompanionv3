# PixelCompanion Setup & Troubleshooting Guide

## 1. Building & Sideloading the APK
1. Push the project to GitHub to trigger `.github/workflows/build.yml`, or build locally with Java 17 + Gradle 8.9:
   ```bash
   gradle --no-daemon :app:assembleDebug :app:assembleRelease
   ```
2. Install on your Android tablet over USB:
   ```bash
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```
3. On Android 14+, open Pixel once after reboot so the foreground service (`microphone|camera`) starts cleanly.

### Low-RAM / Fallback Mode
If full voice/LLM models run slowly on an older tablet:
- Open **Settings → ESP32 Bridge & Lite Tablet HUD → Open Lite Tablet HUD** for the lightweight WebView HUD showing Pixel's face, backend state, and today's Korean word.
- `ThermalGuard` automatically throttles camera FPS (to `0–1 fps`) and LLM context turns when free JVM heap drops below 320 MB / 160 MB.

## 2. PC Server & Auto-Discovery (`pixel_pc/`)
1. Start the server on your PC (Windows/macOS/Linux):
   ```bash
   python3 pixel_pc/pixel_server.py
   ```
2. Optional setup for Whisper STT + Edge neural TTS (including Nepali voices):
   ```bash
   python3 pixel_pc/pixel_server.py --setup
   ```
3. In the tablet app: **Settings → Find my PC on this WiFi**, enter the pairing code printed by `pixel_server.py`, and tap **Test connection**.
4. **USB fallback (no WiFi needed):**
   ```bash
   adb reverse tcp:8765 tcp:8765
   ```
   Then set **PC address** to `127.0.0.1` and port `8765`.
5. **Hybrid auto-switching:** Pixel polls `/heartbeat` every 20 s when connected (every 8 s when offline) and auto-rediscovers the PC over UDP port `8766`. If the PC sleeps or drops mid-turn, Pixel silently switches to `LOCAL_TABLET` mode.

## 3. Nepali (`ne-NP`) Voice & TTS Setup
- **Via PC (`edge-tts`):** Select `ne-NP-HemkalaNeural` (female) or `ne-NP-SagarNeural` (male) under **Settings → Voice**.
- **On-tablet offline TTS:**
  1. Open **Android Settings → System → Languages & input → Text-to-speech output → Google Speech Services → Install voice data → Nepali (Nepal)**.
  2. Return to Pixel **Settings → Check Nepali (ne-NP) TTS voice pack** to confirm availability.
  3. If missing, Pixel reports the status clearly and optionally falls back to Hindi (`hi-IN`) when *Fallback to Hindi* is enabled.

## 4. Camera Perception ("Sees Me") & Privacy
- Disabled by default until enabled in **Settings → Camera Perception**.
- Tap **Grant camera permission** (or accept the Android runtime prompt).
- Tune **Camera frame rate cap** (`0–5 fps`) to balance responsiveness and battery.
- Frames are analyzed locally on-tablet (luminance, coarse motion, gaze bias) and never recorded. Only an explicit `"what do you see?"` query sends a tiny JPEG snapshot to your PC's `/vision` endpoint when `PC_HYBRID` is active.

## 5. On-Tablet Local LLM (Optional)
- Run any OpenAI-compatible local model server (e.g., `llama.cpp`'s `llama-server` on `http://127.0.0.1:8080`).
- Enable **Settings → Hybrid Backend & On-Tablet Local LLM** and set the URL and model name.
- When the PC is unreachable, `HybridLlmProvider` routes seamlessly to this local endpoint.

## 6. ESP32 Companion Bridge
- Flash `esp32_bridge/pixel_bridge.ino` using PlatformIO (`pio run -t upload`) or Arduino IDE with `ArduinoJson`.
- Follow `esp32_bridge/PROTOCOL.md` for wiring status RGB LEDs, buzzer, buttons (`wake`, `korean_word`), optional PIR sensor, servo, and I2C LCD.
- Enable **Settings → ESP32 companion bridge** and enter the ESP32 host/port (default `8787`) for TCP bridge mode.
