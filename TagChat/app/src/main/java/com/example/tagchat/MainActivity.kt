package com.example.tagchat

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class Msg(val mine: Boolean, val text: String)
class Plan(val t: Engine.Target, val before: Map<String, String>, val after: Map<String, String>)

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); tick++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cfg = Cfg(getSharedPreferences("cfg", MODE_PRIVATE))
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { App(cfg, tick) } } }
    }
}

@Composable
fun App(cfg: Cfg, tick: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf("chat") }
    var confirm by remember { mutableStateOf(cfg.confirm) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<List<Plan>?>(null) }
    val msgs = remember { mutableStateListOf<Msg>() }
    val history = remember { mutableListOf<Pair<String, String>>() }
    val listState = rememberLazyListState()
    val hasAccess = remember(tick) { Environment.isExternalStorageManager() }

    fun say(t: String) { msgs += Msg(false, t) }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || busy) return
        if (cfg.apiKey.isBlank() || cfg.model.isBlank()) { say("Isi API key dan model di Setelan dulu."); return }
        input = ""
        msgs += Msg(true, text)
        busy = true
        scope.launch {
            try {
                history += "user" to text
                val recent = Engine.recent(history)
                val raw = withContext(Dispatchers.IO) { Ai.complete(cfg, Engine.SYSTEM, recent) }
                history += "assistant" to raw
                val (reply, songs) = Engine.parse(raw)
                if (reply.isNotBlank()) say(reply)
                if (songs.isEmpty()) return@launch
                if (cfg.mode == "saf") {
                    if (cfg.treeUri.isBlank()) { say("Pilih folder musik dulu di Setelan."); return@launch }
                } else if (!Environment.isExternalStorageManager()) { say("Beri izin akses semua file dulu."); return@launch }

                val userText = history.filter { it.first == "user" }.joinToString("\n") { it.second }
                val plans = mutableListOf<Plan>()
                for (song in songs) {
                    val (fields, dropped) = Engine.verify(song, userText)
                    if (dropped.isNotEmpty()) say("Field ${dropped.joinToString()} dibuang karena tidak persis ada di pesanmu.")
                    val label = fields["title"] ?: "(tanpa judul)"
                    val t = Engine.find(ctx, cfg, fields["title"] ?: "", fields["artist"] ?: "") { say(it) }
                    if (t == null) { say("Tidak ketemu file untuk \"$label\"."); continue }
                    plans += Plan(t, withContext(Dispatchers.IO) { Engine.read(ctx, t) }, fields)
                }
                if (plans.isEmpty()) return@launch
                if (confirm) pending = plans
                else say(withContext(Dispatchers.IO) { plans.joinToString("\n") { Engine.write(ctx, it.t, it.after) } })
            } catch (e: Throwable) {
                if (history.lastOrNull()?.first == "user") history.removeAt(history.lastIndex)
                say("Error: ${e.message}")
            } finally { busy = false }
        }
    }

    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) listState.animateScrollToItem(msgs.size - 1) }

    if (page == "settings") { SettingsPage(cfg) { page = "chat" }; return }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tag Chat", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Text("Konfirmasi ")
            Switch(confirm, { confirm = it; cfg.confirm = it })
            TextButton({ page = "settings" }) { Text("Setelan") }
        }
        if (cfg.mode != "saf" && !hasAccess) {
            Button({
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }) { Text("Beri izin akses semua file") }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(msgs) { m ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (m.mine) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    ),
                    modifier = Modifier.fillMaxWidth()
                        .padding(start = if (m.mine) 40.dp else 0.dp, end = if (m.mine) 0.dp else 40.dp)
                ) { Text(m.text, Modifier.padding(10.dp)) }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                input, { input = it }, Modifier.weight(1f),
                placeholder = { Text("Kirim data lagu...") }, maxLines = 6
            )
            Spacer(Modifier.width(8.dp))
            Button({ send() }, enabled = !busy) { Text("Kirim") }
        }
    }

    pending?.let { plans ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Terapkan perubahan?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    plans.forEach { Text(Engine.describe(it), Modifier.padding(bottom = 12.dp)) }
                }
            },
            confirmButton = {
                TextButton({
                    pending = null
                    scope.launch {
                        say(withContext(Dispatchers.IO) { plans.joinToString("\n") { Engine.write(ctx, it.t, it.after) } })
                    }
                }) { Text("Terapkan") }
            },
            dismissButton = { TextButton({ pending = null; say("Dibatalkan.") }) { Text("Batal") } }
        )
    }
}

@Composable
fun Field(label: String, value: String, secret: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None
    )
}

@Composable
fun SettingsPage(cfg: Cfg, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var provider by remember { mutableStateOf(cfg.provider) }
    var menu by remember { mutableStateOf(false) }
    val keys = remember { mutableStateMapOf<String, String>().apply { PROVIDERS.forEach { put(it.id, cfg.keyOf(it.id)) } } }
    val models = remember { mutableStateMapOf<String, String>().apply { PROVIDERS.forEach { put(it.id, cfg.modelOf(it.id)) } } }
    var url by remember { mutableStateOf(cfg.customUrl) }
    var mode by remember { mutableStateOf(cfg.mode) }
    var dir by remember { mutableStateOf(cfg.dir) }
    var tree by remember { mutableStateOf(cfg.treeUri) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            ctx.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            tree = uri.toString()
        }
    }
    val pv = PROVIDERS.first { it.id == provider }
    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Setelan", style = MaterialTheme.typography.titleLarge)

        Text("Penyedia AI")
        Box {
            OutlinedButton({ menu = true }) { Text(pv.label + "  ▾") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                PROVIDERS.forEach { pr ->
                    DropdownMenuItem(text = { Text(pr.label) }, onClick = { provider = pr.id; menu = false })
                }
            }
        }
        if (provider == "custom") Field("Base URL", url) { url = it }
        else Text("Base URL: ${pv.url}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Field("API key", keys[provider] ?: "", secret = true) { keys[provider] = it }
        Field("Model (${pv.hint})", models[provider] ?: "") { models[provider] = it }

        Text("Akses folder musik", Modifier.padding(top = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(mode == "all", { mode = "all" })
            Text("Semua file (isi path folder)")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(mode == "saf", { mode = "saf" })
            Text("Folder pilihan (pemilih folder Android)")
        }
        if (mode == "saf") {
            Text(
                if (tree.isBlank()) "Belum ada folder dipilih" else Uri.decode(tree.substringAfterLast("/tree/")),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button({ picker.launch(null) }) { Text("Pilih folder") }
        } else Field("Folder musik", dir) { dir = it }

        Button({
            cfg.provider = provider
            cfg.customUrl = url.trim()
            PROVIDERS.forEach { cfg.save(it.id, (keys[it.id] ?: "").trim(), (models[it.id] ?: "").trim()) }
            cfg.mode = mode; cfg.dir = dir.trim(); cfg.treeUri = tree
            Engine.reset()
            onBack()
        }, Modifier.padding(top = 8.dp)) { Text("Simpan & pindai ulang") }
        TextButton(onBack) { Text("Kembali") }
    }
}
