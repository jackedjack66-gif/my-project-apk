package com.nexchat.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject
import java.io.File

/** Menyimpan pengaturan (termasuk API key) terenkripsi. */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences = try {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "nex_secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        context.getSharedPreferences("nex_plain", Context.MODE_PRIVATE)
    }

    fun load(): AppSettings = try {
        prefs.getString("settings", null)?.let { settingsFromJson(JSONObject(it)) } ?: AppSettings()
    } catch (e: Exception) {
        AppSettings()
    }

    fun save(s: AppSettings) {
        prefs.edit().putString("settings", s.toJson().toString()).apply()
    }
}

/** Menyimpan riwayat chat sebagai file JSON di penyimpanan internal app. */
class ChatStore(context: Context) {
    private val dir = File(context.filesDir, "chats").apply { mkdirs() }
    val attachDir = File(context.filesDir, "attachments").apply { mkdirs() }

    fun list(): List<ConvSummary> =
        dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            try {
                val o = JSONObject(f.readText())
                ConvSummary(o.getString("id"), o.optString("title"), o.optLong("updatedAt"))
            } catch (e: Exception) {
                null
            }
        }.sortedByDescending { it.updatedAt }

    fun load(id: String): Conversation? = try {
        conversationFromJson(JSONObject(File(dir, "$id.json").readText()))
    } catch (e: Exception) {
        null
    }

    fun save(c: Conversation) {
        if (c.messages.isEmpty()) return
        File(dir, "${c.id}.json").writeText(c.toJson().toString())
    }

    fun delete(id: String) {
        load(id)?.messages?.flatMap { it.attachments }?.forEach { File(it.path).delete() }
        File(dir, "$id.json").delete()
    }
}
