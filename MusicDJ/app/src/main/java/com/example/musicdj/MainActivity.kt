package com.example.musicdj

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

private val DarkColors = darkColorScheme(
    primary = Color(0xFFD9B36C), onPrimary = Color(0xFF1A1405),
    background = Color(0xFF0C0C10), onBackground = Color(0xFFECE8DF),
    surface = Color(0xFF14141A), onSurface = Color(0xFFECE8DF),
    surfaceVariant = Color(0xFF1C1C24), onSurfaceVariant = Color(0xFFA9A6B0),
    primaryContainer = Color(0xFF2A2417), onPrimaryContainer = Color(0xFFF2D9A0),
    outline = Color(0xFF3A3A46)
)

class MainActivity : ComponentActivity() {
    private var tick by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); tick++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cfg = Cfg(getSharedPreferences("cfg", MODE_PRIVATE))
        setContent {
            MaterialTheme(colorScheme = DarkColors) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { App(cfg, tick) }
            }
        }
    }
}

fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
fun Glyph(kind: String, color: Color, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) {
        val w = size.toPx(); val h = size.toPx()
        fun bar(x: Float) = drawRect(color, Offset(x, h * 0.15f), Size(w * 0.14f, h * 0.7f))
        when (kind) {
            "play" -> drawPath(Path().apply {
                moveTo(w * 0.28f, h * 0.12f); lineTo(w * 0.88f, h * 0.5f); lineTo(w * 0.28f, h * 0.88f); close()
            }, color)
            "pause" -> { bar(w * 0.24f); bar(w * 0.62f) }
            "next" -> {
                drawPath(Path().apply {
                    moveTo(w * 0.12f, h * 0.15f); lineTo(w * 0.68f, h * 0.5f); lineTo(w * 0.12f, h * 0.85f); close()
                }, color)
                bar(w * 0.74f)
            }
            else -> {
                drawPath(Path().apply {
                    moveTo(w * 0.88f, h * 0.15f); lineTo(w * 0.32f, h * 0.5f); lineTo(w * 0.88f, h * 0.85f); close()
                }, color)
                bar(w * 0.12f)
            }
        }
    }
}

