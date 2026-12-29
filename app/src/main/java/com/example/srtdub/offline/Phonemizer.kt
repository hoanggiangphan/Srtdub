package com.example.srtdub.offline

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer

/** Cổng C của sea-g2p (Apache-2.0), build thành libsea_g2p_rs.so trong GitHub Actions. */
interface SeaG2p : Library {
    fun sea_g2p_open(dictPath: String): Pointer?
    fun sea_g2p_phonemize(handle: Pointer, text: String, puncNorm: Int): Pointer?
    fun sea_g2p_punc_norm(text: String): Pointer?
    fun sea_g2p_string_free(text: Pointer)
}

class Phonemizer(dictPath: String) {
    private val lib = Native.load(
        "sea_g2p_rs", SeaG2p::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"),
    )
    private val handle = lib.sea_g2p_open(dictPath) ?: error("Không mở được từ điển phát âm")

    private fun take(p: Pointer?): String {
        if (p == null) error("Lỗi bộ phát âm")
        return try { p.getString(0, "UTF-8") } finally { lib.sea_g2p_string_free(p) }
    }

    private val cue = Regex("""\[(cười|thở dài|hắng giọng)]""", RegexOption.IGNORE_CASE)

    /** Giữ thẻ [cười] [thở dài] [hắng giọng] thành token <|emotion_k|> như bản Python. */
    fun phonemize(text: String): String {
        if (!cue.containsMatchIn(text)) return take(lib.sea_g2p_phonemize(handle, text, 1))
        val out = StringBuilder()
        fun add(piece: String) {
            if (piece.isEmpty()) return
            if (out.isNotEmpty() && piece.first() !in ".,!?;:…") out.append(' ')
            out.append(piece)
        }
        var pos = 0
        for (m in cue.findAll(text)) {
            val before = text.substring(pos, m.range.first)
            if (before.isNotBlank()) add(take(lib.sea_g2p_phonemize(handle, before, 0)))
            val k = when (m.groupValues[1].lowercase()) { "cười" -> 1; "thở dài" -> 2; else -> 3 }
            if (out.isNotEmpty()) out.append(' ')
            out.append("<|emotion_$k|>")
            pos = m.range.last + 1
        }
        val rest = text.substring(pos)
        if (rest.isNotBlank()) add(take(lib.sea_g2p_phonemize(handle, rest, 0)))
        return take(lib.sea_g2p_punc_norm(out.toString()))
    }
}
