package com.nexchat.app.net

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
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

    fun list(uri: String, path: String, recursive: Boolean = false): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val d = find(r, path) ?: return "Error: '$path' tidak ditemukan"
        if (!d.isDirectory) return "Error: '$path' bukan folder"
        val lines = mutableListOf<String>()
        val limit = 400
        fun walk(dir: DocumentFile, prefix: String, depth: Int) {
            val items = dir.listFiles().sortedWith(compareBy({ !it.isDirectory }, { it.name?.lowercase() }))
            for (child in items) {
                if (lines.size >= limit) return
                val name = child.name ?: continue
                if (child.isDirectory) {
                    lines += "[DIR]  $prefix$name/"
                    if (recursive && depth < 6) walk(child, "$prefix$name/", depth + 1)
                } else {
                    lines += "[FILE] $prefix$name (${child.length()} bytes)"
                }
            }
        }
        walk(d, "", 0)
        if (lines.isEmpty()) return "(folder kosong)"
        return lines.joinToString("\n") + if (lines.size >= limit) "\n...[dipotong di $limit entri]" else ""
    }

    private fun readRaw(uri: String, path: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val f = find(r, path) ?: return "Error: '$path' tidak ditemukan"
        if (f.isDirectory) return "Error: '$path' adalah folder"
        return context.contentResolver.openInputStream(f.uri)?.bufferedReader()?.use { it.readText() }
            ?: "Error: gagal membuka file"
    }

    fun read(uri: String, path: String, offset: Int = 0, limit: Int = maxRead): String {
        val text = readRaw(uri, path)
        if (text.startsWith("Error:")) return text
        val start = offset.coerceIn(0, text.length)
        val end = minOf(text.length, start + limit.coerceIn(1, maxRead))
        val part = text.substring(start, end)
        if (start == 0 && end == text.length) return part
        val next = if (end < text.length) "; lanjutkan dengan offset=$end" else ""
        return "[karakter $start-$end dari ${text.length}$next]\n$part"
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

    private fun ensureDir(root: DocumentFile, parts: List<String>): DocumentFile? {
        var dir: DocumentFile = root
        for (s in parts) {
            val next = dir.findFile(s)
            dir = when {
                next == null -> dir.createDirectory(s) ?: return null
                next.isDirectory -> next
                else -> return null
            }
        }
        return dir
    }

    fun createFolder(uri: String, path: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val parts = segments(path)
        if (parts.isEmpty()) return "Error: path kosong"
        ensureDir(r, parts) ?: return "Error: gagal membuat folder '$path' (mungkin ada file dengan nama yang sama)"
        return "OK: folder ${parts.joinToString("/")} siap"
    }

    fun rename(uri: String, path: String, newName: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val parts = segments(path)
        if (parts.isEmpty()) return "Error: tidak bisa mengganti nama folder root"
        val f = find(r, path) ?: return "Error: '$path' tidak ditemukan"
        val name = newName.trim()
        if (name.isEmpty() || name.contains('/') || name.contains('\\'))
            return "Error: new_name harus berupa nama saja tanpa '/'. Untuk memindah ke folder lain pakai move_file"
        val parent = find(r, parts.dropLast(1).joinToString("/")) ?: return "Error: folder induk tidak ditemukan"
        if (parent.findFile(name) != null) return "Error: '$name' sudah ada di folder yang sama"
        return if (f.renameTo(name)) "OK: '${parts.last()}' diganti menjadi '$name'" else "Error: gagal mengganti nama"
    }

    fun move(uri: String, from: String, to: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val fromParts = segments(from)
        val toParts = segments(to)
        if (fromParts.isEmpty() || toParts.isEmpty()) return "Error: path kosong"
        val src = find(r, from) ?: return "Error: '$from' tidak ditemukan"
        if (src.isDirectory && toParts.size >= fromParts.size && toParts.take(fromParts.size) == fromParts)
            return "Error: tidak bisa memindah folder ke dalam dirinya sendiri"
        val srcParent = find(r, fromParts.dropLast(1).joinToString("/")) ?: return "Error: folder asal tidak ditemukan"
        val destName = toParts.last()
        val srcName = src.name ?: fromParts.last()
        val destParent = ensureDir(r, toParts.dropLast(1)) ?: return "Error: gagal menyiapkan folder tujuan"
        if (destParent.findFile(destName) != null) return "Error: '$to' sudah ada"
        val okMsg = "OK: '${fromParts.joinToString("/")}' dipindah ke '${toParts.joinToString("/")}'"

        // Folder yang sama = cukup ganti nama.
        if (srcParent.uri == destParent.uri) {
            return if (src.renameTo(destName)) okMsg else "Error: gagal mengganti nama"
        }

        // 1) Pindah native oleh provider penyimpanan.
        try {
            val moved = DocumentsContract.moveDocument(context.contentResolver, src.uri, srcParent.uri, destParent.uri)
            if (moved != null) {
                if (destName != srcName) DocumentFile.fromSingleUri(context, moved)?.renameTo(destName)
                return okMsg
            }
        } catch (e: Exception) {
            // Beberapa provider melempar error walau file sudah berpindah. Diverifikasi di bawah.
        }

        // 2) Verifikasi: kalau sumber sudah hilang dan file ada di tujuan, berarti pindah sudah berhasil.
        if (find(r, from) == null) {
            val landed = destParent.findFile(srcName) ?: destParent.findFile(destName)
            if (landed != null) {
                if (landed.name != destName && !landed.renameTo(destName))
                    return "Error: file sudah dipindah, tetapi gagal diganti namanya menjadi '$destName'"
                return okMsg
            }
            return "Error: file sumber tidak ditemukan lagi"
        }

        // 3) Cadangan untuk FILE: salin lalu hapus. Buka sumber dulu supaya tidak ada file kosong tersisa.
        if (src.isDirectory) return "Error: penyimpanan ini tidak mendukung memindah folder"
        val cr = context.contentResolver
        val input = cr.openInputStream(src.uri) ?: return "Error: gagal membaca file sumber"
        val dst = destParent.createFile(mimeFor(destName), destName)
        if (dst == null) {
            input.close()
            return "Error: gagal membuat file tujuan"
        }
        if (dst.name != destName) {
            input.close()
            dst.delete()
            return "Error: nama tujuan bentrok; dibatalkan, file asli aman"
        }
        try {
            input.use { i -> cr.openOutputStream(dst.uri, "wt")!!.use { o -> i.copyTo(o) } }
        } catch (e: Exception) {
            dst.delete()
            return "Error: gagal menyalin (${e.message}); file asli aman"
        }
        if (dst.length() != src.length()) {
            dst.delete()
            return "Error: ukuran salinan tidak cocok; dibatalkan, file asli aman"
        }
        src.delete()
        return okMsg
    }

    fun append(uri: String, path: String, content: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val parts = segments(path)
        if (parts.isEmpty()) return "Error: path kosong"
        val existing = find(r, path) ?: return write(uri, path, content)
        if (existing.isDirectory) return "Error: '$path' adalah folder"
        try {
            context.contentResolver.openOutputStream(existing.uri, "wa")?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                ?: return "Error: gagal menulis file"
        } catch (e: Exception) {
            // provider tanpa mode append: baca lalu tulis ulang
            val old = readRaw(uri, path)
            if (old.startsWith("Error:")) return old
            return write(uri, path, old + content)
        }
        return "OK: ${content.length} karakter ditambahkan ke ${parts.joinToString("/")}"
    }

    fun copy(uri: String, from: String, to: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        val toParts = segments(to)
        if (segments(from).isEmpty() || toParts.isEmpty()) return "Error: path kosong"
        val src = find(r, from) ?: return "Error: '$from' tidak ditemukan"
        if (src.isDirectory) return "Error: copy_file hanya untuk file, bukan folder"
        val destName = toParts.last()
        val destParent = ensureDir(r, toParts.dropLast(1)) ?: return "Error: gagal menyiapkan folder tujuan"
        if (destParent.findFile(destName) != null) return "Error: '$to' sudah ada"
        val cr = context.contentResolver
        val input = cr.openInputStream(src.uri) ?: return "Error: gagal membaca file sumber"
        val dst = destParent.createFile(mimeFor(destName), destName)
        if (dst == null) { input.close(); return "Error: gagal membuat file tujuan" }
        if (dst.name != destName) { input.close(); dst.delete(); return "Error: nama tujuan bentrok; dibatalkan" }
        try {
            input.use { i -> cr.openOutputStream(dst.uri, "wt")!!.use { o -> i.copyTo(o) } }
        } catch (e: Exception) {
            dst.delete()
            return "Error: gagal menyalin (${e.message})"
        }
        return "OK: '$from' disalin ke '${toParts.joinToString("/")}'"
    }

    /** Gabung beberapa file menjadi satu file baru, langsung di perangkat (tanpa lewat model). */
    fun merge(uri: String, sources: List<String>, output: String, separator: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        if (sources.size < 2) return "Error: butuh minimal 2 file sumber"
        val outParts = segments(output)
        if (outParts.isEmpty()) return "Error: path output kosong"
        val srcFiles = mutableListOf<DocumentFile>()
        for (s in sources) {
            if (segments(s) == outParts) return "Error: file output tidak boleh sama dengan sumber"
            val f = find(r, s) ?: return "Error: sumber '$s' tidak ditemukan"
            if (f.isDirectory) return "Error: '$s' adalah folder"
            srcFiles += f
        }
        val destName = outParts.last()
        val destParent = ensureDir(r, outParts.dropLast(1)) ?: return "Error: gagal menyiapkan folder output"
        if (destParent.findFile(destName) != null) return "Error: '$output' sudah ada; pilih nama lain"
        val cr = context.contentResolver
        val dst = destParent.createFile(mimeFor(destName), destName) ?: return "Error: gagal membuat file output"
        if (dst.name != destName) { dst.delete(); return "Error: nama output bentrok; dibatalkan" }
        try {
            cr.openOutputStream(dst.uri, "wt")!!.use { out ->
                srcFiles.forEachIndexed { i, f ->
                    if (i > 0 && separator.isNotEmpty()) out.write(separator.toByteArray(Charsets.UTF_8))
                    cr.openInputStream(f.uri)!!.use { it.copyTo(out) }
                }
            }
        } catch (e: Exception) {
            dst.delete()
            return "Error: gagal menggabungkan (${e.message}); file sumber aman"
        }
        return "OK: ${srcFiles.size} file digabung menjadi '${outParts.joinToString("/")}' (${dst.length()} bytes)"
    }

    private val searchableExt = setOf(
        "", "txt", "md", "kt", "java", "py", "js", "ts", "tsx", "jsx", "json", "xml", "html", "css", "csv", "yaml", "yml",
        "sh", "c", "cpp", "h", "go", "rs", "sql", "gradle", "kts", "toml", "ini", "log", "properties"
    )

    /** Cari teks di semua file teks dalam folder (rekursif). */
    fun search(uri: String, path: String, query: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        if (query.isBlank()) return "Error: query kosong"
        val d = find(r, path) ?: return "Error: '$path' tidak ditemukan"
        if (!d.isDirectory) return "Error: '$path' bukan folder"
        val out = mutableListOf<String>()
        val maxHits = 100
        fun walk(dir: DocumentFile, prefix: String, depth: Int) {
            for (c in dir.listFiles()) {
                if (out.size >= maxHits) return
                val name = c.name ?: continue
                if (c.isDirectory) {
                    if (depth < 6) walk(c, "$prefix$name/", depth + 1)
                    continue
                }
                val len = c.length()
                if (len <= 0 || len > 2_000_000) continue
                if (name.substringAfterLast('.', "").lowercase() !in searchableExt) continue
                val text: String? = try {
                    context.contentResolver.openInputStream(c.uri)?.bufferedReader()?.use { it.readText() }
                } catch (e: Exception) {
                    null
                }
                if (text == null) continue
                text.lineSequence().forEachIndexed { i, line ->
                    if (out.size < maxHits && line.contains(query, ignoreCase = true)) {
                        out += "$prefix$name:${i + 1}: ${line.trim().take(160)}"
                    }
                }
            }
        }
        walk(d, "", 0)
        if (out.isEmpty()) return "Tidak ada hasil untuk '$query'"
        return out.joinToString("\n") + if (out.size >= maxHits) "\n...[dipotong di $maxHits hasil]" else ""
    }

    fun delete(uri: String, path: String): String {
        val r = root(uri) ?: return "Error: folder belum dipilih atau izin hilang"
        if (segments(path).isEmpty()) return "Error: tidak bisa menghapus folder root"
        val f = find(r, path) ?: return "Error: '$path' tidak ditemukan"
        val kind = if (f.isDirectory) "folder" else "file"
        return if (f.delete()) "OK: $kind '$path' dihapus" else "Error: gagal menghapus '$path'"
    }

    private fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
