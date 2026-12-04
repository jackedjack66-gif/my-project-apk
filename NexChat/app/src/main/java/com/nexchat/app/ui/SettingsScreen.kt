package com.nexchat.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.nexchat.app.ChatViewModel
import com.nexchat.app.data.DnsMode
import com.nexchat.app.data.PROVIDER_PRESETS
import com.nexchat.app.data.ProviderConfig
import com.nexchat.app.data.ReasoningLevel
import com.nexchat.app.data.SearchProvider

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: ChatViewModel, onBack: () -> Unit) {
    val s = vm.settings
    var addDialog by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) vm.setFolder(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pengaturan") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali") } }
            )
        }
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ---------- Provider ----------
            item { SectionTitle("Provider dan model") }
            if (s.providers.isEmpty()) {
                item {
                    Text(
                        "Belum ada provider. Tambahkan satu, tempel API key, lalu ketuk Ambil daftar model.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(s.providers, key = { it.id }) { p ->
                ProviderCard(
                    vm = vm, p = p, isActive = p.id == s.activeProvider?.id,
                    onPick = { vm.setActiveProvider(p.id); showPicker = true }
                )
            }
            item {
                OutlinedButton(onClick = { addDialog = true }) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Tambah provider")
                }
            }

            // ---------- Token ----------
            item { SectionTitle("Batas output (token)") }
            item { TokenSection(vm) }

            // ---------- Thinking ----------
            item { SectionTitle("Thinking / reasoning") }
            item { ReasoningSection(vm) }

            // ---------- Web search ----------
            item { SectionTitle("Pencarian web") }
            item { SearchSection(vm) }

            // ---------- File ----------
            item { SectionTitle("Akses file") }
            item { FileSection(vm) { folderPicker.launch(null) } }

            // ---------- Tampilan chat ----------
            item { SectionTitle("Tampilan chat") }
            item { DisplaySection(vm) }

            // ---------- Jaringan ----------
            item { SectionTitle("Jaringan") }
            item { NetworkSection(vm) }

            // ---------- System prompt ----------
            item { SectionTitle("Instruksi sistem") }
            item {
                OutlinedTextField(
                    value = s.systemPrompt,
                    onValueChange = { v -> vm.updateSettings { it.copy(systemPrompt = v) } },
                    modifier = Modifier.fillMaxWidth(), minLines = 3,
                    label = { Text("System prompt (opsional)") }
                )
            }
        }
    }

    if (addDialog) {
        AlertDialog(
            onDismissRequest = { addDialog = false },
            title = { Text("Tambah provider") },
            text = {
                LazyColumn {
                    items(PROVIDER_PRESETS) { preset ->
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable { vm.addProvider(preset); addDialog = false }
                                .padding(vertical = 10.dp)
                        ) {
                            Text(preset.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                preset.baseUrl.ifBlank { "Isi base URL sendiri" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { addDialog = false }) { Text("Batal") } }
        )
    }
    if (showPicker) ModelPickerDialog(vm) { showPicker = false }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(if (show) Icons.Default.VisibilityOff else Icons.Default.Visibility, if (show) "Sembunyikan" else "Tampilkan")
            }
        }
    )
}

