package com.example.musicdj

import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore.Audio.Media as AM
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.reflect.KProperty

// ---------- Setelan (SharedPreferences privat aplikasi) ----------
class Pref<T>(private val p: SharedPreferences, private val k: String, private val d: T) {
    @Suppress("UNCHECKED_CAST")
    operator fun getValue(r: Any?, prop: KProperty<*>): T =
        if (d is Boolean) p.getBoolean(k, d) as T else (p.getString(k, d as String) ?: d) as T

    operator fun setValue(r: Any?, prop: KProperty<*>, v: T) {
        p.edit().apply { if (v is Boolean) putBoolean(k, v) else putString(k, v as String) }.apply()
    }
}

class Prov(val id: String, val label: String, val url: String, val hint: String, val defModel: String = "")

val PROVIDERS = listOf(
    Prov("custom", "OpenAI-compatible (Base URL sendiri)", "", "nama model dari layananmu", "claude-3-5-haiku-20241022"),
    Prov("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "format penyedia/model, mis. openai/gpt-4o-mini"),
    Prov("openai", "OpenAI", "https://api.openai.com/v1", "mis. gpt-4o-mini"),
    Prov("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "mis. gemini-2.5-flash", "gemini-2.5-flash"),
    Prov("groq", "Groq", "https://api.groq.com/openai/v1", "mis. llama-3.3-70b-versatile"),
    Prov("deepseek", "DeepSeek", "https://api.deepseek.com", "mis. deepseek-chat"),
    Prov("anthropic", "Anthropic (langsung)", "https://api.anthropic.com", "mis. claude-3-5-haiku-20241022")
)

class Cfg(private val p: SharedPreferences) {
    var provider by Pref(p, "prov2", "custom")
    var customUrl by Pref(p, "url", "https://aiapiflow.com")
    var maxSongs by Pref(p, "max", "100")
    var mode by Pref(p, "mode", "all") // "all" = semua file (path), "saf" = folder pilihan
    var dir by Pref(p, "dir", "/storage/emulated/0/Music")
    var treeUri by Pref(p, "tree", "")

    // Setiap penyedia menyimpan API key dan model-nya sendiri.
    fun keyOf(id: String) = p.getString("key_$id", "") ?: ""
    fun modelOf(id: String) = p.getString("model_$id", null) ?: PROVIDERS.first { it.id == id }.defModel
    fun save(id: String, key: String, model: String) {
        p.edit().putString("key_$id", key).putString("model_$id", model).apply()
    }

    // Nilai aktif sesuai penyedia yang dipilih.
    val anthropic: Boolean get() = provider == "anthropic"
    val apiKey: String get() = keyOf(provider)
    val model: String get() = modelOf(provider)
    val baseUrl: String get() = if (provider == "custom") customUrl else PROVIDERS.first { it.id == provider }.url

    fun maxN() = maxSongs.toIntOrNull()?.coerceIn(1, 1000) ?: 100
    fun ready() = apiKey.isNotBlank() && model.isNotBlank() && baseUrl.isNotBlank()
}

// ---------- Lagu ----------
class Song(val uri: Uri, val title: String, val artist: String, val durationMs: Long) {
    val key = uri.toString()
    fun item(): MediaItem = MediaItem.Builder()
        .setMediaId(key)
        .setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist.ifBlank { null }).build())
        .build()
}

object Library {
    fun scan(ctx: Context, cfg: Cfg): List<Song> =
        if (cfg.mode == "saf") {
            if (cfg.treeUri.isBlank()) emptyList() else scanTree(ctx, Uri.parse(cfg.treeUri))
        } else scanStore(ctx, cfg.dir)

    // Mode "Semua file": MediaStore (cara yang sama dengan on_audio_query), hanya MP3, difilter ke path folder.
    private fun scanStore(ctx: Context, dir: String): List<Song> {
        val out = mutableListOf<Song>()
        val sel = StringBuilder("${AM.MIME_TYPE} = 'audio/mpeg'")
        val args = mutableListOf<String>()
        if (dir.isNotBlank()) { sel.append(" AND ${AM.DATA} LIKE ?"); args += dir.trimEnd('/') + "/%" }
        val proj = arrayOf(AM._ID, AM.TITLE, AM.ARTIST, AM.DURATION, AM.DATA)
        ctx.contentResolver.query(
            AM.EXTERNAL_CONTENT_URI, proj, sel.toString(), args.toTypedArray(), "${AM.TITLE} COLLATE NOCASE ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(4) ?: ""
                val title = c.getString(1)?.takeIf { it.isNotBlank() } ?: File(path).nameWithoutExtension
                val artist = c.getString(2)?.takeIf { it != "<unknown>" } ?: ""
                out += Song(ContentUris.withAppendedId(AM.EXTERNAL_CONTENT_URI, c.getLong(0)), title, artist, c.getLong(3))
            }
        }
        return out
    }

    // Mode "Folder pilihan": telusuri folder lewat DocumentsContract. Judul dari nama file saja (tag tidak dibaca).
    private fun scanTree(ctx: Context, tree: Uri): List<Song> {
        val out = mutableListOf<Song>()
        fun visit(docId: String) {
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            ctx.contentResolver.query(kids, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2)
                    if (mime == Document.MIME_TYPE_DIR) visit(id)
                    else if (name.lowercase().endsWith(".mp3") || mime == "audio/mpeg") {
                        out += Song(DocumentsContract.buildDocumentUriUsingTree(tree, id), name.substringBeforeLast('.'), "", 0L)
                    }
                }
            }
        }
        visit(DocumentsContract.getTreeDocumentId(tree))
        return out.sortedBy { it.title.lowercase() }
    }
}

