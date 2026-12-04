package com.nexchat.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexchat.app.ChatViewModel
import com.nexchat.app.ConfirmRequest
import com.nexchat.app.data.Attachment

// ---------------------------------------------------------------------
// Markdown ringan: blok kode, judul, bullet, **tebal**, `kode`
// ---------------------------------------------------------------------

private data class MdPart(val isCode: Boolean, val lang: String, val body: String, val isTable: Boolean = false)

private val FENCE = Regex("```([\\w+#.-]*)[ \\t]*\\n(.*?)(```|\\z)", RegexOption.DOT_MATCHES_ALL)
private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|(?<![*\\w])\\*([^*\\n]+?)\\*(?![*\\w])")
private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")
private val HEADING = Regex("^(#{1,4})\\s+(.*)")
private val BULLET = Regex("^(\\s*)[-*]\\s+")

private fun splitFences(t: String): List<MdPart> {
    val out = mutableListOf<MdPart>()
    var last = 0
    for (m in FENCE.findAll(t)) {
        if (m.range.first > last) out += MdPart(false, "", t.substring(last, m.range.first))
        out += MdPart(true, m.groupValues[1], m.groupValues[2].trimEnd('\n'))
        last = m.range.last + 1
    }
    if (last < t.length) out += MdPart(false, "", t.substring(last))
    return out
}

private fun expandTables(parts: List<MdPart>): List<MdPart> {
    val out = mutableListOf<MdPart>()
    for (p in parts) {
        if (p.isCode) { out += p; continue }
        val lines = p.body.split('\n')
        val buf = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            val isHead = lines[i].trim().startsWith("|") && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1])
            if (isHead) {
                if (buf.isNotEmpty()) { out += MdPart(false, "", buf.joinToString("\n")); buf.clear() }
                val tbl = mutableListOf(lines[i], lines[i + 1])
                i += 2
                while (i < lines.size && lines[i].trim().startsWith("|")) { tbl += lines[i]; i++ }
                out += MdPart(false, "", tbl.joinToString("\n"), isTable = true)
            } else {
                buf += lines[i]
                i++
            }
        }
        if (buf.isNotEmpty()) out += MdPart(false, "", buf.joinToString("\n"))
    }
    return out
}

@Composable
private fun TableBlock(src: String) {
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val rows = src.split('\n').filterIndexed { i, _ -> i != 1 }
        .map { line -> line.trim().trim('|').split('|').map { it.trim() } }
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)) {
        Column {
            rows.forEachIndexed { r, cells ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp, horizontal = 8.dp)) {
                    cells.forEach { c ->
                        Text(
                            buildAnnotatedString { appendInline(c, codeBg) },
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (r == 0) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }
    }
}

private fun AnnotatedString.Builder.appendInline(line: String, codeBg: Color) {
    var last = 0
    for (m in INLINE.findAll(line)) {
        append(line.substring(last, m.range.first))
        val bold = m.groups[1]?.value
        val code = m.groups[2]?.value
        val ital = m.groups[3]?.value
        if (bold != null) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
        else if (code != null) withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) { append(code) }
        else if (ital != null) withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(ital) }
        last = m.range.last + 1
    }
    append(line.substring(last))
}

