@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.example.alarmpintar

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Bundle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.Calendar

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 ->
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { Surface(Modifier.fillMaxSize()) { AlarmApp() } } }
    }
}

private val DAYS = listOf(
    Calendar.MONDAY to "Sen", Calendar.TUESDAY to "Sel", Calendar.WEDNESDAY to "Rab",
    Calendar.THURSDAY to "Kam", Calendar.FRIDAY to "Jum", Calendar.SATURDAY to "Sab",
    Calendar.SUNDAY to "Min"
)

private fun daysText(d: Set<Int>) = when {
    d.isEmpty() -> "Sekali"
    d.size == 7 -> "Setiap hari"
    else -> DAYS.filter { it.first in d }.joinToString(" ") { it.second }
}

private fun displayName(ctx: Context, uri: String): String {
    var name: String? = null
    try {
        ctx.contentResolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) name = it.getString(0) }
    } catch (e: Exception) { }
    return name ?: "Audio terpilih"
}

@Composable
fun AlarmApp() {
    val ctx = LocalContext.current
    var alarms by remember { mutableStateOf(AlarmStore.load(ctx)) }
    var editing by remember { mutableStateOf<Alarm?>(null) }
    var tick by remember { mutableIntStateOf(0) }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, ev -> if (ev == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(tick) {
        alarms = AlarmStore.load(ctx)
        AiClient.refillIfLow(ctx)
    }
    var showSettings by remember { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val needFsi = remember(tick) {
        Build.VERSION.SDK_INT >= 34 &&
            !ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    }

    val current = editing
    if (showSettings) {
        BackHandler { showSettings = false }
        AiSettingsScreen(onBack = { showSettings = false })
    } else if (current != null) {
        BackHandler { editing = null }
        EditScreen(
            initial = current,
            isNew = alarms.none { it.id == current.id },
            onSave = { a ->
                AlarmStore.upsert(ctx, a)
                AlarmScheduler.schedule(ctx, a)
                alarms = AlarmStore.load(ctx)
                editing = null
            },
            onDelete = {
                AlarmScheduler.cancel(ctx, current.id)
                AlarmStore.delete(ctx, current.id)
                alarms = AlarmStore.load(ctx)
                editing = null
            },
            onCancel = { editing = null }
        )
    } else {
        ListScreen(
            alarms = alarms,
            needFsi = needFsi,
            onSettings = { showSettings = true },
            onAdd = { editing = Alarm(id = newAlarmId()) },
            onOpen = { editing = it },
            onToggle = { a, on ->
                val n = a.copy(enabled = on)
                AlarmStore.upsert(ctx, n)
                AlarmScheduler.schedule(ctx, n)
                alarms = AlarmStore.load(ctx)
            }
        )
    }
}

@Composable
fun ListScreen(
    alarms: List<Alarm>,
    needFsi: Boolean,
    onAdd: () -> Unit,
    onOpen: (Alarm) -> Unit,
    onToggle: (Alarm, Boolean) -> Unit,
    onSettings: () -> Unit
) {
    val ctx = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Alarm Pintar") },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Pengaturan AI") } }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAdd) { Icon(Icons.Default.Add, "Tambah alarm") }
        }
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (needFsi) item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Izinkan alarm tampil layar penuh agar muncul saat HP terkunci.")
                        TextButton(onClick = {
                            ctx.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.parse("package:${ctx.packageName}")
                                )
                            )
                        }) { Text("Buka pengaturan") }
                    }
                }
            }
            if (alarms.isEmpty()) item { Text("Belum ada alarm. Ketuk + untuk membuat.") }
            items(alarms, key = { it.id }) { a ->
                Card(onClick = { onOpen(a) }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("%02d:%02d".format(a.hour, a.minute), style = MaterialTheme.typography.displaySmall)
                            Text(
                                listOfNotNull(
                                    a.label.ifBlank { null },
                                    daysText(a.days),
                                    "${a.steps.size} langkah"
                                ).joinToString(" · ")
                            )
                        }
                        Switch(checked = a.enabled, onCheckedChange = { onToggle(a, it) })
                    }
                }
            }
        }
    }
}

