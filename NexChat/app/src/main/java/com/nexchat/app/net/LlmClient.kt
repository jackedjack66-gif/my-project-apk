package com.nexchat.app.net

import android.util.Base64
import com.nexchat.app.data.ChatMessage
import com.nexchat.app.data.DnsMode
import com.nexchat.app.data.ModelInfo
import com.nexchat.app.data.ProviderConfig
import com.nexchat.app.data.ProviderType
import com.nexchat.app.data.ReasoningLevel
import com.nexchat.app.data.Role
import com.nexchat.app.data.ToolCall
import com.nexchat.app.data.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.dnsoverhttps.DnsOverHttps
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.TimeUnit

class LlmException(message: String) : Exception(message)

sealed interface StreamEvent {
    data class Text(val delta: String) : StreamEvent
    data class Reasoning(val delta: String) : StreamEvent
}

data class ToolSpec(val name: String, val description: String, val parameters: JSONObject)

data class LlmOptions(
    val maxTokens: Int?,
    val reasoning: ReasoningLevel,
    val system: String,
    val tools: List<ToolSpec>,
)

data class LlmResult(
    val text: String,
    val reasoning: String,
    val signature: String,
    val toolCalls: List<ToolCall>,
)

internal class ToolAcc {
    var id = ""
    var name = ""
    val args = StringBuilder()
}

internal class AnthropicBlock(val type: String, val id: String, val name: String) {
    val args = StringBuilder()
}

internal class ThinkingPlan(val thinking: JSONObject?, val effort: String?, val maxTokens: Int)

class LlmClient {
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // streaming: tanpa batas, pengguna bisa menekan Stop
        .build()

    @Volatile
    var http: OkHttpClient = baseClient
        private set

    /** Pilih DNS yang dipakai semua koneksi (chat, daftar model, pencarian web). */
    fun setDns(mode: DnsMode, customUrl: String = "", bootstrap: String = "") {
        val dns = buildDoh(mode, customUrl, bootstrap)
        http = if (dns == null) baseClient else baseClient.newBuilder().dns(dns).build()
    }

    private val jsonType = "application/json".toMediaType()

    // ------------------------------------------------------------------
    // Daftar model
    // ------------------------------------------------------------------

