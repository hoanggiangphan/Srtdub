package com.example.srtdub.core

enum class Role(val label: String) { MALE("Nam"), FEMALE("Nữ") }

data class SrtLine(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val role: Role = Role.FEMALE,
    /** Ghi chú cảm xúc riêng, ví dụ: "buồn, nói nhỏ" */
    val style: String = "",
    /** true = luôn bắt đầu lượt mới, không gộp với dòng trước */
    val noMerge: Boolean = false,
)

/** Một lượt thoại = một lần gọi TTS. */
data class Turn(val lines: List<SrtLine>) {
    val id: Int get() = lines.first().index
    val role: Role get() = lines.first().role
    val startMs: Long get() = lines.first().startMs
    val endMs: Long get() = lines.maxOf { it.endMs }
    val text: String get() = lines.joinToString(" ") { it.text.trim() }.trim()
    val style: String get() = lines.firstOrNull { it.style.isNotBlank() }?.style?.trim().orEmpty()
}
