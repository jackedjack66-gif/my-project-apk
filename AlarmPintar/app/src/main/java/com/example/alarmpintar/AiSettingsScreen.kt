@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.example.alarmpintar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val old = remember { AiSettingsStore.load(ctx) }
    var url by remember { mutableStateOf(old.url) }
    var key by remember { mutableStateOf(old.apiKey) }
    var model by remember { mutableStateOf(old.model) }
    var topics by remember { mutableStateOf(old.topics) }
    var custom by remember { mutableStateOf(old.customTopic) }
    var material by remember { mutableStateOf(old.material) }
    var batch by remember { mutableIntStateOf(old.batchSize) }
    var savedSig by remember { mutableStateOf(old.signature) }
    var count by remember { mutableIntStateOf(QuestionBank.count(ctx)) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun current() = AiSettings(url.trim(), key.trim(), model.trim(), topics, custom.trim(), material.trim(), batch)

    fun refill() {
        busy = true
        status = "Mengambil soal…"
        scope.launch {
            val r = withContext(Dispatchers.IO) { AiClient.refill(ctx) }
            busy = false
            count = QuestionBank.count(ctx)
            status = r.fold({ "Berhasil menambah $it soal." }, { "Gagal: ${it.message}" })
        }
    }

    fun save(forceRefill: Boolean) {
        val n = current()
        val changed = n.signature != savedSig
        AiSettingsStore.save(ctx, n)
        savedSig = n.signature
        if (changed) { QuestionBank.clear(ctx); count = 0 }
        if (n.configured && (changed || forceRefill || count < 10)) refill()
        else status = if (n.configured) "Tersimpan." else "Tersimpan, tapi URL dan model belum diisi."
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Pengaturan AI") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, "Tutup") } }
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Koneksi API (format OpenAI / chat completions)", fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = { url = "https://openrouter.ai/api/v1/chat/completions" },
                    label = { Text("OpenRouter") }
                )
                AssistChip(
                    onClick = { url = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions" },
                    label = { Text("Gemini") }
                )
            }
            OutlinedTextField(
                value = url, onValueChange = { url = it }, singleLine = true,
                label = { Text("URL endpoint") }, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = key, onValueChange = { key = it }, singleLine = true,
                label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = model, onValueChange = { model = it }, singleLine = true,
                label = { Text("Nama model") },
                supportingText = { Text("Isi sesuai penyedia, mis. gemini-2.5-flash atau openai/gpt-4o-mini") },
                modifier = Modifier.fillMaxWidth()
            )

            Text("Topik soal (boleh pilih lebih dari satu)", fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AI_TOPICS.forEach { t ->
                    FilterChip(
                        selected = t in topics,
                        onClick = { topics = if (t in topics) topics - t else topics + t },
                        label = { Text(t) }
                    )
                }
            }
            OutlinedTextField(
                value = custom, onValueChange = { custom = it }, singleLine = true,
                label = { Text("Topik tulis sendiri (opsional)") },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = material, onValueChange = { material = it },
                label = { Text("Bahan sendiri (opsional)") },
                supportingText = { Text("Jika diisi, soal dibuat hanya dari bahan ini dan topik di atas diabaikan.") },
                minLines = 4, maxLines = 10, modifier = Modifier.fillMaxWidth()
            )

            Text("Jumlah soal per pengambilan", fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(20, 30, 50).forEach { n ->
                    FilterChip(selected = batch == n, onClick = { batch = n }, label = { Text("$n soal") })
                }
            }

            Text("Simpanan saat ini: $count soal", fontWeight = FontWeight.Bold)
            if (status.isNotBlank()) Text(status)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = { save(false) }) { Text("Simpan") }
                OutlinedButton(enabled = !busy, onClick = { save(true) }) { Text("Isi ulang") }
                TextButton(enabled = !busy, onClick = { QuestionBank.clear(ctx); count = 0; status = "Simpanan dikosongkan." }) {
                    Text("Kosongkan")
                }
            }
            Text("Jika topik atau bahan diubah, simpanan lama otomatis dikosongkan dan diisi ulang.")
        }
    }
}
