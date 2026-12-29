package com.example.vieneutest

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

/** Giải mã wav/mp3/m4a thành mono 16-bit ở đúng tần số yêu cầu. */
fun decodeMono(file: File, targetRate: Int, maxSeconds: Int = 30): ShortArray {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var floatPcm = false
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        val samples = ArrayList<Float>()
        var inputDone = false
        var idle = 0
        while (idle < 500 && samples.size < rate * maxSeconds) {
            if (!inputDone) {
                val i = decoder.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val o = decoder.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = decoder.outputFormat
                rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            } else if (o >= 0) {
                idle = 0
                val buf = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                val frame = (if (floatPcm) 4 else 2) * channels
                while (buf.remaining() >= frame) {
                    var sum = 0f
                    repeat(channels) { sum += if (floatPcm) buf.float * 32767f else buf.short.toFloat() }
                    samples.add(sum / channels)
                }
                decoder.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } else idle++
        }
        check(samples.isNotEmpty()) { "Không đọc được file âm thanh" }
        val length = (samples.size.toLong() * targetRate / rate).toInt()
        return ShortArray(length) { i ->
            val pos = i.toDouble() * rate / targetRate
            val a = pos.toInt().coerceAtMost(samples.size - 1)
            val b = (a + 1).coerceAtMost(samples.size - 1)
            val v = samples[a] + (samples[b] - samples[a]) * (pos - a).toFloat()
            v.coerceIn(-32768f, 32767f).toInt().toShort()
        }
    } finally {
        codec?.release()
        extractor.release()
    }
}
