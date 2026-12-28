package com.example.srtdub.core

data class ClipInfo(val turnId: Int, val startMs: Long, val durationMs: Long)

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

    /** Đảm bảo không lượt nào chồng lên mốc bắt đầu của lượt sau. */
    fun plan(clips: List<ClipInfo>): List<Placement> {
        val sorted = clips.sortedBy { it.startMs }
        var previousEnd = 0L
        return sorted.mapIndexed { i, clip ->
            val start = maxOf(clip.startMs, previousEnd)
            val boundary = sorted.drop(i + 1).firstOrNull { it.startMs > clip.startMs }?.startMs
            val room = boundary?.let { maxOf(it - start - GUARD_MS, 200L) } ?: Long.MAX_VALUE
            var tempo = 1.0
            var out = clip.durationMs
            var cut = false
            if (clip.durationMs > room) {
                val needed = clip.durationMs.toDouble() / room
                tempo = minOf(needed, MAX_TEMPO)
                cut = needed > MAX_TEMPO
                out = if (cut) room else minOf(Math.ceil(clip.durationMs / tempo).toLong(), room)
            }
            previousEnd = start + out
            Placement(clip.turnId, start, tempo, out, cut)
        }
    }
}
