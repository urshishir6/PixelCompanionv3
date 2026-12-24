# ESP32 Companion Bridge — JSON-Line Protocol Spec (v1)

Every message is a single UTF-8 JSON object terminated by `\n` (newline).
Transports supported:
- **USB Serial / OTG** (`115200 8N1`)
- **TCP Bridge / LAN** (default port `8787`)
- **BLE UART (NUS)** (same newline-delimited payload inside GATT RX/TX)

## Tablet → ESP32 Commands

| `type` | Fields | Purpose |
|---|---|---|
| `hello` | `client`, `proto` | Handshake (`proto: 1`) |
| `led` | `emotion`, `rgb` (`#RRGGBB`) | Update status LED / NeoPixel ring to match Pixel's emotion |
| `servo` | `action` (`nod`), `angle`, `repeats` | Physical head nod or tilt gesture |
| `buzzer` | `pattern` (`wake` \| `chime` \| `alert`) | Play short confirmation or alert tone |
| `lcd` | `line1`, `line2` (max 16 chars each) | Show status or Daily Korean Word telemetry on I2C LCD |

Example:
```json
{"type":"led","emotion":"proud","rgb":"#FFD166"}
{"type":"lcd","line1":"일정","line2":"il-jeong"}
```

## ESP32 → Tablet Events

| `type` | Fields | Effect in `PixelCore` |
|---|---|---|
| `hello_ack` | `device`, `proto` | Confirms bridge compatibility |
| `button` | `id` (`wake` \| `korean_word`) | Triggers listening or reads today's Korean word |
| `touch` | — | Triggers head-pat reaction |
| `motion` | `sensor` (`pir`) | Wakes Pixel from sleep if resting |
| `servo_done` | `angle`, `repeats` | Optional telemetry ack |
| `lcd_ack` | `line1`, `line2` | Optional telemetry ack |

Example:
```json
{"type":"button","id":"korean_word"}
{"type":"motion","sensor":"pir"}
```
