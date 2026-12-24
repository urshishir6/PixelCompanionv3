# Pixel PC server

The PC is Pixel's **brain, ears and voice**, and lets the tablet control your computer. All free, no accounts, no API keys.
**Python 3.8+. The core needs no packages.**

| Job | What runs | Cost |
|---|---|---|
| Brain (chat) | **Ollama** (your Qwen model) | free, local |
| Command understanding | the same **Qwen** (natural phrasing like "turn the thing down a notch") | free, local |
| Ears (speech to text) | **Whisper** (`faster-whisper` or `openai-whisper`) | free, local, private |
| Voice (human-like) | **edge-tts** (Microsoft neural) or optional **Kokoro** (offline) | free |

> Ollama and Qwen only handle **text**. They cannot listen or speak, which is why Whisper and a voice engine run alongside them.

## Quick start
1. Install Python from python.org (Windows: tick "Add to PATH").
2. One time: `python pixel_server.py --setup` (installs Whisper + the voice, and updates edge-tts).
3. Start it: Windows `start_windows.bat`, Mac/Linux `./start_mac_linux.sh`. The window shows your address, pairing code, and whether AI / Ears / Voice are *ready*.
4. Windows Firewall asks once: allow on **Private networks**.
5. Tablet: Settings -> *Your PC* -> *Find my PC* -> pairing code -> *Test connection*.

## Connects by itself when the PC turns on
- **Start with your computer:** run `install_autostart_windows.bat` (or `python pixel_server.py --install-startup` on any OS). It runs hidden at login.
  See the address and code any time with `python pixel_server.py --show-info`. Undo with `--remove-startup`.
- **The tablet keeps looking:** while the PC is off it retries every few seconds. When the PC comes on, even with a new IP address, the tablet finds
  it again on the WiFi and reconnects, then shows "PC connected". (The PC must be logged in, since the server starts at login.)

## What you can say
- **YouTube really plays:** "play lofi on YouTube", "play music in YouTube", "open YouTube and play jazz". The server finds the first real video and
  opens it. If YouTube can't be read it says so and opens the search results instead.
  *Browser autoplay:* Chrome sometimes blocks sound autoplay on a brand-new profile. Click play once on youtube.com and it normally allows it afterwards.
  For guaranteed autoplay install `mpv` + `yt-dlp` and set `"youtube_player": "mpv"` in the config.
- **Volume/media:** volume up/down (by 20), set volume to 30, mute/unmute, play, pause, next, previous.
- **Power:** "shut down my PC", "restart my PC" -> Pixel asks **"Are you sure?"** and listens for yes/no. After yes there is a **15-second countdown**:
  say "cancel shutdown" to stop it. "Put my PC to sleep" runs immediately. Turn power off completely with `"allow_power": false`.
- **Windows/browser:** show desktop, switch window, new tab, close tab, next/previous tab, refresh, full screen, take a screenshot.
- **Open things:** open Chrome / YouTube / Gmail / github.com, "open YouTube in Chrome", search for X on Google/YouTube.
- **Natural phrasing:** if no rule matches, Qwen translates your sentence into one of these same actions (switch off with `"ai_commands": false`).
- **Your own phrases:** on the tablet, Settings -> *My commands* -> *Add a command*.

## Your Ollama model
`ollama list` shows what you have. The server uses `ollama_model` from `~/.pixel_pc/config.json` and **falls back to any installed Qwen**, so a slightly
different tag still works. Thinking output is switched off and stripped; the model is preloaded at start.

## Speech recognition (Whisper)
Edit `whisper_model` in the config: `base.en` (default, fast), `small.en` (more accurate), `small`/`medium` (other languages; also set the tablet's language).

## A human-sounding voice
1. Run `python pixel_server.py --setup` once, and keep the PC online (edge-tts uses Microsoft's service).
2. Tablet: Settings -> Voice -> pick one of the **"most human"** voices (Ava, Andrew, Emma, Brian) and tap **Test voice**.
   It either plays or shows the exact reason it can't. If you hear a robotic voice, the PC voice isn't working: the Test voice message says why.
3. Offline option: `pip install kokoro` (also needs the espeak-ng program), then choose *Kokoro* as the voice engine.
Qwen is also told to write the way people talk, and the tablet rewrites things like "12°C" to "12 degrees Celsius" before speaking.

## Without WiFi: USB
```
python pixel_server.py --host 127.0.0.1
adb reverse tcp:8765 tcp:8765
```
Tablet PC address: `127.0.0.1`.

## Config: `~/.pixel_pc/config.json`
```json
{ "token": "abcd2345", "port": 8765, "ollama_model": "qwen3.5:4b", "whisper_model": "base.en",
  "allow_power": true, "power_delay": 15, "ai_commands": true,
  "youtube_player": "browser", "default_music_query": "top songs this week",
  "tts_voice": "en-US-AvaMultilingualNeural", "kokoro_voice": "af_heart",
  "apps": { "obs": ["C:\\Program Files\\obs-studio\\bin\\64bit\\obs64.exe"] },
  "web":  { "school": "https://classroom.google.com" } }
```
`apps` and `web` are your allowlist additions (a program can only be added here on the PC, never from the tablet).

## Safety
- Every request needs the pairing code; 10 wrong tries locks that device out for a minute. Only private-network addresses are accepted.
  It is plain HTTP: use your home WiFi or USB.
- No shell, no arbitrary commands. Allowed: open http/https URLs, built-in or configured apps, volume, media keys, window shortcuts, lock, sleep, and
  shutdown/restart **only after a spoken yes**, with a cancel window. Qwen can only pick from the fixed action list, and a shutdown it picks still needs the yes.

## Limits
- Windows can only toggle mute (unless pycaw is installed); Windows play/pause is a toggle.
- Mac media control works for Spotify/Music; Linux needs `playerctl` (and `xdotool` for shortcuts). Some shortcuts aren't available on every OS.
- Spotify can't be auto-played from outside (only searched).
- Tests: `python3 test_pixel_server.py` (52 tests, no side effects).
