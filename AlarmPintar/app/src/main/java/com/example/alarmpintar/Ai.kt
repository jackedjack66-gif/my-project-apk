package com.example.alarmpintar

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.random.Random

val AI_TOPICS = listOf(
    "Geografi", "Sains", "Sejarah", "Bahasa Inggris",
    "Logika", "Pengetahuan umum Indonesia", "Matematika cerdas"
)

data class AiSettings(
    val url: String = "",
    val apiKey: String = "",
    val model: String = "",
    val topics: Set<String> = emptySet(),
    val customTopic: String = "",
    val material: String = "",
    val batchSize: Int = 20
) {
    val configured get() = url.isNotBlank() && model.isNotBlank()
    val signature get() = topics.sorted().joinToString(",") + "|" + customTopic.trim() + "|" + material.trim()
}

object AiSettingsStore {
    private fun p(ctx: Context) = ctx.getSharedPreferences("ai_settings", Context.MODE_PRIVATE)

    fun load(ctx: Context): AiSettings {
        val p = p(ctx)
        return AiSettings(
            url = p.getString("url", "") ?: "",
            apiKey = p.getString("key", "") ?: "",
            model = p.getString("model", "") ?: "",
            topics = p.getStringSet("topics", emptySet())?.toSet() ?: emptySet(),
            customTopic = p.getString("custom", "") ?: "",
            material = p.getString("material", "") ?: "",
            batchSize = p.getInt("batch", 20)
        )
    }

    fun save(ctx: Context, s: AiSettings) {
        p(ctx).edit()
            .putString("url", s.url).putString("key", s.apiKey).putString("model", s.model)
            .putStringSet("topics", s.topics).putString("custom", s.customTopic)
            .putString("material", s.material).putInt("batch", s.batchSize)
            .apply()
    }
}

data class AiQuestion(val question: String, val options: List<String>, val correct: Int)

/** Simpanan soal AI di HP. Soal yang diambil langsung dihapus dari simpanan. */
object QuestionBank {
    private fun p(ctx: Context) = ctx.getSharedPreferences("ai_bank", Context.MODE_PRIVATE)

    @Synchronized
    fun load(ctx: Context): MutableList<AiQuestion> {
        val raw = p(ctx).getString("q", null) ?: return mutableListOf()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                val opts = o.getJSONArray("o")
                AiQuestion(o.getString("q"), (0 until opts.length()).map { i -> opts.getString(i) }, o.getInt("a"))
            }.toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun save(ctx: Context, list: List<AiQuestion>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("q", it.question).put("o", JSONArray(it.options)).put("a", it.correct))
        }
        p(ctx).edit().putString("q", arr.toString()).apply()
    }

    fun count(ctx: Context) = load(ctx).size

    @Synchronized
    fun pop(ctx: Context): AiQuestion? {
        val l = load(ctx)
        if (l.isEmpty()) return null
        val q = l.removeAt(Random.nextInt(l.size))
        save(ctx, l)
        addRecent(ctx, q.question)
        return q
    }

    @Synchronized
    fun addAll(ctx: Context, qs: List<AiQuestion>) {
        val l = load(ctx); l.addAll(qs); save(ctx, l)
    }

    @Synchronized
    fun clear(ctx: Context) {
        save(ctx, emptyList())
        p(ctx).edit().remove("recent").apply()
    }

    @Synchronized
    fun recent(ctx: Context): List<String> {
        val raw = p(ctx).getString("recent", null) ?: return emptyList()
        return try {
            val a = JSONArray(raw); (0 until a.length()).map { a.getString(it) }
        } catch (e: Exception) { emptyList() }
    }

    private fun addRecent(ctx: Context, q: String) {
        val l = (recent(ctx) + q).takeLast(40)
        p(ctx).edit().putString("recent", JSONArray(l).toString()).apply()
    }
}

object AiClient {
    private const val LOW = 10
    private val busy = AtomicBoolean(false)

    private const val SYSTEM =
        "Kamu pembuat soal kuis pilihan ganda. Balas HANYA dengan JSON array yang valid, " +
        "tanpa teks lain, tanpa penjelasan, dan tanpa markdown."

