package com.pixel.companion

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/**
 * Lite Tablet HUD fallback (WebView mode).
 * Runs with minimal RAM/CPU while keeping Pixel's animated face, daily Korean word card,
 * backend link status (LOCAL_TABLET / PC_HYBRID / ESP32_BRIDGE), and tap-to-talk trigger.
 */
class HudActivity : Activity(), PixelCore.UiListener {
    private lateinit var core: PixelCore
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        core = (application as PixelApp).core
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            webViewClient = WebViewClient()
        }
        setContentView(web)
        web.loadDataWithBaseURL(null, buildHtml(), "text/html", "utf-8", null)
    }

    override fun onResume() {
        super.onResume()
        core.listeners.add(this)
        pushState()
    }

    override fun onPause() {
        core.listeners.remove(this)
        super.onPause()
    }

    override fun onState(s: PixelCore.State) = pushState()
    override fun onPcStatus(connected: Boolean, name: String) = pushState()
    override fun onBackendMode(mode: BackendMode) = pushState()
    override fun onSaid(text: String) = pushState(text)

    private fun pushState(subtitle: String = "") {
        val word = try { core.db.getOrCreateTodayKoreanWord() } catch (_: Exception) { null }
        val payload = JSONObject()
            .put("emotion", core.emotion.tag)
            .put("backend", core.backendMode.label)
            .put("camera", core.cameraActive)
            .put("subtitle", subtitle.take(120))
            .put("word_kr", word?.wordKr ?: "")
            .put("roman", word?.romanization ?: "")
            .put("meaning", word?.meaningEnNe ?: "")
        runOnUiThread {
            web.evaluateJavascript("window.updatePixel && window.updatePixel($payload);", null)
        }
    }

    private fun buildHtml(): String = """
<!doctype html>
<html>
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<style>
  body{margin:0;background:#0b0b14;color:#edebff;font-family:system-ui,sans-serif;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;overflow:hidden}
  .pill{position:fixed;top:16px;right:16px;font-size:12px;padding:6px 10px;border-radius:999px;background:#171726;color:#9a98b8}
  .eyes{display:flex;gap:56px;margin-bottom:28px}
  .eye{width:96px;height:116px;border-radius:38px;background:#4de8ff;box-shadow:0 0 32px rgba(77,232,255,.55);transition:all .25s ease}
  .word{background:#171726;border:1px solid #2a2a42;border-radius:16px;padding:14px 22px;text-align:center;max-width:86vw}
  .kr{font-size:28px;font-weight:700;color:#ffd166}
  .rom{font-size:14px;color:#9a98b8;margin-top:4px}
  .mean{font-size:14px;margin-top:6px}
  .sub{margin-top:16px;font-size:14px;color:#9a98b8;max-width:82vw;text-align:center}
</style>
</head>
<body>
  <div class="pill" id="badge">Local</div>
  <div class="eyes"><div class="eye" id="eL"></div><div class="eye" id="eR"></div></div>
  <div class="word">
    <div class="kr" id="wKr">일정</div>
    <div class="rom" id="wRom">il-jeong</div>
    <div class="mean" id="wMean">schedule / itinerary</div>
  </div>
  <div class="sub" id="sub">Pixel Lite HUD</div>
  <script>
    window.updatePixel = function(d){
      document.getElementById('badge').textContent = d.backend + (d.camera ? ' • CAM' : '');
      if (d.word_kr) {
        document.getElementById('wKr').textContent = d.word_kr;
        document.getElementById('wRom').textContent = d.roman;
        document.getElementById('wMean').textContent = d.meaning;
      }
      if (d.subtitle) document.getElementById('sub').textContent = d.subtitle;
      var col = '#4de8ff';
      if (d.emotion==='happy'||d.emotion==='warm') col='#53f0d2';
      else if (d.emotion==='excited'||d.emotion==='proud') col='#ffd166';
      else if (d.emotion==='sad'||d.emotion==='retry_error') col='#ff6b6b';
      document.getElementById('eL').style.background = col;
      document.getElementById('eR').style.background = col;
    };
  </script>
</body>
</html>
""".trimIndent()
}