    suspend fun fetchModels(p: ProviderConfig): List<ModelInfo> = withContext(Dispatchers.IO) {
        val base = p.baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) throw LlmException("Base URL masih kosong.")
        val rb = Request.Builder()
        if (p.type == ProviderType.ANTHROPIC) {
            if (p.apiKey.isBlank()) throw LlmException("API key masih kosong.")
            rb.url("$base/models?limit=1000")
                .header("x-api-key", p.apiKey.trim())
                .header("anthropic-version", ANTHROPIC_VERSION)
        } else {
            rb.url("$base/models")
            if (p.apiKey.isNotBlank()) rb.header("Authorization", "Bearer ${p.apiKey.trim()}")
        }
        http.newCall(rb.build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw LlmException(errorMessage(r.code, body))
            val root = JSONObject(body)
            val arr = root.optJSONArray("data") ?: root.optJSONArray("models") ?: JSONArray()
            var list = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.str("id").ifBlank { o.str("name") }
                if (id.isBlank()) null
                else ModelInfo(id, o.str("display_name").ifBlank { o.str("name").ifBlank { id } })
            }.distinctBy { it.id }
            if (p.type == ProviderType.OPENAI) {
                val skip = Regex("embedding|whisper|tts|dall-e|moderation|davinci|babbage|image|transcribe|realtime|audio|search")
                list = list.filterNot { skip.containsMatchIn(it.id) }
            }
            if (p.type == ProviderType.ANTHROPIC) list else list.sortedBy { it.id.lowercase() }
        }
    }

    // ------------------------------------------------------------------
    // Chat (streaming)
    // ------------------------------------------------------------------

    suspend fun stream(
        p: ProviderConfig,
        model: String,
        history: List<ChatMessage>,
        o: LlmOptions,
        onEvent: (StreamEvent) -> Unit,
    ): LlmResult {
        val base = p.baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) throw LlmException("Base URL provider masih kosong.")
        return if (p.type == ProviderType.ANTHROPIC) streamAnthropic(p, base, model, history, o, onEvent)
        else streamOpenAi(p, base, model, history, o, onEvent)
    }

    private suspend fun <T> execute(req: Request, handler: (BufferedSource) -> T): T =
        withContext(Dispatchers.IO) {
            val call = http.newCall(req)
            // Saat coroutine dibatalkan, putus koneksi supaya bacaan yang sedang menunggu langsung berhenti.
            val watcher = launch {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { r ->
                    if (!r.isSuccessful) throw LlmException(errorMessage(r.code, r.body?.string().orEmpty()))
                    handler(r.body!!.source())
                }
            } finally {
                watcher.cancel()
            }
        }

    // ---------------- OpenAI-compatible ----------------

    private suspend fun streamOpenAi(
        p: ProviderConfig, base: String, model: String,
        history: List<ChatMessage>, o: LlmOptions, onEvent: (StreamEvent) -> Unit,
    ): LlmResult {
        val body = JSONObject().put("model", model).put("stream", true)

        val msgs = JSONArray()
        if (o.system.isNotBlank()) msgs.put(JSONObject().put("role", "system").put("content", o.system))
        for (m in history) {
            when (m.role) {
                Role.USER -> msgs.put(JSONObject().put("role", "user").put("content", openAiUserContent(m)))
                Role.ASSISTANT -> {
                    val j = JSONObject().put("role", "assistant")
                    j.put("content", if (m.text.isBlank()) JSONObject.NULL else m.text)
                    if (m.toolCalls.isNotEmpty()) {
                        val arr = JSONArray()
                        m.toolCalls.forEach {
                            arr.put(
                                JSONObject().put("id", it.id).put("type", "function").put(
                                    "function",
                                    JSONObject().put("name", it.name)
                                        .put("arguments", it.arguments.ifBlank { "{}" })
                                )
                            )
                        }
                        j.put("tool_calls", arr)
                    }
                    msgs.put(j)
                }
                Role.TOOL -> msgs.put(
                    JSONObject().put("role", "tool").put("tool_call_id", m.toolCallId)
                        .put("content", m.text.ifBlank { "(kosong)" })
                )
            }
        }
        body.put("messages", msgs)

        if (o.tools.isNotEmpty()) {
            val arr = JSONArray()
            o.tools.forEach {
                arr.put(
                    JSONObject().put("type", "function").put(
                        "function",
                        JSONObject().put("name", it.name).put("description", it.description)
                            .put("parameters", it.parameters)
                    )
                )
            }
            body.put("tools", arr)
        }

        o.maxTokens?.let {
            body.put(if (p.type == ProviderType.OPENAI) "max_completion_tokens" else "max_tokens", it)
        }

        val effort = when (o.reasoning) {
            ReasoningLevel.LOW -> "low"
            ReasoningLevel.MEDIUM -> "medium"
            ReasoningLevel.HIGH -> "high"
            ReasoningLevel.OFF -> null
        }
        if (effort != null) {
            when (p.type) {
                ProviderType.OPENROUTER -> body.put("reasoning", JSONObject().put("effort", effort))
                ProviderType.OPENAI ->
                    if (Regex("^(o\\d|gpt-5)").containsMatchIn(model)) body.put("reasoning_effort", effort)
                else -> body.put("reasoning_effort", effort)
            }
        }

        val rb = Request.Builder().url("$base/chat/completions")
        if (p.apiKey.isNotBlank()) rb.header("Authorization", "Bearer ${p.apiKey.trim()}")
        val req = rb.post(body.toString().toRequestBody(jsonType)).build()

        val text = StringBuilder()
        val reasoning = StringBuilder()
        val calls = TreeMap<Int, ToolAcc>()

        execute(req) { source ->
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty()) continue
                if (data == "[DONE]") break
                val j = try { JSONObject(data) } catch (e: Exception) { continue }
                j.optJSONObject("error")?.let { throw LlmException(it.str("message").ifBlank { it.toString() }) }
                val choice = j.optJSONArray("choices")?.optJSONObject(0) ?: continue
                val delta = choice.optJSONObject("delta") ?: continue

                val c = delta.str("content")
                if (c.isNotEmpty()) { text.append(c); onEvent(StreamEvent.Text(c)) }

                val r = delta.str("reasoning_content").ifEmpty { delta.str("reasoning") }
                if (r.isNotEmpty()) { reasoning.append(r); onEvent(StreamEvent.Reasoning(r)) }

                val tcs = delta.optJSONArray("tool_calls")
                if (tcs != null) {
                    for (i in 0 until tcs.length()) {
                        val tc = tcs.optJSONObject(i) ?: continue
                        val idx = if (tc.has("index")) tc.optInt("index") else 1000 + calls.size
                        val acc = calls.getOrPut(idx) { ToolAcc() }
                        val id = tc.str("id")
                        if (id.isNotEmpty() && acc.id.isEmpty()) acc.id = id
                        val fn = tc.optJSONObject("function")
                        if (fn != null) {
                            val n = fn.str("name")
                            if (n.isNotEmpty() && acc.name.isEmpty()) acc.name = n
                            acc.args.append(fn.str("arguments"))
                        }
                    }
                }
            }
        }

        val toolCalls = calls.values.filter { it.name.isNotBlank() }.map {
            ToolCall(it.id.ifBlank { "call_" + UUID.randomUUID().toString().take(12) }, it.name, it.args.toString().ifBlank { "{}" })
        }
        return LlmResult(text.toString(), reasoning.toString(), "", toolCalls)
    }

    private fun openAiUserContent(m: ChatMessage): Any {
        if (m.attachments.isEmpty()) return m.text
        val sb = StringBuilder(m.text)
        val extra = mutableListOf<JSONObject>()
        for (a in m.attachments) {
            when {
                a.mime.startsWith("image/") -> runCatching {
                    extra += JSONObject().put("type", "image_url").put(
                        "image_url", JSONObject().put("url", "data:${a.mime};base64,${b64(a.path)}")
                    )
                }
                a.mime == "application/pdf" -> runCatching {
                    extra += JSONObject().put("type", "file").put(
                        "file", JSONObject().put("filename", a.name)
                            .put("file_data", "data:application/pdf;base64,${b64(a.path)}")
                    )
                }
                else -> sb.append(textAttachment(a.name, a.path))
            }
        }
        val parts = JSONArray()
        parts.put(JSONObject().put("type", "text").put("text", sb.toString().ifBlank { "(lihat lampiran)" }))
        extra.forEach { parts.put(it) }
        return parts
    }

    // ---------------- Anthropic ----------------

    private suspend fun streamAnthropic(
        p: ProviderConfig, base: String, model: String,
        history: List<ChatMessage>, o: LlmOptions, onEvent: (StreamEvent) -> Unit,
    ): LlmResult {
        if (p.apiKey.isBlank()) throw LlmException("API key Claude masih kosong.")
        val plan = planThinking(model, o)
        val thinkingOn = plan.thinking != null

        val body = JSONObject().put("model", model).put("max_tokens", plan.maxTokens).put("stream", true)
        if (o.system.isNotBlank()) body.put("system", o.system)

        val msgs = JSONArray()
        var i = 0
        while (i < history.size) {
            val m = history[i]
            when (m.role) {
                Role.USER -> {
                    msgs.put(JSONObject().put("role", "user").put("content", anthropicUserContent(m)))
                    i++
                }
                Role.ASSISTANT -> {
                    val blocks = JSONArray()
                    if (thinkingOn && m.toolCalls.isNotEmpty() && m.thinkingSignature.isNotBlank()) {
                        blocks.put(
                            JSONObject().put("type", "thinking").put("thinking", m.reasoning)
                                .put("signature", m.thinkingSignature)
                        )
                    }
                    if (m.text.isNotBlank()) blocks.put(JSONObject().put("type", "text").put("text", m.text))
                    m.toolCalls.forEach {
                        val input = try { JSONObject(it.arguments.ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
                        blocks.put(JSONObject().put("type", "tool_use").put("id", it.id).put("name", it.name).put("input", input))
                    }
                    if (blocks.length() > 0) msgs.put(JSONObject().put("role", "assistant").put("content", blocks))
                    i++
                }
                Role.TOOL -> {
                    val blocks = JSONArray()
                    while (i < history.size && history[i].role == Role.TOOL) {
                        val t = history[i]
                        blocks.put(
                            JSONObject().put("type", "tool_result").put("tool_use_id", t.toolCallId)
                                .put("content", t.text.ifBlank { "(kosong)" }).put("is_error", t.isError)
                        )
                        i++
                    }
                    msgs.put(JSONObject().put("role", "user").put("content", blocks))
                }
            }
        }
        body.put("messages", msgs)

        if (o.tools.isNotEmpty()) {
            val arr = JSONArray()
            o.tools.forEach {
                arr.put(JSONObject().put("name", it.name).put("description", it.description).put("input_schema", it.parameters))
            }
            body.put("tools", arr)
        }
        plan.thinking?.let { body.put("thinking", it) }
        plan.effort?.let { body.put("output_config", JSONObject().put("effort", it)) }

        val req = Request.Builder().url("$base/messages")
            .header("x-api-key", p.apiKey.trim())
            .header("anthropic-version", ANTHROPIC_VERSION)
            .post(body.toString().toRequestBody(jsonType)).build()

        val text = StringBuilder()
        val reasoning = StringBuilder()
        var signature = ""
        val blocks = HashMap<Int, AnthropicBlock>()

        execute(req) { source ->
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty()) continue
                val j = try { JSONObject(data) } catch (e: Exception) { continue }
                when (j.str("type")) {
                    "content_block_start" -> {
                        val cb = j.optJSONObject("content_block") ?: continue
                        blocks[j.optInt("index")] = AnthropicBlock(cb.str("type"), cb.str("id"), cb.str("name"))
                    }
                    "content_block_delta" -> {
                        val d = j.optJSONObject("delta") ?: continue
                        when (d.str("type")) {
                            "text_delta" -> {
                                val t = d.str("text")
                                if (t.isNotEmpty()) { text.append(t); onEvent(StreamEvent.Text(t)) }
                            }
                            "thinking_delta" -> {
                                val t = d.str("thinking")
                                if (t.isNotEmpty()) { reasoning.append(t); onEvent(StreamEvent.Reasoning(t)) }
                            }
                            "signature_delta" -> signature = d.str("signature")
                            "input_json_delta" -> blocks[j.optInt("index")]?.args?.append(d.str("partial_json"))
                        }
                    }
                    "error" -> {
                        val e = j.optJSONObject("error")
                        throw LlmException(e?.str("message")?.ifBlank { null } ?: data)
                    }
                    "message_stop" -> break
                }
            }
        }

        val toolCalls = blocks.entries.sortedBy { it.key }.map { it.value }
            .filter { it.type == "tool_use" && it.name.isNotBlank() }
            .map { ToolCall(it.id.ifBlank { "toolu_" + UUID.randomUUID().toString().take(12) }, it.name, it.args.toString().ifBlank { "{}" }) }
        return LlmResult(text.toString(), reasoning.toString(), signature, toolCalls)
    }

    /**
     * Claude 4.7+ dan Claude 5: hanya "adaptive thinking" (+ output_config.effort); budget_tokens ditolak.
     * Claude 4.5 ke bawah / 3.7: "enabled" + budget_tokens.
     */
    private fun planThinking(model: String, o: LlmOptions): ThinkingPlan {
        val level = o.reasoning
        if (level == ReasoningLevel.OFF) return ThinkingPlan(null, null, o.maxTokens ?: 8192)

        if (LEGACY_CLAUDE.containsMatchIn(model)) {
            val want = when (level) {
                ReasoningLevel.LOW -> 2048
                ReasoningLevel.MEDIUM -> 8192
                else -> 16000
            }
            val max = o.maxTokens
            if (max == null) {
                return ThinkingPlan(JSONObject().put("type", "enabled").put("budget_tokens", want), null, want + 8192)
            }
            val budget = minOf(want, max - 1024)
            return if (budget < 1024) ThinkingPlan(null, null, max)
            else ThinkingPlan(JSONObject().put("type", "enabled").put("budget_tokens", budget), null, max)
        }

        val t = JSONObject().put("type", "adaptive")
        if (!model.contains("4-6")) t.put("display", "summarized")
        val eff = when (level) {
            ReasoningLevel.LOW -> "low"
            ReasoningLevel.MEDIUM -> "medium"
            else -> "high"
        }
        return ThinkingPlan(t, eff, o.maxTokens ?: 16000)
    }

    private fun anthropicUserContent(m: ChatMessage): JSONArray {
        val blocks = JSONArray()
        val sb = StringBuilder(m.text)
        for (a in m.attachments) {
            when {
                a.mime.startsWith("image/") -> runCatching {
                    blocks.put(
                        JSONObject().put("type", "image").put(
                            "source", JSONObject().put("type", "base64").put("media_type", a.mime).put("data", b64(a.path))
                        )
                    )
                }
                a.mime == "application/pdf" -> runCatching {
                    blocks.put(
                        JSONObject().put("type", "document").put(
                            "source", JSONObject().put("type", "base64").put("media_type", "application/pdf").put("data", b64(a.path))
                        )
                    )
                }
                else -> sb.append(textAttachment(a.name, a.path))
            }
        }
        val txt = sb.toString()
        if (txt.isNotBlank() || blocks.length() == 0) {
            blocks.put(JSONObject().put("type", "text").put("text", txt.ifBlank { "(kosong)" }))
        }
        return blocks
    }

    // ---------------- util ----------------

    private fun b64(path: String): String = Base64.encodeToString(File(path).readBytes(), Base64.NO_WRAP)

    private fun textAttachment(name: String, path: String): String {
        val content = try { File(path).readText().take(120_000) } catch (e: Exception) { "[file tidak bisa dibaca]" }
        return "\n\n[File: $name]\n```\n$content\n```"
    }

    private fun errorMessage(code: Int, body: String): String {
        val msg = try {
            val j = JSONObject(body)
            val e = j.opt("error")
            when {
                e is JSONObject -> e.str("message").ifBlank { e.toString() }
                e is String -> e
                j.has("message") -> j.str("message")
                else -> body
            }
        } catch (ex: Exception) {
            body
        }
        val hint = if (code == 401 || code == 403) " (periksa API key)" else ""
        return "HTTP $code$hint: ${msg.take(500)}"
    }

    companion object {
        const val ANTHROPIC_VERSION = "2023-06-01"
        private val LEGACY_CLAUDE =
            Regex("claude-3-7|claude-(opus|sonnet|haiku)-4-(0|1|5)\\b|claude-(opus|sonnet)-4-\\d{8}")
    }
}