@Composable
fun App(cfg: Cfg, tick: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf("main") }
    var songs by remember { mutableStateOf(emptyList<Song>()) }
    var shown by remember { mutableStateOf(emptyList<Song>()) }
    var djMode by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var djBusy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var playing by remember { mutableStateOf(false) }
    var cur by remember { mutableStateOf<MediaItem?>(null) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    val hasAll = remember(tick) { Environment.isExternalStorageManager() }

    fun rescan() {
        if (scanning) return
        scanning = true
        note = "Memindai lagu..."
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { Library.scan(ctx, cfg) }
                songs = list; shown = list; djMode = false
                note = when {
                    cfg.mode == "saf" && cfg.treeUri.isBlank() -> "Buka Setelan lalu pilih folder musik."
                    list.isEmpty() -> "Tidak ada file MP3 ditemukan."
                    else -> ""
                }
            } catch (e: Throwable) { note = "Gagal memindai: ${e.message}" }
            finally { scanning = false }
        }
    }

    fun playList(list: List<Song>, index: Int) {
        val c = controller ?: run { note = "Pemutar belum siap."; return }
        c.setMediaItems(list.map { it.item() }, index, 0L)
        c.prepare()
        c.play()
    }

    fun runDj() {
        val q = prompt.trim()
        if (q.isEmpty() || djBusy) return
        if (songs.isEmpty()) { note = "Belum ada lagu untuk dipilih."; return }
        if (!cfg.ready()) { note = "Isi API key di Setelan dulu."; return }
        djBusy = true
        note = "AI DJ bekerja..."
        scope.launch {
            try {
                val picked = Dj.pick(cfg, q, songs, cfg.maxN()) { note = it }
                if (picked.isEmpty()) { note = "AI tidak menemukan lagu yang cocok."; return@launch }
                shown = picked; djMode = true
                playList(picked, 0)
                note = "Playlist AI DJ: ${picked.size} lagu masuk antrean."
            } catch (e: Throwable) { note = "Error: ${e.message}" }
            finally { djBusy = false }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { rescan() }
    LaunchedEffect(Unit) {
        permLauncher.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        )
    }
    LaunchedEffect(hasAll) { if (hasAll && cfg.mode == "all") rescan() }

    DisposableEffect(Unit) {
        val f = MediaController.Builder(ctx, SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))).buildAsync()
        f.addListener({ controller = try { f.get() } catch (e: Exception) { null } }, ContextCompat.getMainExecutor(ctx))
        onDispose { MediaController.releaseFuture(f) }
    }
    DisposableEffect(controller) {
        val c = controller
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { cur = mediaItem }
        }
        c?.addListener(l)
        playing = c?.isPlaying == true
        cur = c?.currentMediaItem
        onDispose { c?.removeListener(l) }
    }
    LaunchedEffect(controller) {
        while (true) {
            controller?.let { pos = it.currentPosition.coerceAtLeast(0L); dur = it.duration.coerceAtLeast(0L) }
            delay(500)
        }
    }

    if (page == "settings") {
        SettingsPage(cfg, onBack = { page = "main" }, onSaved = { page = "main"; rescan() })
        return
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Music DJ", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
                TextButton({ page = "settings" }) { Text("Setelan") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    prompt, { prompt = it }, Modifier.weight(1f),
                    placeholder = { Text("mis. buatkan playlist semangat") }, singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                Button({ runDj() }, enabled = !djBusy && !scanning) { Text("AI DJ") }
            }
            if (note.isNotBlank()) Text(note, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (cfg.mode != "saf" && !hasAll) {
                Button({
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                }, Modifier.padding(top = 6.dp)) { Text("Beri izin akses semua file") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (djMode) "Playlist AI DJ • ${shown.size}" else "Semua lagu • ${shown.size}",
                    Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (djMode) TextButton({ shown = songs; djMode = false }) { Text("Semua lagu") }
                TextButton({ rescan() }) { Text("Pindai ulang") }
            }
            if (scanning || djBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(shown, key = { _, s -> s.key }) { i, s ->
                    val isCur = s.key == cur?.mediaId
                    Row(
                        Modifier.fillMaxWidth().clickable { playList(shown, i) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                s.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCur) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground
                            )
                            if (s.artist.isNotBlank()) Text(
                                s.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (s.durationMs > 0) Text(fmt(s.durationMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        PlayerBar(
            cur?.mediaMetadata?.title?.toString() ?: "", cur?.mediaMetadata?.artist?.toString() ?: "",
            playing, pos, dur,
            onSeek = { controller?.seekTo(it) },
            onPrev = { controller?.seekToPrevious() },
            onToggle = {
                val c = controller
                if (c != null) {
                    if (c.mediaItemCount == 0) { if (shown.isNotEmpty()) playList(shown, 0) }
                    else if (c.isPlaying) c.pause() else c.play()
                }
            },
            onNext = { controller?.seekToNext() }
        )
    }
}

@Composable
fun PlayerBar(
    title: String, artist: String, playing: Boolean, pos: Long, dur: Long,
    onSeek: (Long) -> Unit, onPrev: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val gold = MaterialTheme.colorScheme.primary
    val light = MaterialTheme.colorScheme.onBackground
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
            Text(title.ifBlank { "Belum ada lagu diputar" }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = drag ?: pos.toFloat(),
                onValueChange = { drag = it },
                onValueChangeFinished = { drag?.let { onSeek(it.toLong()) }; drag = null },
                valueRange = 0f..max(dur.toFloat(), 1f)
            )
            Row {
                Text(fmt((drag ?: pos.toFloat()).toLong()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text(fmt(dur), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
                IconButton(onPrev, Modifier.size(56.dp)) { Glyph("prev", light, 28.dp) }
                Spacer(Modifier.width(16.dp))
                IconButton(onToggle, Modifier.size(68.dp)) { Glyph(if (playing) "pause" else "play", gold, 44.dp) }
                Spacer(Modifier.width(16.dp))
                IconButton(onNext, Modifier.size(56.dp)) { Glyph("next", light, 28.dp) }
            }
        }
    }
}

@Composable
fun Field(label: String, value: String, secret: Boolean = false, number: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text)
    )
}

@Composable
fun SettingsPage(cfg: Cfg, onBack: () -> Unit, onSaved: () -> Unit) {
    val ctx = LocalContext.current
    var provider by remember { mutableStateOf(cfg.provider) }
    var menu by remember { mutableStateOf(false) }
    val keys = remember { mutableStateMapOf<String, String>().apply { PROVIDERS.forEach { put(it.id, cfg.keyOf(it.id)) } } }
    val models = remember { mutableStateMapOf<String, String>().apply { PROVIDERS.forEach { put(it.id, cfg.modelOf(it.id)) } } }
    var url by remember { mutableStateOf(cfg.customUrl) }
    var maxS by remember { mutableStateOf(cfg.maxSongs) }
    var mode by remember { mutableStateOf(cfg.mode) }
    var dir by remember { mutableStateOf(cfg.dir) }
    var tree by remember { mutableStateOf(cfg.treeUri) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            ctx.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            tree = uri.toString()
        }
    }
    val pv = PROVIDERS.first { it.id == provider }
    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Setelan", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)

        Text("Penyedia AI DJ")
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
        Field("Maks lagu dipilih AI DJ (1–1000)", maxS, number = true) { maxS = it }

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
            cfg.maxSongs = maxS.trim(); cfg.mode = mode; cfg.dir = dir.trim(); cfg.treeUri = tree
            onSaved()
        }, Modifier.padding(top = 8.dp)) { Text("Simpan & pindai ulang") }
        TextButton(onBack) { Text("Kembali") }
    }
}
