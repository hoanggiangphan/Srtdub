package com.example.srtdub.core

object TurnBuilder {
    const val MERGE_GAP_MS = 1200L
    /** Giới hạn độ dài lượt gộp để không bị lệch mốc thời gian quá nhiều. */
    private const val MAX_CHARS = 400
    private const val MAX_SPAN_MS = 20_000L

    fun build(lines: List<SrtLine>): List<Turn> {
        val groups = mutableListOf<MutableList<SrtLine>>()
        for (line in lines) {
            val group = groups.lastOrNull()
            if (group != null && canMerge(Turn(group), line)) group += line
            else groups += mutableListOf(line)
        }
        return groups.map { Turn(it.toList()) }
    }

    private fun canMerge(turn: Turn, next: SrtLine): Boolean =
        !next.noMerge &&
            next.role == turn.role &&
            next.startMs - turn.endMs < MERGE_GAP_MS &&
            (next.style.isBlank() || next.style.trim() == turn.style) &&
            turn.text.length + next.text.length <= MAX_CHARS &&
            next.endMs - turn.startMs <= MAX_SPAN_MS
}
