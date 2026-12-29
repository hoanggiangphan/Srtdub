package com.example.vieneutest

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** Giải nén tar (hoặc tar.gz); chỉ lấy các file mà [keep] trả về tên đích. */
fun untar(source: File, targetDir: File, keep: (String) -> String?) {
    val buffered = BufferedInputStream(source.inputStream())
    buffered.mark(2)
    val gzip = buffered.read() == 0x1f && buffered.read() == 0x8b
    buffered.reset()
    val raw: InputStream = if (gzip) GZIPInputStream(buffered) else buffered
    DataInputStream(raw).use { input ->
        val header = ByteArray(512)
        val buffer = ByteArray(1 shl 16)
        var longName: String? = null
        while (true) {
            input.readFully(header)
            if (header.all { it.toInt() == 0 }) return
            fun field(from: Int, len: Int) =
                String(header, from, len, Charsets.UTF_8).substringBefore('\u0000')
            var size = if (header[124].toInt() and 0x80 != 0) {
                (125 until 136).fold(0L) { n, i -> (n shl 8) or (header[i].toLong() and 0xFF) }
            } else field(124, 12).trim().toLong(8)
            val padding = ((512 - size % 512) % 512).toInt()
            val type = header[156].toInt().toChar()
            if (type == 'x' || type == 'L') {
                val data = ByteArray(size.toInt()).also { input.readFully(it) }
                val text = String(data, Charsets.UTF_8)
                longName = if (type == 'L') text.trimEnd('\u0000')
                else Regex("""\d+ path=(.*)\n""").find(text)?.groupValues?.get(1)
            } else {
                val prefix = field(345, 155)
                val name = longName ?: if (prefix.isEmpty()) field(0, 100) else "$prefix/${field(0, 100)}"
                longName = null
                val dest = if (type == '0' || type == '\u0000') keep(name.removePrefix("./")) else null
                val output = dest?.let {
                    val file = File(targetDir, it)
                    check(file.canonicalPath.startsWith(targetDir.canonicalPath + File.separator)) { "Đường dẫn lạ trong file model" }
                    file.parentFile?.mkdirs()
                    file.outputStream()
                }
                try {
                    while (size > 0) {
                        val n = minOf(size, buffer.size.toLong()).toInt()
                        input.readFully(buffer, 0, n)
                        output?.write(buffer, 0, n)
                        size -= n
                    }
                } finally {
                    output?.close()
                }
            }
            input.readFully(buffer, 0, padding)
        }
    }
}
