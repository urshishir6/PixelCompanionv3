package com.pixel.companion

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/**
 * Free, keyless internet facts for the AI:
 *  - Google News RSS for headlines (AI news, tech news, sports, current events)
 *  - Wikipedia for "who/what is ..." grounding
 */
class SearchService(private val prefs: Prefs) {

    fun news(query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "Empty query."
        val items = googleNews(q)
        if (items.isEmpty()) return "No news results for \"$q\"."
        return "Google News headlines:\n" + items.mapIndexed { i, it -> "${i + 1}. $it" }.joinToString("\n")
    }

    private fun googleNews(q: String): List<String> {
        val lang = prefs.language.substringBefore('-')
        val region = prefs.language.substringAfter('-', "US").uppercase()
        fun url(query: String) = "https://news.google.com/rss/search?q=${Http.enc(query)}&hl=$lang-$region&gl=$region&ceid=$region:$lang"
        var items = parseRss(Http.getText(url("$q when:3d")))
        if (items.size < 2) items = parseRss(Http.getText(url(q)))
        return items.take(6)
    }

    private fun parseRss(xml: String): List<String> {
        val out = ArrayList<String>()
        val p = Xml.newPullParser()
        p.setInput(StringReader(xml))
        var inItem = false; var title = ""; var date = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "item" -> { inItem = true; title = ""; date = "" }
                    "title" -> if (inItem) title = p.nextText().trim()
                    "pubDate" -> if (inItem) date = p.nextText().trim()
                }
                XmlPullParser.END_TAG -> if (p.name == "item") {
                    inItem = false
                    if (title.isNotEmpty()) out += title + (if (date.isNotEmpty()) " (${date.substringBefore(" +").substringBefore(" GMT")})" else "")
                }
            }
            ev = p.next()
        }
        return out
    }

    /** Short Wikipedia summary for a topic, or null. Never throws. */
    fun wikipedia(topic: String): String? = try {
        val lang = prefs.language.substringBefore('-').ifBlank { "en" }
        val s = Http.getJson("https://$lang.wikipedia.org/w/api.php?action=query&list=search&srlimit=1&format=json&srsearch=${Http.enc(topic)}", emptyMap(), 8000, 0)
        val title = s.getJSONObject("query").getJSONArray("search").optJSONObject(0)?.getString("title")
        if (title == null) null else {
            val j = Http.getJson("https://$lang.wikipedia.org/api/rest_v1/page/summary/${Http.enc(title.replace(' ', '_'))}", emptyMap(), 8000, 0)
            val ex = j.optString("extract")
            if (ex.isBlank()) null else "$title: ${ex.take(700)}"
        }
    } catch (e: Exception) { null }

    /** Headlines for the daily briefing; never throws. */
    fun briefingHeadlines(): List<String> = try {
        (googleNews("artificial intelligence").take(2) + googleNews("technology").take(2)).map { it.substringBefore(" (") }
    } catch (e: Exception) { emptyList() }
}