// ---------- Panggilan API: OpenAI-compatible (semua penyedia kecuali Anthropic) atau Anthropic langsung ----------
object Ai {
    fun complete(cfg: Cfg, system: String, user: String): String {
        val an = cfg.anthropic
        val url: String
        val body: JSONObject
        if (an) {
            url = "https://api.anthropic.com/v1/messages"
            body = JSONObject().put("model", cfg.model.trim()).put("max_tokens", 8000).put("system", system)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
        } else {
            url = cfg.baseUrl.trim().trimEnd('/') + "/chat/completions"
            body = JSONObject().put("model", cfg.model.trim()).put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", user)))
        }
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 30000
        c.readTimeout = 240000
        c.setRequestProperty("Content-Type", "application/json")
        if (an) {
            c.setRequestProperty("x-api-key", cfg.apiKey.trim())
            c.setRequestProperty("anthropic-version", "2023-06-01")
        } else c.setRequestProperty("Authorization", "Bearer ${cfg.apiKey.trim()}")
        c.outputStream.use { it.write(body.toString().toByteArray()) }

        val ok = c.responseCode in 200..299
        val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (!ok) throw RuntimeException("API ${c.responseCode}: ${text.take(300)}")
        val j = JSONObject(text)
        if (!an) return j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        val a = j.getJSONArray("content")
        return (0 until a.length()).map { a.getJSONObject(it) }
            .filter { it.optString("type") == "text" }.joinToString("") { it.getString("text") }
    }
}

// ---------- AI DJ: pilih lagu dari daftar lokal berdasarkan suasana hati ----------
object Dj {
    private const val CHUNK = 1500 // jumlah lagu per permintaan ke AI

    private fun system(max: Int) =
        "Kamu adalah DJ. Pengguna mengirim permintaan suasana hati dan daftar lagu lokal (format: nomor|judul|artis). " +
        "Pilih paling banyak $max lagu dari daftar yang paling cocok dengan permintaan, berdasarkan judul dan artis, " +
        "urutkan dari yang paling cocok. Pakai hanya nomor yang ada di daftar, jangan mengarang. " +
        "Jangan memaksa sampai $max; kalau yang cocok sedikit, pilih sedikit. " +
        "Balas HANYA JSON: {\"ids\":[nomor,nomor,...]}"

    private fun parseIds(raw: String): List<Int> = try {
        val j = JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1))
        val a = j.optJSONArray("ids") ?: JSONArray()
        (0 until a.length()).map { a.optInt(it, -1) }
    } catch (e: Exception) { emptyList() }

    suspend fun pick(cfg: Cfg, prompt: String, songs: List<Song>, max: Int, status: (String) -> Unit): List<Song> {
        val chunks = songs.chunked(CHUNK)
        val lists = chunks.mapIndexed { ci, ch ->
            if (chunks.size > 1) status("AI memilih... bagian ${ci + 1}/${chunks.size}")
            val listText = ch.mapIndexed { i, s ->
                "${i + 1}|${s.title.replace('|', '/')}|${s.artist.replace('|', '/')}"
            }.joinToString("\n")
            val raw = withContext(Dispatchers.IO) {
                Ai.complete(cfg, system(max), "Permintaan: $prompt\n\nDaftar lagu:\n$listText")
            }
            parseIds(raw).mapNotNull { ch.getOrNull(it - 1) }.distinct()
        }
        // Gabungkan bergantian antar bagian supaya adil, lalu potong sesuai batas.
        val out = mutableListOf<Song>()
        var i = 0
        while (out.size < max && lists.any { i < it.size }) {
            lists.forEach { if (i < it.size && out.size < max) out += it[i] }
            i++
        }
        return out
    }
}
