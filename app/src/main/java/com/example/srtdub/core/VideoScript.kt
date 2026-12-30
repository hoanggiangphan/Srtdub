package com.example.srtdub.core

object VideoScript {
    /** Nhận "mm:ss.s", "hh:mm:ss,sss" hoặc số giây; trả về mili giây, null nếu không đọc được. */
    fun parseTime(value: String): Long? {
        val parts = value.trim().removeSuffix("s").replace(',', '.').split(':')
        if (parts.size > 3) return null
        var seconds = 0.0
        for (part in parts) {
            val n = part.toDoubleOrNull() ?: return null
            if (n < 0 || n.isNaN() || n.isInfinite()) return null
            seconds = seconds * 60 + n
        }
        return (seconds * 1000).toLong()
    }

    /**
     * Gemini có lúc tính mốc từ đầu đoạn cắt thay vì đầu video. Nếu mọi câu đều nằm trước
     * điểm bắt đầu của đoạn thì cộng thêm điểm bắt đầu; câu nằm ngoài đoạn thì bỏ.
     */
    fun place(lines: List<SrtLine>, fromMs: Long, toMs: Long): List<SrtLine> {
        val relative = fromMs > 0 && lines.isNotEmpty() && lines.all { it.startMs < fromMs - 1000 }
        val shifted = if (relative) lines.map { it.copy(startMs = it.startMs + fromMs, endMs = it.endMs + fromMs) } else lines
        return shifted.filter { it.startMs >= fromMs && it.startMs < toMs }
    }
}