    /** Dipanggil saat app dibuka dan saat alarm bunyi; jalan di background thread. */
    fun refillIfLow(ctx: Context) {
        val app = ctx.applicationContext
        val s = AiSettingsStore.load(app)
        if (!s.configured || QuestionBank.count(app) >= LOW) return
        if (AlarmStore.load(app).none { a -> a.steps.any { it.type == StepType.AI } }) return
        thread { refill(app) }
    }

    /** Blocking: panggil dari background thread. Mengembalikan jumlah soal yang ditambahkan. */
    fun refill(ctx: Context): Result<Int> {
        if (!busy.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("Sedang mengisi, coba lagi sebentar"))
        }
        try {
            return runCatching {
                val s = AiSettingsStore.load(ctx)
                check(s.configured) { "URL dan model belum diisi" }
                val body = JSONObject()
                    .put("model", s.model)
                    .put("temperature", 0.9)
                    .put(
                        "messages", JSONArray()
                            .put(JSONObject().put("role", "system").put("content", SYSTEM))
                            .put(JSONObject().put("role", "user").put("content", buildPrompt(ctx, s)))
                    )
                val conn = (URL(s.url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 120_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    if (s.apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer ${s.apiKey}")
                }
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() } ?: ""
                check(code in 200..299) { "HTTP $code: ${text.take(200)}" }

                val content = JSONObject(text).getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content")
                val qs = parse(content)
                check(qs.isNotEmpty()) { "AI tidak mengembalikan soal yang valid" }
                QuestionBank.addAll(ctx, qs)
                qs.size
            }
        } finally {
            busy.set(false)
        }
    }

    private fun buildPrompt(ctx: Context, s: AiSettings): String {
        val avoid = (QuestionBank.load(ctx).map { it.question } + QuestionBank.recent(ctx))
            .takeLast(60).joinToString("\n") { "- " + it.take(80) }
        val source = if (s.material.isNotBlank()) {
            "Buat soal HANYA berdasarkan bahan berikut, jangan memakai pengetahuan di luar bahan:\n<<<\n" +
                s.material.take(6000) + "\n>>>"
        } else {
            val t = s.topics.toList() + listOfNotNull(s.customTopic.trim().ifBlank { null })
            "Topik: " + (if (t.isEmpty()) "pengetahuan umum campur" else t.joinToString(", ")) +
                ". Bagi soal secara merata di antara topik."
        }
        return buildString {
            append("Buat ${s.batchSize} soal pilihan ganda dalam Bahasa Indonesia ")
            append("(kecuali topik meminta bahasa lain).\n")
            append(source).append("\n\nAturan:\n")
            append("- Tiap soal punya tepat 4 pilihan dan tepat 1 jawaban benar yang pasti.\n")
            append("- Hanya fakta yang tidak berubah seiring waktu. JANGAN buat soal tentang jabatan atau ")
            append("pemimpin saat ini, berita terbaru, harga, rekor, atau versi teknologi terbaru.\n")
            append("- Soal jelas, tidak ambigu, pilihan tidak tumpang tindih. Tingkat mudah sampai sedang.\n")
            if (avoid.isNotBlank()) append("- Jangan ulangi atau mirip dengan soal ini:\n").append(avoid).append("\n")
            append("\nFormat balasan (JSON array saja, answer = indeks 0-3 jawaban benar):\n")
            append("""[{"q":"pertanyaan","options":["A","B","C","D"],"answer":0}]""")
        }
    }

    private fun parse(text: String): List<AiQuestion> {
        val cleaned = text.replace("```json", "").replace("```", "")
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val arr = JSONArray(cleaned.substring(start, end + 1))
        val out = mutableListOf<AiQuestion>()
        for (i in 0 until arr.length()) {
            try {
                val o = arr.getJSONObject(i)
                val q = o.getString("q").trim()
                val opts = o.getJSONArray("options")
                val list = (0 until opts.length()).map { opts.get(it).toString().trim() }
                val ans = o.getInt("answer")
                if (q.isBlank() || list.size != 4 || ans !in 0..3 ||
                    list.any { it.isBlank() } || list.toSet().size != 4
                ) continue
                val correctText = list[ans]
                val shuffled = list.shuffled()
                out.add(AiQuestion(q, shuffled, shuffled.indexOf(correctText)))
            } catch (e: Exception) { }
        }
        return out
    }
}