@Composable
fun EditScreen(
    initial: Alarm,
    isNew: Boolean,
    onSave: (Alarm) -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit
) {
    val ctx = LocalContext.current
    val time = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
    var label by remember { mutableStateOf(initial.label) }
    var days by remember { mutableStateOf(initial.days) }
    var sound by remember { mutableStateOf(initial.soundUri) }
    var vibrate by remember { mutableStateOf(initial.vibrate) }
    var volume by remember { mutableFloatStateOf(initial.volume.toFloat()) }
    var boost by remember { mutableFloatStateOf(initial.boostDb.toFloat()) }
    var auto by remember { mutableIntStateOf(initial.autoStopMinutes) }
    var shuffle by remember { mutableStateOf(initial.shuffleOnWrong) }
    val steps = remember { mutableStateListOf<Step>().apply { addAll(initial.steps) } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) { }
            sound = uri.toString()
        }
    }

    fun build() = initial.copy(
        hour = time.hour, minute = time.minute, label = label.trim(), days = days,
        enabled = true, soundUri = sound, vibrate = vibrate, volume = volume.toInt(), boostDb = boost.toInt(),
        autoStopMinutes = auto, shuffleOnWrong = shuffle, steps = steps.toList()
    )

    val valid = steps.all {
        when (it.type) {
            StepType.MATH -> true
            StepType.QUESTION -> it.question.isNotBlank() && it.answer.isNotBlank()
            StepType.PASSWORD -> it.answer.isNotBlank()
            StepType.AI -> true
        }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(if (isNew) "Alarm baru" else "Ubah alarm") },
            navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Default.Close, "Batal") } },
            actions = {
                if (!isNew) IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Hapus") }
            }
        )
    }) { pad ->
        Column(
            Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(state = time) }

            OutlinedTextField(
                value = label, onValueChange = { label = it },
                label = { Text("Label (opsional)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text("Ulangi (kosong = sekali)", fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DAYS.forEach { (d, name) ->
                    FilterChip(
                        selected = d in days,
                        onClick = { days = if (d in days) days - d else days + d },
                        label = { Text(name) }
                    )
                }
            }

            Text("Nada alarm", fontWeight = FontWeight.Bold)
            Text(sound?.let { displayName(ctx, it) } ?: "Nada alarm default HP")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picker.launch(arrayOf("audio/*")) }) { Text("Pilih audio dari HP") }
                if (sound != null) TextButton(onClick = { sound = null }) { Text("Pakai default") }
            }

            Text("Volume: ${volume.toInt()}%", fontWeight = FontWeight.Bold)
            Slider(value = volume, onValueChange = { volume = it }, valueRange = 0f..100f)

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Penguat suara: +${boost.toInt()} dB", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { boost = (boost - 1f).coerceAtLeast(0f) }) { Text("−") }
                OutlinedButton(onClick = { boost = (boost + 1f).coerceAtMost(12f) }) { Text("+") }
            }
            Slider(value = boost, onValueChange = { boost = it }, valueRange = 0f..12f, steps = 11)
            Text("Menambah kekerasan di atas volume maksimum. Jika suara pecah atau sember, turunkan.")

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Getar", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Switch(checked = vibrate, onCheckedChange = { vibrate = it })
            }

            Text("Berhenti otomatis jika tidak dijawab", fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 5, 15, 30).forEach { m ->
                    FilterChip(selected = auto == m, onClick = { auto = m }, label = { Text("$m menit") })
                }
            }

            Text("Langkah mematikan (${steps.size}/10)", fontWeight = FontWeight.Bold)
            Text("Kosong = alarm bisa dimatikan langsung dengan satu tombol.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Acak soal jika salah", fontWeight = FontWeight.Bold)
                    Text("Mati: salah = soal yang sama, coba lagi")
                }
                Switch(checked = shuffle, onCheckedChange = { shuffle = it })
            }
            steps.forEachIndexed { idx, s ->
                StepCard(
                    i = idx, step = s, count = steps.size,
                    onChange = { steps[idx] = it },
                    onMove = { d ->
                        val j = idx + d
                        if (j in steps.indices) {
                            val t = steps[idx]; steps[idx] = steps[j]; steps[j] = t
                        }
                    },
                    onRemove = { steps.removeAt(idx) }
                )
            }
            if (steps.size < 10) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { steps.add(Step(StepType.MATH)) }) { Text("+ Matematika") }
                    OutlinedButton(onClick = { steps.add(Step(StepType.QUESTION)) }) { Text("+ Pertanyaan") }
                    OutlinedButton(onClick = { steps.add(Step(StepType.PASSWORD)) }) { Text("+ Password") }
                    OutlinedButton(onClick = { steps.add(Step(StepType.AI)) }) { Text("+ Pertanyaan AI") }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = valid, onClick = {
                    AlarmStore.saveTest(ctx, build())
                    ContextCompat.startForegroundService(ctx, AlarmService.intent(ctx, TEST_ID))
                    ctx.startActivity(AlarmActivity.intent(ctx, TEST_ID))
                }) { Text("Tes sekarang") }
                Button(enabled = valid, onClick = { onSave(build()) }) { Text("Simpan") }
            }
            if (!valid) Text("Lengkapi semua pertanyaan/jawaban/password dulu.", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun StepCard(
    i: Int,
    step: Step,
    count: Int,
    onChange: (Step) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val title = when (step.type) {
                    StepType.MATH -> "Matematika"
                    StepType.QUESTION -> "Pertanyaan"
                    StepType.PASSWORD -> "Password"
                    StepType.AI -> "Pertanyaan AI"
                }
                Text("${i + 1}. $title", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                IconButton(onClick = { onMove(-1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Naik") }
                IconButton(onClick = { onMove(1) }, enabled = i < count - 1) { Icon(Icons.Default.KeyboardArrowDown, "Turun") }
                IconButton(onClick = onRemove) { Icon(Icons.Default.Delete, "Hapus langkah") }
            }
            when (step.type) {
                StepType.MATH -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        Difficulty.EASY to "Mudah (8+8)",
                        Difficulty.MEDIUM to "Sedang (5×6, 8÷2)",
                        Difficulty.HARD to "Sulit (98÷7)"
                    ).forEach { (d, l) ->
                        FilterChip(
                            selected = step.difficulty == d,
                            onClick = { onChange(step.copy(difficulty = d)) },
                            label = { Text(l) }
                        )
                    }
                }
                StepType.QUESTION -> {
                    OutlinedTextField(
                        value = step.question, onValueChange = { onChange(step.copy(question = it)) },
                        label = { Text("Pertanyaan") }, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = step.answer, onValueChange = { onChange(step.copy(answer = it)) },
                        label = { Text("Jawaban") }, modifier = Modifier.fillMaxWidth()
                    )
                }
                StepType.AI -> Text("Soal pilihan ganda dari simpanan AI. Atur API dan topik lewat ikon ⚙ di layar utama.")
                StepType.PASSWORD -> OutlinedTextField(
                    value = step.answer, onValueChange = { onChange(step.copy(answer = it)) },
                    label = { Text("Password") }, modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