@Composable
private fun ProviderCard(vm: ChatViewModel, p: ProviderConfig, isActive: Boolean, onPick: () -> Unit) {
    val loading = p.id in vm.loadingModels
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.type.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                if (isActive) Text("Aktif", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                else TextButton(onClick = { vm.setActiveProvider(p.id) }) { Text("Pakai") }
                IconButton(onClick = { vm.deleteProvider(p.id) }) { Icon(Icons.Default.Delete, "Hapus provider") }
            }
            OutlinedTextField(
                value = p.name, onValueChange = { v -> vm.updateProvider(p.id) { it.copy(name = v) } },
                label = { Text("Nama") }, modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            OutlinedTextField(
                value = p.baseUrl, onValueChange = { v -> vm.updateProvider(p.id) { it.copy(baseUrl = v) } },
                label = { Text("Base URL") }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
            SecretField("API key", p.apiKey) { v -> vm.updateProvider(p.id) { it.copy(apiKey = v) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { vm.refreshModels(p.id) }, enabled = !loading) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Ambil daftar model")
                }
                OutlinedButton(onClick = onPick) { Text("Pilih model") }
            }
            Text(
                "Model: ${p.selectedModel.ifBlank { "belum dipilih" }}  |  ${p.models.size} model tersedia",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            vm.modelErrors[p.id]?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(
                value = p.selectedModel, onValueChange = { v -> vm.updateProvider(p.id) { it.copy(selectedModel = v) } },
                label = { Text("ID model (opsional, bila endpoint tidak punya /models)") },
                modifier = Modifier.fillMaxWidth(), singleLine = true
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TokenSection(vm: ChatViewModel) {
    val s = vm.settings
    var txt by remember(s.maxTokens) { mutableStateOf(s.maxTokens.toString()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Otomatis", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Memakai default provider. Untuk Claude: 8192 (16000 bila thinking aktif).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = s.maxTokensAuto, onCheckedChange = { v -> vm.updateSettings { it.copy(maxTokensAuto = v) } })
        }
        if (!s.maxTokensAuto) {
            OutlinedTextField(
                value = txt,
                onValueChange = { v ->
                    val digits = v.filter { it.isDigit() }.take(7)
                    txt = digits
                    digits.toIntOrNull()?.takeIf { it > 0 }?.let { n -> vm.updateSettings { it.copy(maxTokens = n) } }
                },
                label = { Text("Maksimum token jawaban") },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.tokenPresets.forEach { v ->
                    FilterChip(
                        selected = s.maxTokens == v,
                        onClick = { vm.updateSettings { it.copy(maxTokens = v) } },
                        label = { Text("$v") },
                        trailingIcon = {
                            Icon(
                                Icons.Default.Close, "Hapus preset", Modifier.size(16.dp).clickable {
                                    vm.updateSettings { it.copy(tokenPresets = it.tokenPresets - v) }
                                }
                            )
                        }
                    )
                }
            }
            TextButton(onClick = {
                vm.updateSettings { st ->
                    if (st.maxTokens in st.tokenPresets) st
                    else st.copy(tokenPresets = (st.tokenPresets + st.maxTokens).sorted())
                }
            }) { Text("Simpan angka ini sebagai preset") }
        }
        Text(
            "Jika thinking aktif, token thinking ikut dihitung dalam batas ini.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReasoningSection(vm: ChatViewModel) {
    val s = vm.settings
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ReasoningLevel.entries.forEachIndexed { i, lv ->
                SegmentedButton(
                    selected = s.reasoning == lv,
                    onClick = { vm.updateSettings { it.copy(reasoning = lv) } },
                    shape = SegmentedButtonDefaults.itemShape(i, ReasoningLevel.entries.size)
                ) { Text(lv.label) }
            }
        }
        Text(
            "Dikirim sesuai provider: Claude lama memakai budget token, Claude 4.7+/5 memakai adaptive thinking dengan effort, " +
                "OpenAI memakai reasoning_effort (model o-series / gpt-5), OpenRouter memakai parameter reasoning. " +
                "Model yang tidak mendukung biasanya mengabaikannya, atau provider mengembalikan error. Kalau begitu, set ke Mati.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SearchSection(vm: ChatViewModel) {
    val s = vm.settings
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Aktifkan pencarian web", Modifier.weight(1f))
            Switch(checked = s.webSearchEnabled, onCheckedChange = { v -> vm.updateSettings { it.copy(webSearchEnabled = v) } })
        }
        SearchProvider.entries.forEach { sp ->
            Row(
                Modifier.fillMaxWidth().clickable { vm.updateSettings { it.copy(searchProvider = sp) } },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = s.searchProvider == sp, onClick = { vm.updateSettings { it.copy(searchProvider = sp) } })
                Text(sp.label)
            }
        }
        when (s.searchProvider) {
            SearchProvider.DUCKDUCKGO -> Hint("Gratis tanpa API key. Hasil diambil dari halaman HTML DuckDuckGo, jadi bisa gagal sewaktu-waktu jika diblokir.")
            SearchProvider.TAVILY -> {
                Hint("Daftar di tavily.com (ada free tier). Dirancang untuk AI dan mengembalikan ringkasan.")
                SecretField("Tavily API key", s.tavilyKey) { v -> vm.updateSettings { it.copy(tavilyKey = v) } }
            }
            SearchProvider.BRAVE -> {
                Hint("Daftar di api-dashboard.search.brave.com, pilih paket Search, lalu buat API key.")
                SecretField("Brave API key", s.braveKey) { v -> vm.updateSettings { it.copy(braveKey = v) } }
            }
            SearchProvider.SERPAPI -> {
                Hint("Daftar di serpapi.com (ada free tier terbatas). Cara termudah untuk mendapat hasil Google asli.")
                SecretField("SerpApi API key", s.serpApiKey) { v -> vm.updateSettings { it.copy(serpApiKey = v) } }
            }
            SearchProvider.SEARXNG -> {
                Hint("Isi URL server SearXNG milikmu. Format JSON harus aktif di settings.yml (search.formats).")
                OutlinedTextField(
                    value = s.searxngUrl, onValueChange = { v -> vm.updateSettings { it.copy(searxngUrl = v) } },
                    label = { Text("URL SearXNG, mis. https://searx.example.com") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
            }
            SearchProvider.GOOGLE_CSE -> {
                Hint(
                    "Perhatian: Google sudah menutup Custom Search JSON API untuk pengguna baru dan akan mematikannya 1 Januari 2027. " +
                        "Opsi ini hanya berguna jika project Google Cloud-mu sudah memakainya. Pengguna baru sebaiknya memilih SerpApi."
                )
                SecretField("Google API key", s.googleKey) { v -> vm.updateSettings { it.copy(googleKey = v) } }
                OutlinedTextField(
                    value = s.googleCx, onValueChange = { v -> vm.updateSettings { it.copy(googleCx = v) } },
                    label = { Text("Search Engine ID (cx)") }, modifier = Modifier.fillMaxWidth(), singleLine = true
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun DisplaySection(vm: ChatViewModel) {
    val s = vm.settings
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SwitchRow("Tampilkan proses berpikir", "Kotak 'Proses berpikir' di atas jawaban.", s.showReasoning) { v ->
            vm.updateSettings { it.copy(showReasoning = v) }
        }
        SwitchRow("Tampilkan pemanggilan alat", "Baris kecil seperti: web_search(...).", s.showToolCalls) { v ->
            vm.updateSettings { it.copy(showToolCalls = v) }
        }
        SwitchRow("Tampilkan hasil alat", "Kartu 'Hasil: web_search', 'Hasil: read_file', dan sejenisnya.", s.showToolResults) { v ->
            vm.updateSettings { it.copy(showToolResults = v) }
        }
        Hint("Saat AI memakai alat, statusnya tetap tampil di atas kolom pesan. Ini hanya merapikan layar, tidak mengubah apa yang dikirim ke AI.")
    }
}

@Composable
private fun NetworkSection(vm: ChatViewModel) {
    val s = vm.settings
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Hint(
            "Kalau pencarian web atau API gagal dengan error sertifikat, 'not verified', atau 'Unable to resolve host', " +
                "biasanya DNS jaringan atau ISP memblokir situsnya. Pilih DNS aman (DNS-over-HTTPS) di bawah. Berlaku untuk semua koneksi di app ini."
        )
        DnsMode.entries.forEach { m ->
            Row(
                Modifier.fillMaxWidth().clickable { vm.updateSettings { it.copy(dnsMode = m) } },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = s.dnsMode == m, onClick = { vm.updateSettings { it.copy(dnsMode = m) } })
                Text(m.label)
            }
        }
        if (s.dnsMode == DnsMode.CUSTOM) {
            OutlinedTextField(
                value = s.dnsCustomUrl, onValueChange = { v -> vm.updateSettings { it.copy(dnsCustomUrl = v) } },
                label = { Text("URL DoH, mis. https://dns.adguard-dns.com/dns-query") },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
            OutlinedTextField(
                value = s.dnsBootstrap, onValueChange = { v -> vm.updateSettings { it.copy(dnsBootstrap = v) } },
                label = { Text("IP server DoH (opsional, pisah koma)") },
                modifier = Modifier.fillMaxWidth(), singleLine = true
            )
            Hint("IP ini dipakai untuk menjangkau server DoH itu sendiri, berguna kalau DNS jaringanmu ikut memblokir alamatnya. URL yang tidak valid akan diabaikan dan app memakai DNS bawaan.")
        }
        OutlinedButton(onClick = { vm.testConnection() }, enabled = !vm.connTesting) {
            if (vm.connTesting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text("Tes koneksi")
        }
        vm.connTestResult?.let {
            Text(
                it, style = MaterialTheme.typography.bodySmall,
                color = if (it.startsWith("Berhasil")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
        }
        Hint("Alternatif untuk seluruh HP: Pengaturan Android > Jaringan > DNS Pribadi, lalu isi dns.google atau one.one.one.one. Kalau masih gagal, blokirnya di level lain; gunakan VPN atau pencarian berbasis API.")
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun FileSection(vm: ChatViewModel, onPickFolder: () -> Unit) {
    val s = vm.settings
    val folderLabel = remember(s.folderUri) {
        if (s.folderUri.isBlank()) "Belum ada folder dipilih"
        else Uri.decode(Uri.parse(s.folderUri).lastPathSegment.orEmpty()).ifBlank { s.folderUri }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Hint("AI hanya bisa melihat, membaca, menulis, dan mengedit file di dalam SATU folder yang kamu pilih. Folder lain tidak bisa diakses.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Folder, null)
            Spacer(Modifier.width(8.dp))
            Text(folderLabel, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPickFolder) { Text(if (s.folderUri.isBlank()) "Pilih folder" else "Ganti folder") }
            if (s.folderUri.isNotBlank()) TextButton(onClick = { vm.clearFolder() }) { Text("Cabut akses") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Izinkan AI mengakses file", Modifier.weight(1f))
            Switch(
                checked = s.fileToolsEnabled && s.folderUri.isNotBlank(),
                enabled = s.folderUri.isNotBlank(),
                onCheckedChange = { v -> vm.updateSettings { it.copy(fileToolsEnabled = v) } }
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Minta konfirmasi sebelum menulis atau mengedit")
                Text(
                    if (s.fileConfirm) "AI harus menunggu izinmu setiap kali mengubah file."
                    else "AI langsung mengubah file tanpa bertanya. Gunakan folder khusus atau yang sudah dibackup.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = s.fileConfirm, onCheckedChange = { v -> vm.updateSettings { it.copy(fileConfirm = v) } })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Izinkan AI menghapus file dan folder")
                Text(
                    "Mati secara default. Penghapusan tidak bisa dibatalkan, jadi sebaiknya biarkan konfirmasi tetap aktif.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = s.allowDelete, onCheckedChange = { v -> vm.updateSettings { it.copy(allowDelete = v) } })
        }
        Hint("Catatan: Android 11+ tidak mengizinkan memilih root penyimpanan, Download, atau Android/data. Pilih subfolder biasa, mis. Documents/AI.")
    }
}
