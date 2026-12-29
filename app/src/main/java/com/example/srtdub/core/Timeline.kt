package com.example.srtdub.core

data class ClipInfo(val turnId: Int, val startMs: Long, val durationMs: Long, val endMs: Long = 0)

data class Placement(
    val turnId: Int,
    val startMs: Long,
    val tempo: Double,
    val outMs: Long,
    /** true = đã phải cắt đuôi vì tăng tốc tối đa vẫn không đủ chỗ */
    val cut: Boolean,
)

object Timeline {
    const val SOFT_TEMPO = 1.25
    const val MAX_TEMPO = 2.0
    private const val GUARD_MS = 40L

    /**
     * Ưu tiên đọc vừa trong khung của câu (tăng tốc nhẹ, tối đa SOFT_TEMPO); chỉ tăng hơn
     * khi sắp đè lên câu sau. Không lượt nào chồng lên mốc bắt đầu của lượt sau.
     */
    fun plan(clips: List<ClipInfo>): List<Placement> {
        val sorted = clips.sortedBy { it.startMs }
        var previousEnd = 0L
        return sorted.mapIndexed { i, clip ->
            val start = maxOf(clip.startMs, previousEnd)
            val boundary = sorted.drop(i + 1).firstOrNull { it.startMs > clip.startMs }?.startMs
            val room = boundary?.let { maxOf(it - start - GUARD_MS, 200L) } ?: Long.MAX_VALUE
            val slot = clip.endMs - start
            var tempo = if (slot > 0) (clip.durationMs.toDouble() / slot).coerceIn(1.0, SOFT_TEMPO) else 1.0
            val needed = clip.durationMs.toDouble() / room
            val cut = needed > MAX_TEMPO
            tempo = maxOf(tempo, minOf(needed, MAX_TEMPO))
            var out = if (tempo > 1.0) Math.ceil(clip.durationMs / tempo).toLong() else clip.durationMs
            if (out > room) out = room
            previousEnd = start + out
            Placement(clip.turnId, start, tempo, out, cut)
        }
    }
}
