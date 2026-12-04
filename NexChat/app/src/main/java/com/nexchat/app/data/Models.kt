package com.nexchat.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// ---------- helper JSON ----------

/** optString yang aman terhadap JSON null (org.json Android mengembalikan "null"). */
fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key, "")

private fun <T> JSONArray?.mapObjects(f: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { i -> optJSONObject(i)?.let(f) }
}

private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: default

// ---------- provider ----------

enum class ProviderType(val label: String) {
    OPENAI("OpenAI"),
    OPENROUTER("OpenRouter"),
    ANTHROPIC("Claude (Anthropic)"),
    CUSTOM("OpenAI-compatible")
}

data class ProviderPreset(val name: String, val type: ProviderType, val baseUrl: String)

val PROVIDER_PRESETS = listOf(
    ProviderPreset("OpenAI", ProviderType.OPENAI, "https://api.openai.com/v1"),
    ProviderPreset("OpenRouter", ProviderType.OPENROUTER, "https://openrouter.ai/api/v1"),
    ProviderPreset("Claude (Anthropic)", ProviderType.ANTHROPIC, "https://api.anthropic.com/v1"),
    ProviderPreset("Google Gemini", ProviderType.CUSTOM, "https://generativelanguage.googleapis.com/v1beta/openai"),
    ProviderPreset("Groq", ProviderType.CUSTOM, "https://api.groq.com/openai/v1"),
    ProviderPreset("DeepSeek", ProviderType.CUSTOM, "https://api.deepseek.com/v1"),
    ProviderPreset("Mistral", ProviderType.CUSTOM, "https://api.mistral.ai/v1"),
    ProviderPreset("Ollama / LM Studio (lokal)", ProviderType.CUSTOM, "http://192.168.1.2:11434/v1"),
    ProviderPreset("Custom (OpenAI-compatible)", ProviderType.CUSTOM, "")
)

data class ModelInfo(val id: String, val name: String = id)

data class ProviderConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: ProviderType,
    val baseUrl: String,
    val apiKey: String = "",
    val selectedModel: String = "",
    val models: List<ModelInfo> = emptyList(),
)

// ---------- settings ----------

enum class ReasoningLevel(val label: String) {
    OFF("Mati"), LOW("Rendah"), MEDIUM("Sedang"), HIGH("Tinggi")
}

enum class DnsMode(val label: String) {
    SYSTEM("Bawaan sistem"),
    CLOUDFLARE("Cloudflare (1.1.1.1)"),
    GOOGLE("Google (8.8.8.8)"),
    QUAD9("Quad9 (9.9.9.9)"),
    CUSTOM("Custom (URL DoH sendiri)")
}

enum class SearchProvider(val label: String) {
    DUCKDUCKGO("DuckDuckGo (tanpa key)"),
    TAVILY("Tavily"),
    BRAVE("Brave Search"),
    SERPAPI("SerpApi (hasil Google)"),
    SEARXNG("SearXNG (server sendiri)"),
    GOOGLE_CSE("Google Custom Search (lama)")
}

data class AppSettings(
    val providers: List<ProviderConfig> = emptyList(),
    val activeProviderId: String? = null,
    val systemPrompt: String = "",
    val maxTokensAuto: Boolean = true,
    val maxTokens: Int = 4096,
    val tokenPresets: List<Int> = listOf(1024, 2048, 4096, 8192, 16384, 32000),
    val reasoning: ReasoningLevel = ReasoningLevel.OFF,
    val webSearchEnabled: Boolean = false,
    val searchProvider: SearchProvider = SearchProvider.DUCKDUCKGO,
    val tavilyKey: String = "",
    val braveKey: String = "",
    val serpApiKey: String = "",
    val searxngUrl: String = "",
    val googleKey: String = "",
    val googleCx: String = "",
    val fileToolsEnabled: Boolean = false,
    val fileConfirm: Boolean = true,
    val allowDelete: Boolean = false,
    val dnsMode: DnsMode = DnsMode.SYSTEM,
    val dnsCustomUrl: String = "",
    val dnsBootstrap: String = "",
    val showReasoning: Boolean = true,
    val showToolCalls: Boolean = true,
    val showToolResults: Boolean = true,
    val folderUri: String = "",
) {
    val activeProvider: ProviderConfig?
        get() = providers.firstOrNull { it.id == activeProviderId } ?: providers.firstOrNull()
}

fun ProviderConfig.toJson(): JSONObject = JSONObject()
    .put("id", id).put("name", name).put("type", type.name)
    .put("baseUrl", baseUrl).put("apiKey", apiKey).put("selectedModel", selectedModel)
    .put("models", JSONArray().also { a ->
        models.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name)) }
    })

fun providerFromJson(o: JSONObject) = ProviderConfig(
    id = o.str("id").ifBlank { UUID.randomUUID().toString() },
    name = o.str("name"),
    type = enumOr(o.str("type"), ProviderType.CUSTOM),
    baseUrl = o.str("baseUrl"),
    apiKey = o.str("apiKey"),
    selectedModel = o.str("selectedModel"),
    models = o.optJSONArray("models").mapObjects { ModelInfo(it.str("id"), it.str("name").ifBlank { it.str("id") }) }
)

