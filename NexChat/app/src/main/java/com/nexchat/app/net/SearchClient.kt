package com.nexchat.app.net

import android.text.Html
import com.nexchat.app.data.AppSettings
import com.nexchat.app.data.SearchProvider
import com.nexchat.app.data.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

private data class Hit(val title: String, val url: String, val snippet: String)

class SearchClient(private val httpProvider: () -> OkHttpClient) {

    private val http: OkHttpClient get() = httpProvider()

    private fun netHint(e: Exception): String {
        val m = e.message.orEmpty()
        val blocked = m.contains("not verified") || m.contains("Chain validation") ||
            m.contains("Unable to resolve") || m.contains("SSL") || m.contains("timeout", ignoreCase = true)
        return if (blocked) " Kemungkinan jaringan atau ISP memblokir situs ini. Aktifkan DNS aman di Pengaturan > Jaringan, atau pakai Tavily, Brave, atau SerpApi." else ""
    }

    private val ua = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    @Volatile
    private var currentCall: Call? = null

    private suspend fun <T> cancellable(block: () -> T): T = withContext(Dispatchers.IO) {
        val watcher = launch {
            try { awaitCancellation() } finally { currentCall?.cancel() }
        }
        try { block() } finally { watcher.cancel() }
    }

    suspend fun search(s: AppSettings, query: String): String = cancellable { doSearch(s, query) }

    private fun doSearch(s: AppSettings, query: String): String {
        if (query.isBlank()) return "Error: query kosong"
        return try {
            when (s.searchProvider) {
                SearchProvider.DUCKDUCKGO -> format(duckDuckGo(query))
                SearchProvider.TAVILY -> tavily(s.tavilyKey, query)
                SearchProvider.BRAVE -> format(brave(s.braveKey, query))
                SearchProvider.SERPAPI -> format(serpApi(s.serpApiKey, query))
                SearchProvider.SEARXNG -> format(searxng(s.searxngUrl, query))
                SearchProvider.GOOGLE_CSE -> format(googleCse(s.googleKey, s.googleCx, query))
            }
        } catch (e: Exception) {
            "Error: pencarian gagal (${e.message}).${netHint(e)}"
        }
    }

    suspend fun readPage(url: String): String = cancellable { doReadPage(url) }

    private fun doReadPage(url: String): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return "Error: URL harus diawali http:// atau https://"
        return try {
            val html = exec(Request.Builder().url(url).header("User-Agent", ua).build())
            val noScript = html
                .replace(Regex("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>"), " ")
                .replace(Regex("(?s)<[^>]+>"), " ")
            val text = Html.fromHtml(noScript, Html.FROM_HTML_MODE_LEGACY).toString()
                .replace(Regex("[ \\t\\u00a0]+"), " ")
                .replace(Regex("\\n\\s*\\n+"), "\n")
                .trim()
            if (text.isBlank()) "Error: halaman kosong" else text.take(12_000)
        } catch (e: Exception) {
            "Error: gagal membuka halaman (${e.message}).${netHint(e)}"
        }
    }

    // ---------------- penyedia ----------------

    private fun tavily(key: String, q: String): String {
        if (key.isBlank()) return "Error: API key Tavily belum diisi"
        val body = JSONObject().put("query", q).put("max_results", 6).put("include_answer", true)
            .toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("https://api.tavily.com/search")
            .header("Authorization", "Bearer ${key.trim()}").post(body).build()
        val j = JSONObject(exec(req))
        val hits = hitsFrom(j.optJSONArray("results"), "title", "url", "content")
        return format(hits, j.str("answer"))
    }

    private fun brave(key: String, q: String): List<Hit> {
        if (key.isBlank()) throw IOException("API key Brave belum diisi")
        val req = Request.Builder()
            .url("https://api.search.brave.com/res/v1/web/search?count=6&q=${enc(q)}")
            .header("Accept", "application/json")
            .header("X-Subscription-Token", key.trim()).build()
        val j = JSONObject(exec(req))
        return hitsFrom(j.optJSONObject("web")?.optJSONArray("results"), "title", "url", "description")
    }

    private fun serpApi(key: String, q: String): List<Hit> {
        if (key.isBlank()) throw IOException("API key SerpApi belum diisi")
        val req = Request.Builder()
            .url("https://serpapi.com/search.json?engine=google&num=6&q=${enc(q)}&api_key=${enc(key.trim())}").build()
        val j = JSONObject(exec(req))
        return hitsFrom(j.optJSONArray("organic_results"), "title", "link", "snippet")
    }

    private fun searxng(base: String, q: String): List<Hit> {
        if (base.isBlank()) throw IOException("URL SearXNG belum diisi")
        val req = Request.Builder().url("${base.trim().trimEnd('/')}/search?format=json&q=${enc(q)}").build()
        val j = JSONObject(exec(req))
        return hitsFrom(j.optJSONArray("results"), "title", "url", "content").take(6)
    }

    private fun googleCse(key: String, cx: String, q: String): List<Hit> {
        if (key.isBlank() || cx.isBlank()) throw IOException("API key / Search Engine ID Google belum diisi")
        val req = Request.Builder()
            .url("https://www.googleapis.com/customsearch/v1?num=6&key=${enc(key.trim())}&cx=${enc(cx.trim())}&q=${enc(q)}").build()
        val j = JSONObject(exec(req))
        return hitsFrom(j.optJSONArray("items"), "title", "link", "snippet")
    }

    private fun duckDuckGo(q: String): List<Hit> {
        val req = Request.Builder().url("https://html.duckduckgo.com/html/")
            .header("User-Agent", ua)
            .post(FormBody.Builder().add("q", q).build()).build()
        val html = exec(req)
        val links = Regex("""class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
        val snips = Regex("""class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
        return links.take(6).mapIndexed { i, m ->
            var href = m.groupValues[1].replace("&amp;", "&")
            val uddg = Regex("uddg=([^&]+)").find(href)
            href = if (uddg != null) URLDecoder.decode(uddg.groupValues[1], "UTF-8")
            else if (href.startsWith("//")) "https:$href" else href
            Hit(clean(m.groupValues[2]), href, clean(snips.getOrNull(i)?.groupValues?.get(1).orEmpty()))
        }
    }

    // ---------------- util ----------------

    private fun hitsFrom(arr: JSONArray?, t: String, u: String, s: String): List<Hit> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Hit(clean(o.str(t)), o.str(u), clean(o.str(s)))
        }
    }

    private fun format(hits: List<Hit>, answer: String = ""): String {
        if (hits.isEmpty() && answer.isBlank()) return "Tidak ada hasil."
        val sb = StringBuilder()
        if (answer.isNotBlank()) sb.append("Ringkasan: ").append(answer).append("\n\n")
        hits.forEachIndexed { i, h ->
            sb.append("${i + 1}. ${h.title}\n   ${h.url}\n   ${h.snippet}\n")
        }
        return sb.toString().trim()
    }

    private fun clean(s: String): String =
        Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().trim()

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun exec(req: Request): String {
        val call = http.newCall(req)
        currentCall = call
        call.execute().use { r ->
            val b = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}: ${b.take(200)}")
            return b
        }
    }
}
