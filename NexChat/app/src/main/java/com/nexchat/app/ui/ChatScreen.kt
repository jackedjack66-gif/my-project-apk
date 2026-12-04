package com.nexchat.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexchat.app.ChatViewModel
import com.nexchat.app.data.ChatMessage
import com.nexchat.app.data.ReasoningLevel
import com.nexchat.app.data.Role
import com.nexchat.app.data.ToolCall
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: ChatViewModel, onOpenSettings: () -> Unit) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showPicker by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ChatMessage?>(null) }
    val provider = vm.settings.activeProvider

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = { HistoryDrawer(vm) { scope.launch { drawerState.close() } } }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column(Modifier.clickable { showPicker = true }) {
                            Text(
                                when {
                                    provider == null -> "Belum ada provider"
                                    provider.selectedModel.isBlank() -> "Pilih model"
                                    else -> provider.selectedModel
                                },
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                provider?.name ?: "Buka pengaturan untuk menambah",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) { Icon(Icons.Default.Menu, "Riwayat") }
                    },
                    actions = {
                        IconButton(onClick = { vm.newChat() }) { Icon(Icons.Default.Add, "Chat baru") }
                        IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Pengaturan") }
                    }
                )
            },
            bottomBar = { InputBar(vm) }
        ) { pad ->
            MessageList(vm, Modifier.padding(pad).fillMaxSize()) { editing = it }
        }
    }

    if (showPicker) ModelPickerDialog(vm) { showPicker = false }
    editing?.let { m ->
        EditDialog(m.text, onDismiss = { editing = null }) { newText ->
            vm.editMessage(m.id, newText)
            editing = null
        }
    }
    vm.confirm?.let { req -> ConfirmDialog(req) { ok -> vm.resolveConfirm(ok) } }
}

// ---------------------------------------------------------------------
// Riwayat
// ---------------------------------------------------------------------

