package com.example.alarmpintar

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

const val EXTRA_ID = "alarm_id"
const val TEST_ID = 0 // id khusus untuk tombol "Tes sekarang"

enum class StepType { MATH, QUESTION, PASSWORD, AI }
enum class Difficulty { EASY, MEDIUM, HARD }

data class Step(
    val type: StepType = StepType.MATH,
    val difficulty: Difficulty = Difficulty.EASY,
    val question: String = "",
    val answer: String = ""
)

data class Alarm(
    val id: Int,
    val hour: Int = 7,
    val minute: Int = 0,
    val label: String = "",
    val days: Set<Int> = emptySet(), // Calendar.SUNDAY(1)..SATURDAY(7); kosong = sekali
    val enabled: Boolean = true,
    val soundUri: String? = null,
    val vibrate: Boolean = true,
    val volume: Int = 100,
    val boostDb: Int = 12, // penguat suara 0..12 dB
    val autoStopMinutes: Int = 5,
    val shuffleOnWrong: Boolean = false, // true = soal matematika diacak ulang saat salah
    val steps: List<Step> = emptyList()
)

fun newAlarmId(): Int = (System.currentTimeMillis() % 1_000_000_000L).toInt() + 1

// ---------- JSON ----------
private fun Step.toJson() = JSONObject()
    .put("type", type.name).put("diff", difficulty.name)
    .put("q", question).put("a", answer)

private fun JSONObject.toStep() = Step(
    StepType.valueOf(getString("type")),
    Difficulty.valueOf(getString("diff")),
    optString("q"), optString("a")
)

private fun Alarm.toJson() = JSONObject().apply {
    put("id", id); put("hour", hour); put("minute", minute); put("label", label)
    put("days", JSONArray(days.toList())); put("enabled", enabled)
    put("sound", soundUri ?: JSONObject.NULL)
    put("vibrate", vibrate); put("volume", volume); put("auto", autoStopMinutes); put("shuffle", shuffleOnWrong); put("boost", boostDb)
    put("steps", JSONArray(steps.map { it.toJson() }))
}

private fun JSONObject.toAlarm(): Alarm {
    val d = getJSONArray("days")
    val s = getJSONArray("steps")
    return Alarm(
        id = getInt("id"), hour = getInt("hour"), minute = getInt("minute"),
        label = optString("label"),
        days = (0 until d.length()).map { d.getInt(it) }.toSet(),
        enabled = getBoolean("enabled"),
        soundUri = if (isNull("sound")) null else getString("sound"),
        vibrate = getBoolean("vibrate"), volume = getInt("volume"),
        autoStopMinutes = getInt("auto"),
        shuffleOnWrong = optBoolean("shuffle", false),
        boostDb = optInt("boost", 12),
        steps = (0 until s.length()).map { s.getJSONObject(it).toStep() }
    )
}

// ---------- Penyimpanan ----------
object AlarmStore {
    private const val PREFS = "alarms"
    private const val KEY = "list"
    private const val KEY_TEST = "test"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): List<Alarm> {
        val raw = prefs(ctx).getString(KEY, null) ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { a.getJSONObject(it).toAlarm() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveAll(ctx: Context, list: List<Alarm>) {
        prefs(ctx).edit().putString(KEY, JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    fun get(ctx: Context, id: Int): Alarm? {
        if (id == TEST_ID) {
            val raw = prefs(ctx).getString(KEY_TEST, null) ?: return null
            return try { JSONObject(raw).toAlarm() } catch (e: Exception) { null }
        }
        return load(ctx).firstOrNull { it.id == id }
    }

    fun saveTest(ctx: Context, a: Alarm) {
        prefs(ctx).edit().putString(KEY_TEST, a.copy(id = TEST_ID).toJson().toString()).apply()
    }

    fun upsert(ctx: Context, alarm: Alarm) {
        val l = load(ctx).toMutableList()
        val i = l.indexOfFirst { it.id == alarm.id }
        if (i >= 0) l[i] = alarm else l.add(alarm)
        saveAll(ctx, l)
    }

    fun delete(ctx: Context, id: Int) = saveAll(ctx, load(ctx).filter { it.id != id })
}

// ---------- Generator soal matematika ----------
class MathProblem(val text: String, val answer: Int)

object MathGen {
    fun generate(d: Difficulty): MathProblem = when (d) {
        Difficulty.EASY -> {
            val a = Random.nextInt(2, 16); val b = Random.nextInt(2, 16)
            MathProblem("$a + $b", a + b)
        }
        Difficulty.MEDIUM -> if (Random.nextBoolean()) {
            val a = Random.nextInt(2, 13); val b = Random.nextInt(2, 13)
            MathProblem("$a × $b", a * b)
        } else {
            val b = Random.nextInt(2, 10); val r = Random.nextInt(2, 13)
            MathProblem("${b * r} ÷ $b", r)
        }
        Difficulty.HARD -> when (Random.nextInt(3)) {
            0 -> {
                val b = Random.nextInt(6, 20); val r = Random.nextInt(6, 26)
                MathProblem("${b * r} ÷ $b", r)
            }
            1 -> {
                val a = Random.nextInt(12, 30); val b = Random.nextInt(6, 20)
                MathProblem("$a × $b", a * b)
            }
            else -> {
                val a = Random.nextInt(100, 1000); val b = Random.nextInt(100, 1000)
                MathProblem("$a + $b", a + b)
            }
        }
    }
}
