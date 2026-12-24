package com.pixel.companion

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pixel's hybrid brain:
 *  1) PC Hybrid mode: Ollama (`qwen3.5:4b` default) running on your PC via Pixel server.
 *  2) On-tablet local runtime: OpenAI-compatible localhost server.
 *  3) Silent fallback: if PC drops mid-turn, falls back to local on-tablet provider.
 */
interface LlmProvider {
    val backendName: String
    fun chat(system: String, history: List<ChatMsg>, userText: String, cancelFlag: AtomicBoolean? = null): String
}

class PcChatProvider(private val pc: PcLink, private val model: String) : LlmProvider {
    override val backendName: String = "pc_ollama"
    override fun chat(system: String, history: List<ChatMsg>, userText: String, cancelFlag: AtomicBoolean?): String {
        val msgs = ArrayList<Pair<String, String>>()
        for (m in history) if (m.text.isNotBlank()) msgs += m.role to m.text
        msgs += "user" to userText
        val text = pc.chat(system, msgs, model, cancelFlag)
        if (text.isBlank()) throw java.io.IOException("The PC's AI returned nothing.")
        return text
    }
}

class LocalTabletLlmProvider(
    private val baseUrl: String,
    private val model: String,
    private val maxTokens: Int = 180
) : LlmProvider {
    override val backendName: String = "local_tablet"

    override fun chat(system: String, history: List<ChatMsg>, userText: String, cancelFlag: AtomicBoolean?): String {
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", system))
        for (m in history) if (m.text.isNotBlank()) msgs.put(JSONObject().put("role", m.role).put("content", m.text))
        msgs.put(JSONObject().put("role", "user").put("content", userText))
        val body = JSONObject()
            .put("model", model.ifBlank { "local" })
            .put("messages", msgs)
            .put("max_tokens", maxTokens)
            .put("temperature", 0.7)
        val endpoint = baseUrl.trimEnd('/') + "/v1/chat/completions"
        val res = Http.postJson(endpoint, emptyMap(), body, 60_000, 0, cancelFlag)
        val choices = res.optJSONArray("choices")
        val content = choices?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty().trim()
        if (content.isBlank()) throw java.io.IOException("Local tablet LLM returned an empty response.")
        return content
    }
}

class HybridLlmProvider(
    private val primary: LlmProvider?,
    private val fallback: LlmProvider?,
    private val onFallback: ((String) -> Unit)? = null
) : LlmProvider {
    override val backendName: String
        get() = primary?.backendName ?: fallback?.backendName ?: "none"

    override fun chat(system: String, history: List<ChatMsg>, userText: String, cancelFlag: AtomicBoolean?): String {
        if (primary != null) {
            try {
                return primary.chat(system, history, userText, cancelFlag)
            } catch (e: Http.CancelledError) {
                throw e
            } catch (e: Exception) {
                if (fallback != null) {
                    onFallback?.invoke(e.message ?: e.javaClass.simpleName)
                    return fallback.chat(system, history, userText, cancelFlag)
                }
                throw e
            }
        }
        if (fallback != null) return fallback.chat(system, history, userText, cancelFlag)
        throw java.io.IOException("No AI backend is currently available.")
    }
}

object LlmFactory {
    fun create(p: Prefs, pc: PcLink, onFallback: ((String) -> Unit)? = null): LlmProvider? {
        val pcProvider = if (pc.configured && pc.reachable) PcChatProvider(pc, p.pcModel) else null
        val localProvider = if (p.localLlmEnabled && p.localLlmUrl.isNotBlank()) {
            LocalTabletLlmProvider(p.localLlmUrl, p.localLlmModel)
        } else null
        if (pcProvider == null && localProvider == null) return null
        return HybridLlmProvider(pcProvider, localProvider, onFallback)
    }

    fun anyConfigured(p: Prefs, pc: PcLink): Boolean = pc.configured || (p.localLlmEnabled && p.localLlmUrl.isNotBlank())

    /** Short one-line RPS banter via active LLM with crisp offline fallback. */
    fun generateRpsBanter(
        p: Prefs,
        pc: PcLink,
        userMove: RpsMove,
        pixelMove: RpsMove,
        outcome: RpsOutcome,
        streak: Int
    ): String {
        val provider = create(p, pc) ?: return RpsJudge.offlineBanter(outcome, streak, p.language)
        return try {
            val sys = "You are Pixel, a cute slightly dramatic emo desk robot. Reply with one short playful spoken sentence (max 12 words), no emojis, in ${p.language}."
            val prompt = "RPS round: user played ${userMove.label}, Pixel played ${pixelMove.label}, outcome=$outcome, streak=$streak. Give brief banter."
            provider.chat(sys, emptyList(), prompt).trim().ifBlank { RpsJudge.offlineBanter(outcome, streak, p.language) }
        } catch (_: Exception) {
            RpsJudge.offlineBanter(outcome, streak, p.language)
        }
    }
}
