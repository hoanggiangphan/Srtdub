package com.example.srtdub.core

object TurnBuilder {
    /** Mỗi dòng phụ đề là một lượt riêng để luôn bắt đầu đúng mốc thời gian của nó. */
    fun build(lines: List<SrtLine>): List<Turn> = lines.map { Turn(listOf(it)) }
}
