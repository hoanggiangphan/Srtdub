package com.example.srtdub.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Wav {
    fun isWav(b: ByteArray) = b.size > 44 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF"

    /** Bọc PCM 16-bit mono (model TTS cũ trả về) thành file WAV. */
    fun wrapPcm(pcm: ByteArray, sampleRate: Int): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        h.putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(pcm.size)
        return h.array() + pcm
    }

    /** Đọc thời lượng từ header, không cần FFprobe. */
    fun durationMs(file: File): Long = RandomAccessFile(file, "r").use { f ->
        fun le32() = Integer.reverseBytes(f.readInt()).toLong() and 0xFFFFFFFFL
        fun id() = ByteArray(4).also { f.readFully(it) }.toString(Charsets.US_ASCII)
        f.seek(12)
        var byteRate = 0L
        while (f.filePointer + 8 <= f.length()) {
            val name = id()
            val size = le32()
            val body = f.filePointer
            if (name == "fmt ") {
                f.seek(body + 8)
                byteRate = le32()
            } else if (name == "data" && byteRate > 0) {
                return@use minOf(size, f.length() - body) * 1000 / byteRate
            }
            f.seek(body + size + (size and 1L))
        }
        0L
    }
}