private fun renderText(src: String, codeBg: Color): AnnotatedString = buildAnnotatedString {
    val lines = src.trim('\n').split('\n')
    lines.forEachIndexed { i, raw ->
        var line = raw
        var headStyle: SpanStyle? = null
        val h = HEADING.find(line)
        if (h != null) {
            headStyle = SpanStyle(fontWeight = FontWeight.Bold, fontSize = (22 - 2 * (h.groupValues[1].length - 1)).sp)
            line = h.groupValues[2]
        } else if (BULLET.containsMatchIn(line)) {
            line = line.replace(BULLET, "\$1•  ")
        }
        if (headStyle != null) withStyle(headStyle) { appendInline(line, codeBg) } else appendInline(line, codeBg)
        if (i < lines.lastIndex) append('\n')
    }
}

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val parts = remember(text) { expandTables(splitFences(text)) }
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parts.forEach { p ->
            if (p.isCode) CodeBlock(p.lang, p.body)
            else if (p.isTable) TableBlock(p.body)
            else if (p.body.isNotBlank()) Text(
                renderText(p.body, codeBg),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun CodeBlock(lang: String, code: String) {
    val clipboard = LocalClipboardManager.current
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    lang.ifBlank { "kode" }, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                    Icon(Icons.Default.ContentCopy, "Salin kode", Modifier.size(18.dp))
                }
            }
            Text(
                code, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------
// Lampiran
// ---------------------------------------------------------------------

@Composable
fun AttachmentThumb(a: Attachment) {
    if (a.mime.startsWith("image/")) {
        val bmp = remember(a.path) {
            runCatching {
                BitmapFactory.decodeFile(a.path, BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap()
            }.getOrNull()
        }
        if (bmp != null) {
            Image(bmp, a.name, Modifier.size(96.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
            return
        }
    }
    AssistChip(
        onClick = {},
        label = { Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(0.dp)) },
        leadingIcon = { Icon(Icons.Default.AttachFile, null, Modifier.size(18.dp)) }
    )
}

// ---------------------------------------------------------------------
// Dialog konfirmasi edit file
// ---------------------------------------------------------------------

@Composable
fun ConfirmDialog(req: ConfirmRequest, onResult: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onResult(false) },
        title = { Text(req.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(req.detail, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { Button(onClick = { onResult(true) }) { Text("Izinkan") } },
        dismissButton = { TextButton(onClick = { onResult(false) }) { Text("Tolak") } }
    )
}

// ---------------------------------------------------------------------
// Pemilih provider + model (dengan pencarian)
// ---------------------------------------------------------------------

@Composable
fun ModelPickerDialog(vm: ChatViewModel, onDismiss: () -> Unit) {
    val s = vm.settings
    val active = s.activeProvider
    var query by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.82f)
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("Pilih model", style = MaterialTheme.typography.titleLarge)

                if (active == null) {
                    Text(
                        "Belum ada provider. Tutup dialog ini, buka Pengaturan, lalu tambahkan provider dan API key.",
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                        items(s.providers, key = { it.id }) { p ->
                            FilterChip(
                                selected = p.id == active.id,
                                onClick = { vm.setActiveProvider(p.id) },
                                label = { Text(p.name) }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it },
                            modifier = Modifier.weight(1f), singleLine = true,
                            placeholder = { Text("Cari model") },
                            leadingIcon = { Icon(Icons.Default.Search, null) }
                        )
                        IconButton(onClick = { vm.refreshModels(active.id) }) {
                            if (active.id in vm.loadingModels) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Refresh, "Muat ulang daftar model")
                        }
                    }
                    vm.modelErrors[active.id]?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    }
                    if (active.models.isEmpty()) {
                        Text(
                            "Daftar model masih kosong. Isi API key di Pengaturan lalu ketuk tombol muat ulang di atas.",
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                    val filtered = remember(active.models, query) {
                        active.models.filter { query.isBlank() || it.id.contains(query, true) || it.name.contains(query, true) }
                    }
                    LazyColumn(Modifier.weight(1f)) {
                        items(filtered, key = { it.id }) { m ->
                            ListItem(
                                headlineContent = { Text(m.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = { if (m.name != m.id) Text(m.id, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                trailingContent = { if (m.id == active.selectedModel) Icon(Icons.Default.Check, "Dipilih") },
                                modifier = Modifier.clickable { vm.selectModel(active.id, m.id); onDismiss() }
                            )
                        }
                    }
                }
                Spacer(Modifier.size(4.dp))
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Tutup") }
            }
        }
    }
}
