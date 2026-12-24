package com.pixel.companion

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * ESP32 Companion Bridge client (newline-delimited JSON protocol over TCP/USB-tethered serial bridge or BLE gateway).
 * Handles physical I/O:
 *  - status NeoPixel/LED color by emotion
 *  - servo/stepper head nod
 *  - buzzer/chime alerts
 *  - secondary I2C LCD telemetry (status / daily Korean word)
 * Receives button/sensor events back from ESP32 and forwards them to [onEvent].
 */
class Esp32Bridge(
    private val prefs: Prefs,
    private val onEvent: (JSONObject) -> Unit
) {
    @Volatile var connected = false; private set
    @Volatile var lastError: String? = null; private set

    private val exec = Executors.newSingleThreadExecutor()
    private var socket: Socket? = null
    private var writer: PrintWriter? = null
    @Volatile private var running = false

    fun connect() {
        if (!prefs.esp32Enabled || prefs.esp32Host.isBlank()) {
            disconnect()
            return
        }
        if (connected) return
        exec.execute {
            try {
                val s = Socket()
                s.connect(InetSocketAddress(prefs.esp32Host.trim(), prefs.esp32Port), 2500)
                s.soTimeout = 0
                socket = s
                writer = PrintWriter(s.getOutputStream(), true)
                connected = true
                running = true
                lastError = null
                sendRaw(JSONObject().put("type", "hello").put("client", "pixel_tablet").put("proto", 1))
                readLoop(s)
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                disconnect()
            }
        }
    }

    private fun readLoop(s: Socket) {
        try {
            val br = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (running && !s.isClosed) {
                val line = br.readLine() ?: break
                if (line.isBlank()) continue
                try {
                    val obj = JSONObject(line)
                    onEvent(obj)
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {
        } finally {
            disconnect()
        }
    }

    @Synchronized
    fun disconnect() {
        running = false
        connected = false
        try { writer?.close() } catch (_: Exception) {}
        writer = null
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    private fun sendRaw(obj: JSONObject) {
        val w = writer ?: return
        try {
            w.println(obj.toString())
            w.flush()
        } catch (_: Exception) {
            disconnect()
        }
    }

    fun sendEmotion(emotion: Emotion) {
        if (!connected) return
        val rgb = Faces.of(emotion).color and 0xFFFFFF
        sendRaw(
            JSONObject()
                .put("type", "led")
                .put("emotion", emotion.tag)
                .put("rgb", String.format("#%06X", rgb))
        )
    }

    fun sendHeadNod(angleDeg: Int = 15, repeats: Int = 1) {
        if (!connected) return
        sendRaw(JSONObject().put("type", "servo").put("action", "nod").put("angle", angleDeg).put("repeats", repeats))
    }

    fun sendChime(pattern: String = "wake") {
        if (!connected) return
        sendRaw(JSONObject().put("type", "buzzer").put("pattern", pattern))
    }

    fun sendLcd(line1: String, line2: String) {
        if (!connected) return
        sendRaw(JSONObject().put("type", "lcd").put("line1", line1.take(16)).put("line2", line2.take(16)))
    }

    fun sendKoreanWord(word: DailyKoreanWord) {
        sendLcd(word.wordKr, word.romanization)
        sendChime("chime")
    }
}