fun AppSettings.toJson(): JSONObject = JSONObject().apply {
    put("providers", JSONArray().also { a -> providers.forEach { a.put(it.toJson()) } })
    put("activeProviderId", activeProviderId ?: "")
    put("systemPrompt", systemPrompt)
    put("maxTokensAuto", maxTokensAuto)
    put("maxTokens", maxTokens)
    put("tokenPresets", JSONArray(tokenPresets))
    put("reasoning", reasoning.name)
    put("webSearchEnabled", webSearchEnabled)
    put("searchProvider", searchProvider.name)
    put("tavilyKey", tavilyKey)
    put("braveKey", braveKey)
    put("serpApiKey", serpApiKey)
    put("searxngUrl", searxngUrl)
    put("googleKey", googleKey)
    put("googleCx", googleCx)
    put("fileToolsEnabled", fileToolsEnabled)
    put("fileConfirm", fileConfirm)
    put("allowDelete", allowDelete)
    put("dnsMode", dnsMode.name)
    put("dnsCustomUrl", dnsCustomUrl)
    put("dnsBootstrap", dnsBootstrap)
    put("showReasoning", showReasoning)
    put("showToolCalls", showToolCalls)
    put("showToolResults", showToolResults)
    put("folderUri", folderUri)
}

fun settingsFromJson(o: JSONObject): AppSettings {
    val d = AppSettings()
    val presets = o.optJSONArray("tokenPresets")
        ?.let { a -> (0 until a.length()).map { a.optInt(it) }.filter { it > 0 } }
        ?.takeIf { it.isNotEmpty() } ?: d.tokenPresets
    return AppSettings(
        providers = o.optJSONArray("providers").mapObjects { providerFromJson(it) },
        activeProviderId = o.str("activeProviderId").ifBlank { null },
        systemPrompt = o.str("systemPrompt"),
        maxTokensAuto = o.optBoolean("maxTokensAuto", d.maxTokensAuto),
        maxTokens = o.optInt("maxTokens", d.maxTokens),
        tokenPresets = presets,
        reasoning = enumOr(o.str("reasoning"), ReasoningLevel.OFF),
        webSearchEnabled = o.optBoolean("webSearchEnabled", false),
        searchProvider = enumOr(o.str("searchProvider"), SearchProvider.DUCKDUCKGO),
        tavilyKey = o.str("tavilyKey"),
        braveKey = o.str("braveKey"),
        serpApiKey = o.str("serpApiKey"),
        searxngUrl = o.str("searxngUrl"),
        googleKey = o.str("googleKey"),
        googleCx = o.str("googleCx"),
        fileToolsEnabled = o.optBoolean("fileToolsEnabled", false),
        fileConfirm = o.optBoolean("fileConfirm", true),
        allowDelete = o.optBoolean("allowDelete", false),
        dnsMode = enumOr(o.str("dnsMode"), DnsMode.SYSTEM),
        dnsCustomUrl = o.str("dnsCustomUrl"),
        dnsBootstrap = o.str("dnsBootstrap"),
        showReasoning = o.optBoolean("showReasoning", true),
        showToolCalls = o.optBoolean("showToolCalls", true),
        showToolResults = o.optBoolean("showToolResults", true),
        folderUri = o.str("folderUri"),
    )
}

// ---------- chat ----------

enum class Role { USER, ASSISTANT, TOOL }

data class Attachment(val name: String, val mime: String, val path: String)

data class ToolCall(val id: String, val name: String, val arguments: String)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: Role,
    val text: String = "",
    val attachments: List<Attachment> = emptyList(),
    val reasoning: String = "",
    val thinkingSignature: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String = "",
    val toolName: String = "",
    val isError: Boolean = false,
)

data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
)

data class ConvSummary(val id: String, val title: String, val updatedAt: Long)

fun ChatMessage.toJson(): JSONObject = JSONObject()
    .put("id", id).put("role", role.name).put("text", text)
    .put("reasoning", reasoning).put("signature", thinkingSignature)
    .put("toolCallId", toolCallId).put("toolName", toolName).put("isError", isError)
    .put("attachments", JSONArray().also { a ->
        attachments.forEach { a.put(JSONObject().put("name", it.name).put("mime", it.mime).put("path", it.path)) }
    })
    .put("toolCalls", JSONArray().also { a ->
        toolCalls.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("arguments", it.arguments)) }
    })

fun messageFromJson(o: JSONObject) = ChatMessage(
    id = o.str("id").ifBlank { UUID.randomUUID().toString() },
    role = enumOr(o.str("role"), Role.USER),
    text = o.str("text"),
    reasoning = o.str("reasoning"),
    thinkingSignature = o.str("signature"),
    toolCallId = o.str("toolCallId"),
    toolName = o.str("toolName"),
    isError = o.optBoolean("isError", false),
    attachments = o.optJSONArray("attachments").mapObjects { Attachment(it.str("name"), it.str("mime"), it.str("path")) },
    toolCalls = o.optJSONArray("toolCalls").mapObjects { ToolCall(it.str("id"), it.str("name"), it.str("arguments")) },
)

fun Conversation.toJson(): JSONObject = JSONObject()
    .put("id", id).put("title", title).put("updatedAt", updatedAt)
    .put("messages", JSONArray().also { a -> messages.forEach { a.put(it.toJson()) } })

fun conversationFromJson(o: JSONObject) = Conversation(
    id = o.str("id"),
    title = o.str("title"),
    updatedAt = o.optLong("updatedAt", 0L),
    messages = o.optJSONArray("messages").mapObjects { messageFromJson(it) },
)
