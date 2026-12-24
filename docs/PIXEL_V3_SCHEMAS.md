# PIXEL v3 JSON Schemas (`PcLink.kt` <-> `pixel_server.py`)

All authenticated HTTP endpoints accept either:
- `X-Pixel-Token: <token>`
- `Authorization: Bearer <token>`

Discovery uses Android `NsdManager` (`_pixelcompanion._tcp.`) with UDP broadcast fallback on port `8766` (`PIXEL_DISCOVER`).

---

## 1. Pairing (`POST /pair`)

Issued on first setup or re-pair. Requires a local LAN/loopback IP. Rate-limited after 10 bad attempts per minute.

### Request
```json
{
  "code": "123456",
  "device_name": "Pixel Tablet"
}
```

### Response (`200 OK`)
```json
{
  "ok": true,
  "token": "<shared-pairing-token>",
  "name": "my-pc-hostname",
  "os": "Linux",
  "protocol_version": 3,
  "default_model": "qwen3.5:4b",
  "features": {
    "ollama": true,
    "ollama_model": "qwen3.5:4b",
    "whisper": "faster-whisper",
    "tts": true,
    "tts_engines": ["edge-tts"],
    "vision": false,
    "korean_word": true,
    "nepali_voices": ["ne-NP-HemkalaNeural", "ne-NP-SagarNeural"],
    "rps": true,
    "pair": true,
    "version": 7
  }
}
```

### Error (`401 Unauthorized` / `403 Forbidden` / `429 Too Many Requests`)
```json
{ "ok": false, "error": "bad pairing code" }
```

---

## 2. Rock-Paper-Scissors Round (`POST /rps`)

Supports both legacy image classification (`image_b64`) and structured v3 round metadata (for optional PC banter/logging).

### Request (gesture classification or structured round)
```json
{
  "round_id": "rps_1735000000123",
  "image_b64": "<optional base64 JPEG>",
  "user_move": "rock",
  "pixel_move": "scissors",
  "outcome": "user_win",
  "source": "landmarks_5of7",
  "confidence": 0.91,
  "luminance": 0.44,
  "streak": {
    "user_wins": 4,
    "pixel_wins": 2,
    "draws": 1,
    "current_streak": 2,
    "best_streak": 3,
    "last_winner": "user"
  },
  "language": "en-US"
}
```

### Response (`200 OK` when vision model available or round echoed)
```json
{
  "ok": true,
  "round_id": "rps_1735000000123",
  "gesture": "rock",
  "confidence": 0.91,
  "model": "qwen2.5vl:latest",
  "banter": "Ugh, crushed again! Rematch?",
  "audio_cue": "rps_lose"
}
```

### Fallback (`503 Service Unavailable` when only `image_b64` sent and no vision model installed)
```json
{
  "ok": false,
  "gesture": "unknown",
  "error": "No vision model installed on PC."
}
```

---

## 3. State Sound & Audio Cue Schema

Cues emitted internally between `SessionCoordinator`, `AudioCoordinator`, `Tts.kt`, and `SoundFx.kt` (and optionally echoed by `/rps` or `Esp32Bridge` JSON lines):

```json
{
  "type": "audio_cue",
  "cue": "sad",
  "emotion": "sulking",
  "volume": 0.72,
  "angst": 0.65,
  "pan": -0.1,
  "ducked": false,
  "sample_overlay_res": null
}
```

| Cue ID | State Bank | DSP Profile |
|---|---|---|
| `wake`, `listening` | `WAKE` / `LISTENING` | Detuned sine chirp rising into soft vinyl/tape hum |
| `thinking` | `THINKING` | Low CPU-fan/modem warble with subtle pitch drift |
| `happy`, `proud`, `rps_win` | `HAPPY` / `WIN` | Bright synth arpeggio with chorus detune |
| `sad`, `rps_lose` | `SAD` / `LOSE` / `EMO` | Falling pitch-bend sigh, one-pole LP sweep, mini metallic reverb tail |
| `surprised`, `rps_reveal` | `SURPRISED` / `RPS_REVEAL` | Snappy transient click + upward FM blip |
| `error`, `disconnected` | `ERROR` / `DISCONNECTED` | Muted power-sag thud + short static burst |
| `sleep`, `idle` | `SLEEP` / `IDLE` | Distant room-tone pulse; ducks cleanly under `Tts.kt` & `WakeWord.kt` |
| `balloon_pop` | `BALLOON_POP` | Crisp noise burst + high pitch snap |
| `flip_reveal` | `FLIP_REVEAL` | Rising triad chime |
| `rps_tick` | `RPS_TICK` | Short wooden/synth countdown tick |
