package com.example.srtdub.core

import java.text.Normalizer

/** Chèn thẻ tiếng cười / thở dài / hắng giọng mà giọng VieNeu đọc được. */
object EmotionTags {
    val NAMES = listOf("cười", "thở dài", "hắng giọng")
    private val existing = Regex("""\[(cười|thở dài|hắng giọng)]\s*""", RegexOption.IGNORE_CASE)

    private fun words(list: String) = Regex("""(?<!\p{L})($list)(?!\p{L})""", RegexOption.IGNORE_CASE)

    private val rules = listOf(
        "cười" to words("(ha|hi|he|hô|hí)([ -]?(ha|hi|he|hô|hí))+|mắc cười|buồn cười|cười chết|vui quá"),
        "thở dài" to words("ha+i+z+|ha+z+|hầy+|thôi kệ|chán quá|mệt quá|hết cách|buồn quá|tiếc quá"),
        "hắng giọng" to words("e hèm|ahem|khụ khụ"),
    )

    fun has(text: String) = existing.containsMatchIn(text)

    fun remove(text: String) = text.replace(existing, "").trim()

    /** Đoán theo từ khóa, dùng khi không có Gemini API key. */
    fun guess(text: String): String? {
        val t = Normalizer.normalize(text, Normalizer.Form.NFC)
        return rules.firstOrNull { it.second.containsMatchIn(t) }?.first
    }

    fun add(text: String, tag: String) = if (tag in NAMES && !has(text)) "[$tag] $text" else text
}