@Composable
private fun HistoryDrawer(vm: ChatViewModel, onClose: () -> Unit) {
    ModalDrawerSheet {
        Text("Riwayat chat", Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
        FilledTonalButton(
            onClick = { vm.newChat(); onClose() },
            modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth()
        ) {
            Icon(Icons.Default.Add, null)
            Spacer(Modifier.width(8.dp))
            Text("Chat baru")
        }
        Spacer(Modifier.height(8.dp))
        if (vm.history.isEmpty()) {
            Text(
                "Belum ada chat tersimpan.", Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LazyColumn {
            items(vm.history, key = { it.id }) { h ->
                NavigationDrawerItem(
                    label = { Text(h.title.ifBlank { "Chat tanpa judul" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    selected = h.id == vm.conversation.id,
                    onClick = { vm.openChat(h.id); onClose() },
                    badge = {
                        IconButton(onClick = { vm.deleteChat(h.id) }) { Icon(Icons.Default.Delete, "Hapus chat") }
                    },
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
        }
    }
}

// ---------------------------------------------------------------------
// Daftar pesan
// ---------------------------------------------------------------------

@Composable
private fun MessageList(vm: ChatViewModel, modifier: Modifier, onEdit: (ChatMessage) -> Unit) {
    val msgs = vm.conversation.messages
    val listState = rememberLazyListState()
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) listState.animateScrollToItem(0) }

    if (msgs.isEmpty()) {
        Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
            val hasProvider = vm.settings.activeProvider != null
            Text(
                if (hasProvider) "Tanya apa saja. Aktifkan Web atau File di bawah bila perlu."
                else "Mulai dengan membuka Pengaturan (ikon gerigi), tambahkan provider, tempel API key, lalu ambil daftar model.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    } else {
        LazyColumn(
            modifier = modifier, state = listState, reverseLayout = true,
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val st = vm.settings
            val lastId = msgs.last().id
            val visible = msgs.filter { m ->
                when (m.role) {
                    Role.USER -> true
                    Role.TOOL -> st.showToolResults
                    Role.ASSISTANT -> m.text.isNotBlank() ||
                        (st.showReasoning && m.reasoning.isNotBlank()) ||
                        (st.showToolCalls && m.toolCalls.isNotEmpty()) ||
                        (vm.isStreaming && m.id == lastId)
                }
            }
            items(visible.asReversed(), key = { it.id }) { m ->
                MessageItem(
                    m,
                    streaming = vm.isStreaming && m.id == lastId,
                    canAct = !vm.isStreaming,
                    isLast = m.id == lastId,
                    onEdit = { onEdit(m) },
                    onRegenerate = { vm.regenerate() },
                    showReasoning = st.showReasoning,
                    showToolCalls = st.showToolCalls
                )
            }
        }
    }
}

@Composable
private fun MessageItem(
    m: ChatMessage, streaming: Boolean, canAct: Boolean, isLast: Boolean,
    onEdit: () -> Unit, onRegenerate: () -> Unit,
    showReasoning: Boolean, showToolCalls: Boolean,
) {
    when (m.role) {
        Role.USER -> UserItem(m, canAct, onEdit)
        Role.ASSISTANT -> AssistantItem(m, streaming, showRegenerate = canAct && isLast, onRegenerate = onRegenerate, showReasoning = showReasoning, showToolCalls = showToolCalls)
        Role.TOOL -> ToolResultItem(m)
    }
}

@Composable
private fun UserItem(m: ChatMessage, canEdit: Boolean, onEdit: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (m.attachments.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        m.attachments.forEach { AttachmentThumb(it) }
                    }
                }
                if (m.text.isNotBlank()) {
                    SelectionContainer {
                        Text(m.text, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
        }
    }
    if (canEdit && m.text.isNotBlank()) {
        IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.Edit, "Edit pesan", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    }
}

@Composable
private fun EditDialog(initial: String, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit pesan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 10)
                Text(
                    "Balasan setelah pesan ini akan dihapus, lalu pesan dikirim ulang.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { Button(onClick = { onSend(text) }, enabled = text.isNotBlank()) { Text("Kirim ulang") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}

@Composable
private fun AssistantItem(
    m: ChatMessage, streaming: Boolean, showRegenerate: Boolean, onRegenerate: () -> Unit,
    showReasoning: Boolean, showToolCalls: Boolean,
) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showReasoning && m.reasoning.isNotBlank()) ReasoningBlock(m.reasoning, live = streaming && m.text.isBlank())
        if (m.text.isNotBlank()) {
            SelectionContainer { MarkdownText(m.text) }
        } else if (streaming && m.toolCalls.isEmpty()) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        if (showToolCalls) m.toolCalls.forEach { ToolCallLabel(it) }
        if (!streaming && m.text.isNotBlank()) {
            Row {
                IconButton(onClick = { clipboard.setText(AnnotatedString(m.text)) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ContentCopy, "Salin jawaban", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (showRegenerate) {
                    IconButton(onClick = onRegenerate, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Refresh, "Buat ulang jawaban", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReasoningBlock(text: String, live: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier.fillMaxWidth().clickable { open = !open }
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Psychology, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (live) "Sedang berpikir…" else "Proses berpikir",
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f)
                )
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(20.dp))
            }
            if (open) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ToolCallLabel(tc: ToolCall) {
    val summary = remember(tc.arguments) {
        try {
            val o = JSONObject(tc.arguments)
            o.keys().asSequence().firstOrNull()?.let { o.optString(it) }.orEmpty().replace('\n', ' ').take(60)
        } catch (e: Exception) { "" }
    }
    Text(
        "› ${tc.name}($summary)",
        style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun ToolResultItem(m: ChatMessage) {
    var open by rememberSaveable(m.id) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = (if (m.isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer).copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth().clickable { open = !open }
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (m.isError) "Gagal: " else "Hasil: ") + m.toolName,
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f)
                )
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(20.dp))
            }
            if (open) {
                Spacer(Modifier.height(6.dp))
                Text(m.text.take(3000), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

// ---------------------------------------------------------------------
// Input
// ---------------------------------------------------------------------

@Composable
private fun InputBar(vm: ChatViewModel) {
    val s = vm.settings
    var input by rememberSaveable { mutableStateOf("") }
    var attachMenu by remember { mutableStateOf(false) }
    var thinkMenu by remember { mutableStateOf(false) }
    var tokenMenu by remember { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { vm.addAttachments(it) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addAttachments(it) }

    Surface(tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
            vm.error?.let { msg ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                ) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            msg, modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis
                        )
                        IconButton(onClick = { vm.dismissError() }) { Icon(Icons.Default.Close, "Tutup pesan") }
                    }
                }
            }
            vm.status?.let {
                Text(
                    it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.padding(start = 8.dp, bottom = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            if (vm.pending.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                    items(vm.pending) { a ->
                        InputChip(
                            selected = false, onClick = {},
                            label = { Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp)) },
                            trailingIcon = {
                                Icon(Icons.Default.Close, "Hapus lampiran", Modifier.size(16.dp).clickable { vm.removeAttachment(a) })
                            }
                        )
                    }
                }
            }

            // Pintasan fitur
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = s.webSearchEnabled,
                    onClick = { vm.updateSettings { it.copy(webSearchEnabled = !it.webSearchEnabled) } },
                    label = { Text("Web") },
                    leadingIcon = { Icon(Icons.Default.Language, null, Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = s.fileToolsEnabled,
                    onClick = {
                        if (s.folderUri.isBlank()) vm.showError("Pilih folder dulu di Pengaturan > Akses file.")
                        else vm.updateSettings { it.copy(fileToolsEnabled = !it.fileToolsEnabled) }
                    },
                    label = { Text("File") },
                    leadingIcon = { Icon(Icons.Default.Folder, null, Modifier.size(18.dp)) }
                )
                Box {
                    AssistChip(
                        onClick = { thinkMenu = true },
                        label = { Text("Thinking: ${s.reasoning.label}") },
                        leadingIcon = { Icon(Icons.Default.Psychology, null, Modifier.size(18.dp)) }
                    )
                    DropdownMenu(expanded = thinkMenu, onDismissRequest = { thinkMenu = false }) {
                        ReasoningLevel.entries.forEach { lv ->
                            DropdownMenuItem(
                                text = { Text(lv.label) },
                                onClick = { vm.updateSettings { it.copy(reasoning = lv) }; thinkMenu = false }
                            )
                        }
                    }
                }
                Box {
                    AssistChip(
                        onClick = { tokenMenu = true },
                        label = { Text(if (s.maxTokensAuto) "Token: Auto" else "Token: ${s.maxTokens}") }
                    )
                    DropdownMenu(expanded = tokenMenu, onDismissRequest = { tokenMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Otomatis (default provider)") },
                            onClick = { vm.updateSettings { it.copy(maxTokensAuto = true) }; tokenMenu = false }
                        )
                        s.tokenPresets.forEach { v ->
                            DropdownMenuItem(
                                text = { Text("$v token") },
                                onClick = { vm.updateSettings { it.copy(maxTokensAuto = false, maxTokens = v) }; tokenMenu = false }
                            )
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Box {
                    IconButton(onClick = { attachMenu = true }) { Icon(Icons.Default.AttachFile, "Lampirkan") }
                    DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Foto / gambar") },
                            leadingIcon = { Icon(Icons.Default.Image, null) },
                            onClick = { attachMenu = false; imagePicker.launch("image/*") }
                        )
                        DropdownMenuItem(
                            text = { Text("File (PDF, teks, kode)") },
                            leadingIcon = { Icon(Icons.Default.AttachFile, null) },
                            onClick = { attachMenu = false; filePicker.launch(arrayOf("*/*")) }
                        )
                    }
                }
                OutlinedTextField(
                    value = input, onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Tulis pesan…") },
                    maxLines = 6, shape = RoundedCornerShape(24.dp)
                )
                Spacer(Modifier.width(4.dp))
                if (vm.isStreaming) {
                    FilledIconButton(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, "Berhenti") }
                } else {
                    FilledIconButton(
                        onClick = { if (vm.send(input)) input = "" },
                        enabled = input.isNotBlank() || vm.pending.isNotEmpty()
                    ) { Icon(Icons.AutoMirrored.Filled.Send, "Kirim") }
                }
            }
        }
    }
}
