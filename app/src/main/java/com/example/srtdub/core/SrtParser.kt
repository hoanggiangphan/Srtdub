package com.example.srtdub.core

object SrtParser {
    private val time = Regex(
        """(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})"""
    )
    private val markup = Regex("""</?(i|b|u|font)(\s[^>]*)?>|\{\\[^}]*\}""", RegexOption.IGNORE_CASE)
    private val speaker = Regex("""^\s*(?:\[(nam|nữ)\]\s*:?|(nam|nữ)\s*:)\s*""", RegexOption.IGNORE_CASE)

    fun decode(bytes: ByteArray): String {
        fun at(i: Int) = bytes[i].toInt() and 0xFF
        return when {
            bytes.size >= 2 && at(0) == 0xFF && at(1) == 0xFE -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && at(0) == 0xFE && at(1) == 0xFF -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        }
    }

    fun parse(content: String): List<SrtLine> {
        val rows = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val timeRows = rows.indices.filter { time.containsMatchIn(rows[it]) }
        val result = mutableListOf<SrtLine>()
        timeRows.forEachIndexed { n, row ->
            val g = time.find(rows[row])!!.groupValues
            fun ms(o: Int) = g[o].toLong() * 3_600_000 + g[o + 1].toLong() * 60_000 +
                g[o + 2].toLong() * 1_000 + g[o + 3].padEnd(3, '0').toLong()

            var end = if (n + 1 < timeRows.size) timeRows[n + 1] else rows.size
            // Bỏ số thứ tự của cue kế tiếp
            if (n + 1 < timeRows.size && end - 1 > row && rows[end - 1].trim().toIntOrNull() != null) end--

            var text = rows.subList(row + 1, end)
                .map { it.trim() }.filter { it.isNotEmpty() }
                .joinToString(" ")
                .replace(markup, "")
                .trim()
            var role = Role.FEMALE
            speaker.find(text)?.let { m ->
                val name = m.groupValues[1].ifEmpty { m.groupValues[2] }
                role = if (name.equals("nam", ignoreCase = true)) Role.MALE else Role.FEMALE
                text = text.substring(m.range.last + 1).trim()
            }
            if (text.isNotEmpty()) result += SrtLine(0, ms(1), ms(5), text, role)
        }
        return result.sortedBy { it.startMs }.mapIndexed { i, l -> l.copy(index = i + 1) }
    }
}
