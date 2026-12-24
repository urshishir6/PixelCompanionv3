package com.pixel.companion

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Tiny dependency-free HTTP helper (HttpURLConnection) with retry, explicit timeouts, and cancellation handle. */
object Http {
    class HttpError(val code: Int, val body: String) : IOException("HTTP $code")
    class CancelledError : IOException("Request cancelled")

    private val RETRY = setOf(429, 500, 502, 503, 504)

    fun call(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
        timeoutMs: Int = 30_000,
        retries: Int = 1,
        cancelFlag: AtomicBoolean? = null
    ): ByteArray {
        var attempt = 0
        while (true) {
            if (cancelFlag?.get() == true) throw CancelledError()
            try {
                return once(method, url, headers, body, contentType, timeoutMs, cancelFlag)
            } catch (e: CancelledError) {
                throw e
            } catch (e: HttpError) {
                if (attempt >= retries || e.code !in RETRY) throw e
            } catch (e: IOException) {
                if (attempt >= retries) throw e
            }
            attempt++
            Thread.sleep(700L * attempt)
        }
    }

    private fun once(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray?,
        contentType: String?,
        timeoutMs: Int,
        cancelFlag: AtomicBoolean?
    ): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs.coerceAtMost(10_000)
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", "PixelCompanion/3.0.0")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (body != null) {
                conn.doOutput = true
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            if (cancelFlag?.get() == true) throw CancelledError()
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { s ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    if (cancelFlag?.get() == true) throw CancelledError()
                    val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: ByteArray(0)
            if (code !in 200..299) throw HttpError(code, String(bytes, Charsets.UTF_8).take(500))
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    fun getText(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 20_000, retries: Int = 1, cancelFlag: AtomicBoolean? = null): String =
        String(call("GET", url, headers, null, null, timeoutMs, retries, cancelFlag), Charsets.UTF_8)

    fun getJson(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 20_000, retries: Int = 1, cancelFlag: AtomicBoolean? = null): JSONObject =
        JSONObject(getText(url, headers, timeoutMs, retries, cancelFlag))

    fun postJson(url: String, headers: Map<String, String>, json: JSONObject, timeoutMs: Int = 60_000, retries: Int = 1, cancelFlag: AtomicBoolean? = null): JSONObject =
        JSONObject(String(call("POST", url, headers, json.toString().toByteArray(Charsets.UTF_8), "application/json", timeoutMs, retries, cancelFlag), Charsets.UTF_8))

    fun postJsonForBytes(url: String, headers: Map<String, String>, json: JSONObject, timeoutMs: Int = 60_000, retries: Int = 1, cancelFlag: AtomicBoolean? = null): ByteArray =
        call("POST", url, headers, json.toString().toByteArray(Charsets.UTF_8), "application/json", timeoutMs, retries, cancelFlag)

    /** multipart/form-data with text fields and one file part. */
    fun postMultipart(url: String, headers: Map<String, String>, fields: Map<String, String>,
                      fileField: String, fileName: String, fileMime: String, fileBytes: ByteArray, timeoutMs: Int = 60_000): ByteArray {
        val boundary = "----pixel" + UUID.randomUUID().toString().replace("-", "")
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
        for ((k, v) in fields) w("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
        w("--$boundary\r\nContent-Disposition: form-data; name=\"$fileField\"; filename=\"$fileName\"\r\nContent-Type: $fileMime\r\n\r\n")
        out.write(fileBytes)
        w("\r\n--$boundary--\r\n")
        return call("POST", url, headers, out.toByteArray(), "multipart/form-data; boundary=$boundary", timeoutMs)
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** Short, speakable explanation of a failure. Never includes keys or raw bodies. */
    fun friendly(e: Throwable): String = when {
        e is CancelledError -> "Cancelled."
        e is PcError -> e.message ?: "My PC reported a problem."
        e is HttpError && (e.code == 401 || e.code == 403) -> "The service rejected my key or pairing code. Please check it in settings."
        e is HttpError && e.code == 501 -> "That feature isn't installed on your PC yet. On the PC run: python pixel_server.py --setup"
        e is HttpError && e.code == 503 -> "Your PC's AI isn't answering. Is Ollama running?"
        e is HttpError && e.code == 404 -> "The service didn't recognise that model name. Please check it in settings."
        e is HttpError && e.code == 429 -> "I'm being rate limited, or the account is out of credit. Try again in a bit."
        e is HttpError && e.code >= 500 -> "The service is having a bad day. Try again in a moment."
        e is HttpError -> "The service gave an error, code ${e.code}."
        e is java.net.UnknownHostException || e is java.net.ConnectException -> "I can't reach the internet right now."
        e is java.net.SocketTimeoutException -> "That took too long. The connection may be slow."
        e is IOException -> "I had a network hiccup."
        else -> "Something went wrong on my side."
    }
}