/** DNS-over-HTTPS dulu; kalau gagal (mis. host lokal seperti ollama.local) jatuh ke DNS sistem. */
internal class FallbackDns(private val primary: Dns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> = try {
        primary.lookup(hostname).ifEmpty { Dns.SYSTEM.lookup(hostname) }
    } catch (e: Exception) {
        Dns.SYSTEM.lookup(hostname)
    }
}

private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

internal fun buildDoh(mode: DnsMode, customUrl: String, bootstrap: String): Dns? {
    val url: String
    val hosts: List<String>
    when (mode) {
        DnsMode.CLOUDFLARE -> { url = "https://cloudflare-dns.com/dns-query"; hosts = listOf("1.1.1.1", "1.0.0.1") }
        DnsMode.GOOGLE -> { url = "https://dns.google/dns-query"; hosts = listOf("8.8.8.8", "8.8.4.4") }
        DnsMode.QUAD9 -> { url = "https://dns.quad9.net/dns-query"; hosts = listOf("9.9.9.9", "149.112.112.112") }
        DnsMode.CUSTOM -> {
            url = customUrl.trim()
            hosts = bootstrap.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        }
        DnsMode.SYSTEM -> return null
    }
    val httpUrl = url.toHttpUrlOrNull() ?: return null
    // Hanya alamat IP literal yang dipakai agar tidak memicu lookup jaringan di main thread.
    val addrs = hosts.filter { IPV4.matches(it) || it.contains(':') }
        .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
    return try {
        val b = DnsOverHttps.Builder()
            .client(OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build())
            .url(httpUrl)
        if (addrs.isNotEmpty()) b.bootstrapDnsHosts(addrs)
        FallbackDns(b.build())
    } catch (e: Exception) {
        null
    }
}
