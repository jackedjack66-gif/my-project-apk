package com.nexchat.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nexchat.app.data.AppSettings
import com.nexchat.app.data.Attachment
import com.nexchat.app.data.ChatMessage
import com.nexchat.app.data.ChatStore
import com.nexchat.app.data.ConvSummary
import com.nexchat.app.data.Conversation
import com.nexchat.app.data.ProviderConfig
import com.nexchat.app.data.ProviderPreset
import com.nexchat.app.data.Role
import com.nexchat.app.data.SettingsStore
import com.nexchat.app.data.ToolCall
import com.nexchat.app.data.str
import com.nexchat.app.net.FileTools
import com.nexchat.app.net.LlmClient
import com.nexchat.app.net.LlmOptions
import com.nexchat.app.net.SearchClient
import com.nexchat.app.net.StreamEvent
import com.nexchat.app.net.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class ConfirmRequest(val title: String, val detail: String, val result: CompletableDeferred<Boolean>)

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx = app
    private val settingsStore = SettingsStore(app)
    private val chatStore = ChatStore(app)
    private val llm = LlmClient()
    private val search = SearchClient { llm.http }
    private val files = FileTools(app)

    var settings by mutableStateOf(settingsStore.load()); private set
    var conversation by mutableStateOf(Conversation()); private set
    var history by mutableStateOf<List<ConvSummary>>(emptyList()); private set
    var isStreaming by mutableStateOf(false); private set
    var status by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var pending by mutableStateOf<List<Attachment>>(emptyList()); private set
    var confirm by mutableStateOf<ConfirmRequest?>(null); private set
    var loadingModels by mutableStateOf<Set<String>>(emptySet()); private set
    var modelErrors by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var connTesting by mutableStateOf(false); private set
    var connTestResult by mutableStateOf<String?>(null); private set

    private var job: Job? = null
    private var saveJob: Job? = null

    init {
        applyDns()
        refreshHistory()
    }

    override fun onCleared() {
        settingsStore.save(settings)
        super.onCleared()
    }

    // ------------------------------------------------------------------
    // Pengaturan & provider
    // ------------------------------------------------------------------

    fun updateSettings(f: (AppSettings) -> AppSettings) {
        val old = settings
        settings = f(old)
        if (settings.dnsMode != old.dnsMode || settings.dnsCustomUrl != old.dnsCustomUrl || settings.dnsBootstrap != old.dnsBootstrap) applyDns()
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400)
            withContext(Dispatchers.IO) { settingsStore.save(settings) }
        }
    }

    fun addProvider(preset: ProviderPreset) {
        val p = ProviderConfig(name = preset.name, type = preset.type, baseUrl = preset.baseUrl)
        updateSettings { it.copy(providers = it.providers + p, activeProviderId = it.activeProviderId ?: p.id) }
    }

    fun updateProvider(id: String, f: (ProviderConfig) -> ProviderConfig) {
        updateSettings { s -> s.copy(providers = s.providers.map { if (it.id == id) f(it) else it }) }
    }

    fun deleteProvider(id: String) {
        updateSettings { s ->
            val rest = s.providers.filterNot { it.id == id }
            s.copy(providers = rest, activeProviderId = if (s.activeProviderId == id) rest.firstOrNull()?.id else s.activeProviderId)
        }
    }

    fun setActiveProvider(id: String) = updateSettings { it.copy(activeProviderId = id) }

    fun selectModel(providerId: String, model: String) {
        updateSettings { s ->
            s.copy(
                activeProviderId = providerId,
                providers = s.providers.map { if (it.id == providerId) it.copy(selectedModel = model) else it }
            )
        }
    }

    fun refreshModels(id: String) {
        val p = settings.providers.firstOrNull { it.id == id } ?: return
        if (id in loadingModels) return
        loadingModels = loadingModels + id
        modelErrors = modelErrors - id
        viewModelScope.launch {
            try {
                val list = llm.fetchModels(p)
                updateProvider(id) { it.copy(models = list, selectedModel = it.selectedModel.ifBlank { list.firstOrNull()?.id.orEmpty() }) }
                if (list.isEmpty()) modelErrors = modelErrors + (id to "Provider tidak mengembalikan model apa pun.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                modelErrors = modelErrors + (id to (e.message ?: "Gagal mengambil model"))
            } finally {
                loadingModels = loadingModels - id
            }
        }
    }

    fun setFolder(uri: Uri) {
        try {
            ctx.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
            // beberapa provider tidak mendukung izin persisten; tetap lanjut
        }
        updateSettings { it.copy(folderUri = uri.toString(), fileToolsEnabled = true) }
    }

    fun clearFolder() {
        if (settings.folderUri.isNotBlank()) {
            try {
                ctx.contentResolver.releasePersistableUriPermission(
                    Uri.parse(settings.folderUri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (e: Exception) {
            }
        }
        updateSettings { it.copy(folderUri = "", fileToolsEnabled = false) }
    }

    private fun applyDns() = llm.setDns(settings.dnsMode, settings.dnsCustomUrl, settings.dnsBootstrap)

    /** Tes koneksi HTTPS ke DuckDuckGo memakai pengaturan DNS saat ini. */
    fun testConnection() {
        if (connTesting) return
        connTesting = true
        connTestResult = null
        viewModelScope.launch {
            connTestResult = withContext(Dispatchers.IO) {
                try {
                    val c = llm.http.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
                    c.newCall(Request.Builder().url("https://html.duckduckgo.com/html/").build()).execute().use {
                        "Berhasil: koneksi aman ke html.duckduckgo.com (HTTP ${it.code})"
                    }
                } catch (e: Exception) {
                    "Gagal: ${e.message}"
                }
            }
            connTesting = false
        }
    }

    fun showError(msg: String) { error = msg }
    fun dismissError() { error = null }

    // ------------------------------------------------------------------
    // Riwayat chat
    // ------------------------------------------------------------------

    private fun refreshHistory() {
        viewModelScope.launch { history = withContext(Dispatchers.IO) { chatStore.list() } }
    }

    private fun switchTo(action: suspend () -> Unit) {
        val j = job
        viewModelScope.launch {
            j?.cancelAndJoin()
            action()
        }
    }

    fun newChat() = switchTo {
        conversation = Conversation()
        pending = emptyList()
        error = null
    }

    fun openChat(id: String) = switchTo {
        val c = withContext(Dispatchers.IO) { chatStore.load(id) }
        if (c != null) {
            conversation = c
            pending = emptyList()
            error = null
        }
    }

    fun deleteChat(id: String) = switchTo {
        withContext(Dispatchers.IO) { chatStore.delete(id) }
        if (conversation.id == id) conversation = Conversation()
        history = withContext(Dispatchers.IO) { chatStore.list() }
    }

    // ------------------------------------------------------------------
    // Lampiran
    // ------------------------------------------------------------------

    fun addAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            for (u in uris) {
                try {
                    val a = withContext(Dispatchers.IO) { importAttachment(u) }
                    pending = pending + a
                } catch (e: Exception) {
                    error = e.message ?: "Gagal menambahkan lampiran"
                }
            }
        }
    }

    fun removeAttachment(a: Attachment) {
        pending = pending - a
        File(a.path).delete()
    }

    private val textExt = setOf(
        "txt", "md", "kt", "java", "py", "js", "ts", "tsx", "jsx", "json", "xml", "html", "css", "csv", "yaml", "yml",
        "sh", "c", "cpp", "h", "go", "rs", "sql", "gradle", "kts", "toml", "ini", "log", "properties", "swift", "php", "rb"
    )
    private val textMimes = setOf("application/json", "application/xml", "application/javascript", "application/x-sh", "application/x-yaml")

    private fun importAttachment(uri: Uri): Attachment {
        val cr = ctx.contentResolver
        var name = "file"
        cr.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) name = c.getString(i) ?: name
            }
        }
        val mime = cr.getType(uri).orEmpty()
        val ext = name.substringAfterLast('.', "").lowercase()
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")

        return when {
            mime.startsWith("image/") -> {
                val out = File(chatStore.attachDir, "${UUID.randomUUID()}.jpg")
                val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri)) { decoder, info, _ ->
                    val maxSide = 1600f
                    val scale = minOf(1f, maxSide / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                Attachment(name, "image/jpeg", out.absolutePath)
            }
            mime == "application/pdf" || ext == "pdf" -> {
                val dest = copyTo(uri, safe)
                if (dest.length() > 25L * 1024 * 1024) { dest.delete(); throw IllegalArgumentException("PDF terlalu besar (maks 25 MB): $name") }
                Attachment(name, "application/pdf", dest.absolutePath)
            }
            mime.startsWith("text/") || ext in textExt || mime in textMimes -> {
                val dest = copyTo(uri, safe)
                Attachment(name, "text/plain", dest.absolutePath)
            }
            else -> throw IllegalArgumentException("Tipe file belum didukung: $name (gunakan gambar, PDF, atau file teks/kode)")
        }
    }

    private fun copyTo(uri: Uri, safeName: String): File {
        val dest = File(chatStore.attachDir, "${UUID.randomUUID()}_$safeName")
        ctx.contentResolver.openInputStream(uri)!!.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
        return dest
    }

    // ------------------------------------------------------------------
    // Kirim pesan & loop agen
    // ------------------------------------------------------------------

    /** @return true bila pesan benar-benar dikirim. */
    fun send(text: String): Boolean {
        if (isStreaming) return false
        val p = settings.activeProvider
        if (p == null) { error = "Belum ada provider. Buka Pengaturan, tambahkan provider, lalu isi API key."; return false }
        if (p.selectedModel.isBlank()) { error = "Pilih model dulu (ketuk nama model di bagian atas)."; return false }
        if (text.isBlank() && pending.isEmpty()) return false

        error = null
        val msg = ChatMessage(role = Role.USER, text = text.trim(), attachments = pending)
        pending = emptyList()
        val title = if (conversation.messages.isEmpty())
            msg.text.ifBlank { msg.attachments.first().name }.replace('\n', ' ').take(40)
        else conversation.title
        conversation = conversation.copy(title = title, messages = conversation.messages + msg)
        job = viewModelScope.launch { runAgent(p) }
        return true
    }

    fun stop() {
        job?.cancel()
    }

    /** Ubah pesan pengguna lalu kirim ulang. Semua balasan setelah pesan itu dibuang. */
    fun editMessage(id: String, newText: String) {
        val idx = conversation.messages.indexOfFirst { it.id == id }
        if (idx < 0) return
        val orig = conversation.messages[idx]
        if (orig.role != Role.USER) return
        switchTo {
            conversation = conversation.copy(messages = conversation.messages.take(idx))
            pending = orig.attachments
            if (!send(newText)) pending = emptyList()
        }
    }

    /** Buat ulang jawaban terakhir. */
    fun regenerate() {
        if (isStreaming) return
        val p = settings.activeProvider ?: return
        if (p.selectedModel.isBlank()) { error = "Pilih model dulu."; return }
        val idx = conversation.messages.indexOfLast { it.role == Role.USER }
        if (idx < 0) return
        error = null
        conversation = conversation.copy(messages = conversation.messages.take(idx + 1))
        job = viewModelScope.launch { runAgent(p) }
    }

    fun resolveConfirm(ok: Boolean) {
        confirm?.result?.complete(ok)
        confirm = null
    }

    private suspend fun runAgent(provider: ProviderConfig) {
        isStreaming = true
        try {
            var round = 0
            while (round < MAX_ROUNDS) {
                round++
                val s = settings
                val opts = LlmOptions(
                    maxTokens = if (s.maxTokensAuto) null else s.maxTokens,
                    reasoning = s.reasoning,
                    system = buildSystemPrompt(s),
                    tools = buildTools(s)
                )
                val apiHistory = cleanHistory(conversation.messages)
                val placeholder = ChatMessage(role = Role.ASSISTANT)
                conversation = conversation.copy(messages = conversation.messages + placeholder)

                val textBuf = StringBuffer()
                val reasonBuf = StringBuffer()
                val result = coroutineScope {
                    val ticker = launch {
                        while (true) {
                            flush(placeholder.id, textBuf, reasonBuf)
                            delay(70)
                        }
                    }
                    try {
                        llm.stream(provider, provider.selectedModel, apiHistory, opts) { ev ->
                            when (ev) {
                                is StreamEvent.Text -> textBuf.append(ev.delta)
                                is StreamEvent.Reasoning -> reasonBuf.append(ev.delta)
                            }
                        }
                    } finally {
                        ticker.cancel()
                        flush(placeholder.id, textBuf, reasonBuf)
                    }
                }

                updateMessage(placeholder.id) {
                    it.copy(
                        text = result.text, reasoning = result.reasoning,
                        thinkingSignature = result.signature, toolCalls = result.toolCalls
                    )
                }
                if (result.toolCalls.isEmpty()) break

                for (call in result.toolCalls) {
                    status = describe(call)
                    val out = executeTool(call)
                    conversation = conversation.copy(
                        messages = conversation.messages + ChatMessage(
                            role = Role.TOOL, text = out, toolCallId = call.id,
                            toolName = call.name, isError = out.startsWith("Error")
                        )
                    )
                }
                status = null
                if (round == MAX_ROUNDS) error = "Terlalu banyak langkah alat berturut-turut; dihentikan."
            }
        } catch (e: CancellationException) {
            // dihentikan pengguna: teks parsial tetap disimpan
        } catch (e: Exception) {
            if (currentCoroutineContext().isActive) error = e.message ?: e.toString()
        } finally {
            isStreaming = false
            status = null
            confirm = null
            conversation = conversation.copy(
                messages = conversation.messages.filterNot {
                    it.role == Role.ASSISTANT && it.text.isBlank() && it.reasoning.isBlank() && it.toolCalls.isEmpty()
                },
                updatedAt = System.currentTimeMillis()
            )
            withContext(NonCancellable + Dispatchers.IO) { chatStore.save(conversation) }
            refreshHistory()
        }
    }

    private fun flush(id: String, text: StringBuffer, reasoning: StringBuffer) {
        val t = text.toString()
        val r = reasoning.toString()
        updateMessage(id) { if (it.text == t && it.reasoning == r) it else it.copy(text = t, reasoning = r) }
    }

    private fun updateMessage(id: String, f: (ChatMessage) -> ChatMessage) {
        conversation = conversation.copy(messages = conversation.messages.map { if (it.id == id) f(it) else it })
    }

    /** Pastikan setiap tool_call punya hasilnya; buang pesan kosong/sisa yang tidak valid. */
    private fun cleanHistory(msgs: List<ChatMessage>): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        var i = 0
        while (i < msgs.size) {
            val m = msgs[i]
            when {
                m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty() -> {
                    var j = i + 1
                    val results = mutableListOf<ChatMessage>()
                    while (j < msgs.size && msgs[j].role == Role.TOOL) { results += msgs[j]; j++ }
                    val ids = m.toolCalls.map { it.id }.toSet()
                    if (results.map { it.toolCallId }.toSet().containsAll(ids)) {
                        out += m
                        out += results
                    } else if (m.text.isNotBlank()) {
                        out += m.copy(toolCalls = emptyList())
                    }
                    i = j
                }
                m.role == Role.TOOL -> i++
                m.role == Role.ASSISTANT && m.text.isBlank() -> i++
                else -> { out += m; i++ }
            }
        }
        return out
    }

    // ------------------------------------------------------------------
    // Alat (tools)
    // ------------------------------------------------------------------

    private fun schema(vararg props: Pair<String, String>, required: List<String> = props.map { it.first }): JSONObject {
        val p = JSONObject()
        props.forEach { p.put(it.first, JSONObject().put("type", "string").put("description", it.second)) }
        return JSONObject().put("type", "object").put("properties", p).put("required", JSONArray(required))
    }

    private fun buildTools(s: AppSettings): List<ToolSpec> {
        val t = mutableListOf<ToolSpec>()
        if (s.webSearchEnabled) {
            t += ToolSpec("web_search", "Search the web for current information. Returns titles, URLs and snippets.", schema("query" to "Search query"))
            t += ToolSpec("read_webpage", "Fetch the readable text of a web page by URL.", schema("url" to "Full URL starting with https://"))
        }
        if (s.fileToolsEnabled && s.folderUri.isNotBlank()) {
            t += ToolSpec("list_files", "List files and folders. Path is relative to the user-approved root folder; empty means the root.", schema("path" to "Folder path, e.g. 'src/app'", "recursive" to "Set to 'true' to also list everything inside subfolders", required = emptyList()))
            t += ToolSpec("read_file", "Read a text file from the approved folder. Large files are returned in chunks: pass offset to continue from where the previous chunk ended.", schema("path" to "File path relative to the root", "offset" to "Start character, default 0", "limit" to "Max characters to return, default 200000", required = listOf("path")))
            t += ToolSpec("write_file", "Create a file or fully overwrite an existing file in the approved folder. Parent folders are created automatically.", schema("path" to "File path relative to the root", "content" to "Full new file content"))
            t += ToolSpec("edit_file", "Replace one exact piece of text in an existing file. old_text must match exactly once.", schema("path" to "File path relative to the root", "old_text" to "Exact text to replace", "new_text" to "Replacement text"))
            t += ToolSpec("create_folder", "Create a folder (and any missing parent folders).", schema("path" to "Folder path relative to the root"))
            t += ToolSpec("rename_file", "Rename a file or folder in place (stays in the same parent folder). To change its folder use move_file.", schema("path" to "Current path relative to the root", "new_name" to "New name only, without '/'"))
            t += ToolSpec("move_file", "Move (and optionally rename) a file or folder to a new path inside the approved folder. Missing destination folders are created.", schema("from" to "Current path relative to the root", "to" to "Destination path including the final name"))
            t += ToolSpec("append_file", "Append text to the end of a file (creates it if missing). Use this to build large files in several steps.", schema("path" to "File path relative to the root", "content" to "Text to append"))
            t += ToolSpec("copy_file", "Copy a file to a new path. Fails if the destination exists.", schema("from" to "Source file path", "to" to "Destination path including the final name"))
            t += ToolSpec(
                "merge_files",
                "Concatenate several files, in the given order, into ONE new file. Done on the device, so file contents do not pass through the model. Prefer this over rewriting text with write_file. Fails if the output exists.",
                JSONObject().put("type", "object").put(
                    "properties", JSONObject()
                        .put("sources", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "Ordered list of source file paths"))
                        .put("output", JSONObject().put("type", "string").put("description", "Path of the new merged file"))
                        .put("separator", JSONObject().put("type", "string").put("description", "Text inserted between files; default is a blank line"))
                ).put("required", JSONArray(listOf("sources", "output")))
            )
            t += ToolSpec("search_in_files", "Search for text inside all text files under a folder (recursive). Returns path:line: text.", schema("query" to "Text to find (case-insensitive)", "path" to "Folder to search in, empty for the root", required = listOf("query")))
            if (s.allowDelete) {
                t += ToolSpec("delete_file", "Permanently delete a file or a folder (recursively). Cannot be undone.", schema("path" to "Path relative to the root"))
            }
        }
        return t
    }

    private fun buildSystemPrompt(s: AppSettings): String {
        val sb = StringBuilder()
        if (s.systemPrompt.isNotBlank()) sb.append(s.systemPrompt.trim()).append("\n\n")
        sb.append("Current date: ").append(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())).append('.')
        if (s.webSearchEnabled) sb.append("\nYou can use web_search and read_webpage for up-to-date information; mention the source URLs you relied on.")
        if (s.fileToolsEnabled && s.folderUri.isNotBlank()) {
            sb.append("\nYou can work with files in one user-approved folder using list_files, read_file, write_file, edit_file, create_folder, rename_file, move_file, copy_file, append_file, merge_files and search_in_files")
            if (s.allowDelete) sb.append(" (and delete_file)")
            sb.append(". ")
            sb.append("Paths are relative to that folder and use '/' separators. Read a file before editing it and prefer edit_file for small changes. To combine files use merge_files instead of rewriting their text; to extend a file use append_file; read big files in chunks with offset.")
        }
        return sb.toString()
    }

    private fun describe(c: ToolCall): String {
        val a = try { JSONObject(c.arguments) } catch (e: Exception) { JSONObject() }
        return when (c.name) {
            "web_search" -> "Mencari: ${a.str("query")}"
            "read_webpage" -> "Membaca halaman: ${a.str("url")}"
            "list_files" -> "Melihat folder: /${a.str("path")}"
            "read_file" -> "Membaca file: ${a.str("path")}"
            "write_file" -> "Menulis file: ${a.str("path")}"
            "edit_file" -> "Mengedit file: ${a.str("path")}"
            "create_folder" -> "Membuat folder: ${a.str("path")}"
            "rename_file" -> "Mengganti nama: ${a.str("path")}"
            "move_file" -> "Memindahkan: ${a.str("from")}"
            "delete_file" -> "Menghapus: ${a.str("path")}"
            "append_file" -> "Menambah isi file: ${a.str("path")}"
            "copy_file" -> "Menyalin: ${a.str("from")}"
            "merge_files" -> "Menggabungkan file ke: ${a.str("output")}"
            "search_in_files" -> "Mencari di file: ${a.str("query")}"
            else -> "Menjalankan ${c.name}"
        }
    }

    private suspend fun ask(title: String, detail: String): Boolean {
        val d = CompletableDeferred<Boolean>()
        confirm = ConfirmRequest(title, detail, d)
        try {
            return d.await()
        } finally {
            confirm = null
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private suspend fun executeTool(call: ToolCall): String {
        val a = try { JSONObject(call.arguments) } catch (e: Exception) { JSONObject() }
        val s = settings
        val fileOk = s.fileToolsEnabled && s.folderUri.isNotBlank()
        return try {
            when (call.name) {
                "web_search" ->
                    if (!s.webSearchEnabled) "Error: web search sedang dimatikan"
                    else search.search(s, a.str("query"))
                "read_webpage" ->
                    if (!s.webSearchEnabled) "Error: web search sedang dimatikan"
                    else search.readPage(a.str("url"))
                "list_files" ->
                    if (!fileOk) "Error: akses file dimatikan" else io { files.list(s.folderUri, a.str("path"), a.str("recursive").equals("true", ignoreCase = true)) }
                "read_file" ->
                    if (!fileOk) "Error: akses file dimatikan" else io { files.read(s.folderUri, a.str("path"), a.str("offset").toIntOrNull() ?: 0, a.str("limit").toIntOrNull() ?: 200_000) }
                "write_file" -> {
                    val path = a.str("path")
                    val content = a.str("content")
                    when {
                        !fileOk -> "Error: akses file dimatikan"
                        s.fileConfirm && !ask("AI ingin menulis file", "$path\n(${content.length} karakter)\n\n${content.take(800)}") ->
                            "Error: ditolak oleh pengguna"
                        else -> io { files.write(s.folderUri, path, content) }
                    }
                }
                "edit_file" -> {
                    val path = a.str("path")
                    val old = a.str("old_text")
                    val new = a.str("new_text")
                    when {
                        !fileOk -> "Error: akses file dimatikan"
                        s.fileConfirm && !ask("AI ingin mengedit file", "$path\n\nGANTI:\n${old.take(500)}\n\nMENJADI:\n${new.take(500)}") ->
                            "Error: ditolak oleh pengguna"
                        else -> io { files.edit(s.folderUri, path, old, new) }
                    }
                }
                "create_folder" ->
                    if (!fileOk) "Error: akses file dimatikan" else io { files.createFolder(s.folderUri, a.str("path")) }
                "rename_file" -> {
                    val path = a.str("path")
                    val newName = a.str("new_name")
                    when {
                        !fileOk -> "Error: akses file dimatikan"
                        s.fileConfirm && !ask("AI ingin mengganti nama", "$path\n\nMENJADI:\n$newName") -> "Error: ditolak oleh pengguna"
                        else -> io { files.rename(s.folderUri, path, newName) }
                    }
                }
                "move_file" -> {
                    val from = a.str("from")
                    val to = a.str("to")
                    when {
                        !fileOk -> "Error: akses file dimatikan"
                        s.fileConfirm && !ask("AI ingin memindahkan", "$from\n\nKE:\n$to") -> "Error: ditolak oleh pengguna"
                        else -> io { files.move(s.folderUri, from, to) }
                    }
                }
                "append_file" -> {
                    val path = a.str("path")
                    val content = a.str("content")
                    when {
                        !fileOk -> "Error: akses file dimatikan"
                        s.fileConfirm && !ask("AI ingin menambah isi file", "$path\n(+${content.length} karakter)\n\n${content.take(800)}") -> "Error: ditolak oleh pengguna"
                        else -> io { files.append(s.folderUri, path, content) }
                    }
                }
                "copy_file" -> {
                    val from = a.str("from")
                    val to = a.str("to")
                    when {
                        !fileOk -> "Error: akses file dimatikan"
                        s.fileConfirm && !ask("AI ingin menyalin file", "$from\n\nKE:\n$to") -> "Error: ditolak oleh pengguna"
                        else -> io { files.copy(s.folderUri, from, to) }
                    }
                }
                "merge_files" -> {
                    val arr = a.optJSONArray("sources") ?: try { JSONArray(a.str("sources")) } catch (e: Exception) { null }
                    val sources = if (arr == null) emptyList() else (0 until arr.length()).map { arr.optString(it) }
                    val output = a.str("output")
                    val sep = a.str("separator").ifEmpty { "\n\n" }
                    when {
                        !fileOk -> "Error: akses file dimatikan"
                        sources.isEmpty() -> "Error: sources kosong atau formatnya salah"
                        s.fileConfirm && !ask("AI ingin menggabungkan file", sources.joinToString("\n") { "+ $it" } + "\n\nMENJADI:\n$output") -> "Error: ditolak oleh pengguna"
                        else -> io { files.merge(s.folderUri, sources, output, sep) }
                    }
                }
                "search_in_files" ->
                    if (!fileOk) "Error: akses file dimatikan" else io { files.search(s.folderUri, a.str("path"), a.str("query")) }
                "delete_file" -> {
                    val path = a.str("path")
                    when {
                        !fileOk -> "Error: akses file dimatikan"
                        !s.allowDelete -> "Error: penghapusan dimatikan di Pengaturan"
                        s.fileConfirm && !ask("AI ingin MENGHAPUS", "$path\n\nTindakan ini tidak bisa dibatalkan.") -> "Error: ditolak oleh pengguna"
                        else -> io { files.delete(s.folderUri, path) }
                    }
                }
                else -> "Error: alat '${call.name}' tidak dikenal"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Error: ${e.message ?: e.toString()}"
        }
    }

    companion object {
        private const val MAX_ROUNDS = 12
    }
}
