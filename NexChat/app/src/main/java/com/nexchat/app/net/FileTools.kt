package com.nexchat.app.net

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile

/**
 * Operasi file di dalam SATU folder yang dipilih pengguna (Storage Access Framework).
 * AI tidak bisa keluar dari folder itu dan tidak ada akses ke path lain.
 */
class FileTools(private val context: Context) {

    private val maxRead = 200_000

    private fun root(uri: String): DocumentFile? {
        if (uri.isBlank()) return null
        return DocumentFile.fromTreeUri(context, Uri.parse(uri))?.takeIf { it.canRead() }
    }

    private fun segments(path: String): List<String> {
        val parts = path.replace('\\', '/').split('/').filter { it.isNotBlank() && it != "." }
        if (parts.any { it == ".." }) throw IllegalArgumentException("path tidak boleh memakai '..'")
        return parts
    }

    private fun find(root: DocumentFile, path: String): DocumentFile? {
        var cur: DocumentFile = root
        for (s in segments(path)) cur = cur.findFile(s) ?: return null
        return cur
    }

    fun list(uri: String, path: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val d = find(r, path) ?: return "Error: '$path' tidak ditemukan"
        if (!d.isDirectory) return "Error: '$path' bukan folder"
        val items = d.listFiles().sortedWith(compareBy({ !it.isDirectory }, { it.name?.lowercase() }))
        if (items.isEmpty()) return "(folder kosong)"
        return items.joinToString("\n") {
            if (it.isDirectory) "[DIR]  ${it.name}" else "[FILE] ${it.name} (${it.length()} bytes)"
        }
    }

    private fun readRaw(uri: String, path: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val f = find(r, path) ?: return "Error: '$path' tidak ditemukan"
        if (f.isDirectory) return "Error: '$path' adalah folder"
        return context.contentResolver.openInputStream(f.uri)?.bufferedReader()?.use { it.readText() }
            ?: "Error: gagal membuka file"
    }

    fun read(uri: String, path: String): String {
        val text = readRaw(uri, path)
        return if (!text.startsWith("Error:") && text.length > maxRead)
            text.take(maxRead) + "\n...[dipotong, file lebih besar dari $maxRead karakter]"
        else text
    }

    fun write(uri: String, path: String, content: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val parts = segments(path)
        if (parts.isEmpty()) return "Error: path kosong"
        var dir: DocumentFile = r
        for (s in parts.dropLast(1)) {
            val next = dir.findFile(s)
            dir = when {
                next == null -> dir.createDirectory(s) ?: return "Error: gagal membuat folder '$s'"
                next.isDirectory -> next
                else -> return "Error: '$s' sudah ada tetapi bukan folder"
            }
        }
        val name = parts.last()
        var f = dir.findFile(name)
        if (f != null && f.isDirectory) return "Error: '$name' adalah folder"
        if (f == null) f = dir.createFile(mimeFor(name), name) ?: return "Error: gagal membuat file '$name'"
        context.contentResolver.openOutputStream(f.uri, "wt")?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            ?: return "Error: gagal menulis file"
        return "OK: ${parts.joinToString("/")} ditulis (${content.length} karakter)"
    }

    fun edit(uri: String, path: String, old: String, new: String): String {
        if (old.isEmpty()) return "Error: old_text kosong"
        val current = readRaw(uri, path)
        if (current.startsWith("Error:")) return current
        var count = 0
        var idx = current.indexOf(old)
        while (idx >= 0) {
            count++
            idx = current.indexOf(old, idx + old.length)
        }
        if (count == 0) return "Error: old_text tidak ditemukan di file"
        if (count > 1) return "Error: old_text muncul $count kali; beri potongan yang lebih unik"
        return write(uri, path, current.replace(old, new))
    }

    private fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
