package com.example.tagchat

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.TagOptionSingleton
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.reflect.KProperty

// ---------- Pengaturan (disimpan di penyimpanan privat aplikasi) ----------
class Pref<T>(private val p: SharedPreferences, private val k: String, private val d: T) {
    @Suppress("UNCHECKED_CAST")
    operator fun getValue(r: Any?, prop: KProperty<*>): T =
        if (d is Boolean) p.getBoolean(k, d) as T else (p.getString(k, d as String) ?: d) as T

    operator fun setValue(r: Any?, prop: KProperty<*>, v: T) {
        p.edit().apply { if (v is Boolean) putBoolean(k, v) else putString(k, v as String) }.apply()
    }
}

class Prov(val id: String, val label: String, val url: String, val hint: String)

val PROVIDERS = listOf(
    Prov("custom", "OpenAI-compatible (Base URL sendiri)", "", "nama model dari layananmu"),
    Prov("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "format penyedia/model, mis. openai/gpt-4o-mini"),
    Prov("openai", "OpenAI", "https://api.openai.com/v1", "mis. gpt-4o-mini"),
    Prov("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "mis. gemini-2.5-flash"),
    Prov("groq", "Groq", "https://api.groq.com/openai/v1", "mis. llama-3.3-70b-versatile"),
    Prov("deepseek", "DeepSeek", "https://api.deepseek.com", "mis. deepseek-chat"),
    Prov("anthropic", "Anthropic (langsung)", "https://api.anthropic.com", "mis. claude-3-5-haiku-20241022")
)

class Cfg(private val p: SharedPreferences) {
    var provider by Pref(p, "prov", "custom")
    var customUrl by Pref(p, "url", "https://api.openai.com/v1")
    var dir by Pref(p, "dir", "/storage/emulated/0/Music")
    var confirm by Pref(p, "cf", true)
    var mode by Pref(p, "mode", "all") // "all" = semua file, "saf" = folder pilihan
    var treeUri by Pref(p, "tree", "")

    // Setiap penyedia menyimpan API key dan model-nya sendiri.
    fun keyOf(id: String) = p.getString("key_$id", "") ?: ""
    fun modelOf(id: String) = p.getString("model_$id", "") ?: ""
    fun save(id: String, key: String, model: String) {
        p.edit().putString("key_$id", key).putString("model_$id", model).apply()
    }

    // Nilai aktif sesuai penyedia yang dipilih (dipakai oleh Ai.complete).
    val anthropic: Boolean get() = provider == "anthropic"
    val apiKey: String get() = keyOf(provider)
    val model: String get() = modelOf(provider)
    val baseUrl: String get() = if (provider == "custom") customUrl else PROVIDERS.first { it.id == provider }.url
}

// ---------- Panggilan API (OpenAI-compatible atau Anthropic) ----------
object Ai {
    fun complete(cfg: Cfg, system: String, history: List<Pair<String, String>>): String {
        val msgs = JSONArray()
        if (!cfg.anthropic) msgs.put(JSONObject().put("role", "system").put("content", system))
        history.forEach { (r, t) -> msgs.put(JSONObject().put("role", r).put("content", t)) }
        val body = JSONObject().put("model", cfg.model).put("messages", msgs)
        val url = if (cfg.anthropic) {
            body.put("system", system).put("max_tokens", 8000)
            "https://api.anthropic.com/v1/messages"
        } else cfg.baseUrl.trimEnd('/') + "/chat/completions"

        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 30000
        c.readTimeout = 180000
        c.setRequestProperty("Content-Type", "application/json")
        if (cfg.anthropic) {
            c.setRequestProperty("x-api-key", cfg.apiKey)
            c.setRequestProperty("anthropic-version", "2023-06-01")
        } else c.setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
        c.outputStream.use { it.write(body.toString().toByteArray()) }

        val ok = c.responseCode in 200..299
        val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (!ok) throw RuntimeException("API ${c.responseCode}: ${text.take(300)}")
        val j = JSONObject(text)
        if (!cfg.anthropic)
            return j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        val a = j.getJSONArray("content")
        return (0 until a.length()).map { a.getJSONObject(it) }
            .filter { it.optString("type") == "text" }.joinToString("") { it.getString("text") }
    }
}

// ---------- Pencarian file, validasi data, dan penulisan tag ----------
object Engine {
    val SYSTEM = """
Kamu asisten pengedit metadata musik. Balas HANYA dengan satu objek JSON (tanpa markdown, tanpa teks lain):
{"reply":"teks singkat untuk pengguna","songs":[{"title":"","artist":"","album":"","album_artist":"","year":"","genre":"","track":"","disc":"","composer":"","comment":"","lyrics":""}]}
Aturan:
- Isi "songs" hanya jika pengguna memberi data lagu untuk diedit. Satu objek per lagu. Jika tidak ada, "songs":[].
- Salin setiap nilai PERSIS seperti yang ditulis pengguna, termasuk huruf besar/kecil. Jangan mengarang, melengkapi, memperbaiki, atau menerjemahkan data.
- Field yang tidak diberikan pengguna dikosongkan "".
- Lirik: salin utuh dan persis, termasuk baris baru dan penanda waktu [mm:ss.xx] jika ada.
- "reply" memakai bahasa yang dipakai pengguna.
""".trim()

    private const val PICK = "Pilih file yang paling cocok dengan lagu yang dicari. Balas HANYA JSON: {\"choice\": nomor atau null}. Pakai null jika tidak yakin."

    val KEYS = linkedMapOf(
        "title" to FieldKey.TITLE, "artist" to FieldKey.ARTIST, "album" to FieldKey.ALBUM,
        "album_artist" to FieldKey.ALBUM_ARTIST, "year" to FieldKey.YEAR, "genre" to FieldKey.GENRE,
        "track" to FieldKey.TRACK, "disc" to FieldKey.DISC_NO, "composer" to FieldKey.COMPOSER,
        "comment" to FieldKey.COMMENT, "lyrics" to FieldKey.LYRICS
    )
    private val EXT = setOf("mp3", "flac", "m4a", "mp4", "ogg", "wav", "wma", "aif", "aiff")

    // Satu file musik: bisa berupa File biasa (mode semua file) atau Uri dokumen (mode folder pilihan).
    class Target(val name: String, val path: String, val file: File?, val uri: Uri?)
    class Entry(val t: Target, val tokens: Set<String>, val label: String)

    private var index: List<Entry>? = null
    private var indexKey = ""
    fun reset() { index = null }
    private fun sourceKey(cfg: Cfg) = if (cfg.mode == "saf") "saf:" + cfg.treeUri else "dir:" + cfg.dir

    fun recent(h: List<Pair<String, String>>) = h.takeLast(12).dropWhile { it.first != "user" }

    private fun jsonOf(s: String): JSONObject? = try {
        JSONObject(s.substring(s.indexOf('{'), s.lastIndexOf('}') + 1))
    } catch (e: Exception) { null }

    fun parse(raw: String): Pair<String, List<Map<String, String>>> {
        val j = jsonOf(raw) ?: return raw to emptyList()
        val arr = j.optJSONArray("songs") ?: JSONArray()
        val songs = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            KEYS.keys.associateWith { k -> if (o.isNull(k)) "" else o.optString(k).trim() }
                .filterValues { it.isNotEmpty() }
        }
        return (if (j.isNull("reply")) "" else j.optString("reply")) to songs
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("\\s+"), " ").trim()

    // Penjaga: hanya nilai yang benar-benar ada di pesan pengguna yang lolos.
    fun verify(song: Map<String, String>, userText: String): Pair<Map<String, String>, List<String>> {
        val src = norm(userText)
        val dropped = mutableListOf<String>()
        val ok = song.filter { (k, v) -> (norm(v) in src).also { if (!it) dropped += k } }
        return ok to dropped
    }

    private fun tokens(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
    private fun frac(a: Set<String>, h: Set<String>) = if (a.isEmpty()) 0.0 else a.count { it in h }.toDouble() / a.size

    fun readFile(f: File): Map<String, String> = try {
        val t = AudioFileIO.read(f).tag
        KEYS.mapValues { (_, k) -> try { t?.getFirst(k) ?: "" } catch (e: Throwable) { "" } }
    } catch (e: Throwable) { emptyMap() }

    private fun copyToCache(ctx: Context, uri: Uri, name: String): File {
        val f = File.createTempFile("tag", "." + name.substringAfterLast('.', "tmp"), ctx.cacheDir)
        ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        return f
    }

    fun read(ctx: Context, t: Target): Map<String, String> {
        if (t.file != null) return readFile(t.file)
        val tmp = copyToCache(ctx, t.uri!!, t.name)
        return try { readFile(tmp) } finally { tmp.delete() }
    }

    private fun buildDir(dir: String): List<Entry> {
        val root = File(dir)
        return root.walkTopDown().filter { it.isFile && it.extension.lowercase() in EXT }.map { f ->
            val t = readFile(f)
            val title = t["title"] ?: ""
            val artist = t["artist"] ?: ""
            Entry(Target(f.name, f.path, f, null),
                tokens("${f.nameWithoutExtension} ${f.parentFile?.name} $title $artist"),
                "${f.relativeTo(root).path} | $title | $artist")
        }.toList()
    }

    // Mode folder pilihan: indeks hanya dari nama file + nama folder (membaca tag butuh menyalin tiap file).
    private fun buildTree(ctx: Context, tree: Uri): List<Entry> {
        val out = mutableListOf<Entry>()
        fun visit(docId: String, rel: String) {
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            ctx.contentResolver.query(kids, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == Document.MIME_TYPE_DIR) visit(id, "$rel$name/")
                    else if (name.substringAfterLast('.', "").lowercase() in EXT) {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        out += Entry(Target(name, rel + name, null, uri),
                            tokens("${name.substringBeforeLast('.')} $rel"), rel + name)
                    }
                }
            }
        }
        visit(DocumentsContract.getTreeDocumentId(tree), "")
        return out
    }

    suspend fun find(ctx: Context, cfg: Cfg, title: String, artist: String, status: (String) -> Unit): Target? {
        if (title.isBlank()) return null
        val key = sourceKey(cfg)
        val idx = index.takeIf { indexKey == key } ?: run {
            status("Memindai folder musik (sekali saja, bisa agak lama)...")
            withContext(Dispatchers.IO) {
                val list = if (cfg.mode == "saf") buildTree(ctx, Uri.parse(cfg.treeUri)) else buildDir(cfg.dir)
                index = list
                indexKey = key
                list
            }
        }
        val t = tokens(title)
        val a = tokens(artist)
        val ranked = idx.map { it to (0.7 * frac(t, it.tokens) + 0.3 * (if (a.isEmpty()) 1.0 else frac(a, it.tokens))) }
            .filter { it.second >= 0.4 }.sortedByDescending { it.second }.take(5)
        if (ranked.isEmpty()) return null
        val best = ranked[0].second
        if (best >= 0.85 && (ranked.size == 1 || ranked[1].second <= best - 0.25)) return ranked[0].first.t

        // Ambigu: minta AI memilih dari kandidat saja (tanpa mengirim lirik).
        val q = "Cari: judul=\"$title\", artis=\"$artist\"\n" +
            ranked.mapIndexed { i, r -> "${i + 1}. ${r.first.label}" }.joinToString("\n")
        return try {
            val raw = withContext(Dispatchers.IO) { Ai.complete(cfg, PICK, listOf("user" to q)) }
            val n = jsonOf(raw)?.opt("choice") as? Int
            n?.let { ranked.getOrNull(it - 1)?.first?.t }
        } catch (e: Throwable) { null }
    }

    private fun tagFile(f: File, fields: Map<String, String>): List<String> {
        TagOptionSingleton.getInstance().setAndroid(true)
        val af = AudioFileIO.read(f)
        val tag = af.tagOrCreateAndSetDefault
        val bad = mutableListOf<String>()
        fields.forEach { (k, v) -> try { tag.setField(KEYS.getValue(k), v) } catch (e: Throwable) { bad += k } }
        af.commit()
        return bad
    }

    fun write(ctx: Context, t: Target, fields: Map<String, String>): String = try {
        var bad = emptyList<String>()
        if (t.file != null) {
            bad = tagFile(t.file, fields)
            MediaScannerConnection.scanFile(ctx, arrayOf(t.file.path), null, null)
        } else {
            // Mode folder pilihan: salin ke cache, edit, tulis balik. Cadangan dipakai untuk memulihkan jika gagal.
            val uri = t.uri!!
            val work = copyToCache(ctx, uri, t.name)
            val backup = File(work.path + ".bak")
            try {
                work.copyTo(backup, true)
                bad = tagFile(work, fields)
                try {
                    ctx.contentResolver.openOutputStream(uri, "wt")!!.use { o -> work.inputStream().use { it.copyTo(o) } }
                } catch (e: Throwable) {
                    try {
                        ctx.contentResolver.openOutputStream(uri, "wt")!!.use { o -> backup.inputStream().use { it.copyTo(o) } }
                    } catch (e2: Throwable) { }
                    throw e
                }
            } finally { work.delete(); backup.delete() }
        }
        "✓ ${t.name}" + if (bad.isEmpty()) "" else " (gagal di field: ${bad.joinToString()})"
    } catch (e: Throwable) { "✗ ${t.name}: ${e.message}" }

    private fun short(s: String?): String {
        val x = (s ?: "").replace("\n", " ")
        return if (x.isEmpty()) "(kosong)" else if (x.length > 40) x.take(40) + "…" else x
    }

    fun describe(p: Plan) = p.t.path + "\n" +
        p.after.entries.joinToString("\n") { (k, v) -> "• $k: ${short(p.before[k])} → ${short(v)}" }
}
