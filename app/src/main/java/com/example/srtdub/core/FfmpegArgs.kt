package com.example.srtdub.core

import java.util.Locale

/**
 * Chỉ dùng filter (không dùng -ac/-ar) để chạy được cả FFmpeg 6 lẫn 8.
 * Mọi số thập phân phải dùng Locale.US (máy tiếng Việt dùng dấu phẩy).
 */
object FfmpegArgs {
    private fun num(v: Double) = String.format(Locale.US, "%.4f", v)
    private const val MONO = "aformat=sample_fmts=s16:sample_rates=44100:channel_layouts=mono"

    private const val EDGE = "silenceremove=start_periods=1:start_threshold=-50dB:start_silence=0.06"
    private const val TRIM = "$EDGE,areverse,$EDGE,areverse," +
        "silenceremove=stop_periods=-1:stop_duration=0.4:stop_threshold=-50dB:stop_silence=0.2"

    /** Bước 1: cắt lặng đầu/cuối và rút ngắn khoảng nghỉ dài. */
    fun trim(input: String, output: String) = listOf(
        "-y", "-i", input, "-af", "$TRIM,$MONO", "-c:a", "pcm_s16le", output,
    )

    /** Bước 2: cân bằng âm lượng. Đệm lên tối thiểu 3 giây để loudnorm đo được câu ngắn. */
    fun normalize(input: String, output: String, durationMs: Long) = listOf(
        "-y", "-i", input,
        "-af", "apad=pad_dur=0.3,apad=whole_dur=3,loudnorm=I=-16:TP=-1.5:LRA=8," +
            "atrim=duration=${num(durationMs / 1000.0)},$MONO",
        "-c:a", "pcm_s16le", output,
    )

    data class MixInput(val path: String, val delayMs: Long, val tempo: Double = 1.0, val cutMs: Long? = null)

    private fun graph(inputs: List<MixInput>, tail: String): String {
        val chains = inputs.mapIndexed { i, c ->
            val f = mutableListOf<String>()
            if (c.tempo > 1.001) f += "atempo=${num(c.tempo)}"
            c.cutMs?.let {
                val sec = it / 1000.0
                f += "atrim=duration=${num(sec)}"
                f += "afade=t=out:st=${num(maxOf(sec - 0.08, 0.0))}:d=0.08"
            }
            f += "adelay=${c.delayMs}:all=1"
            "[$i:a]${f.joinToString(",")}[a$i]"
        }
        val labels = inputs.indices.joinToString("") { "[a$it]" }
        return chains.joinToString(";") +
            ";${labels}amix=inputs=${inputs.size}:duration=longest:normalize=0,$tail[out]"
    }

    /** Giữ nguyên hình, giảm tiếng gốc còn [originalVolume] rồi trộn thuyết minh vào. */
    fun muxVideo(video: String, dub: String, output: String, originalVolume: Double, hasAudio: Boolean): List<String> {
        val audio = if (hasAudio) listOf(
            "-filter_complex",
            "[0:a:0]volume=${num(originalVolume)},aformat=sample_rates=44100:channel_layouts=stereo[o];" +
                "[o][1:a]amix=inputs=2:duration=longest:normalize=0,alimiter=limit=0.95:level=false[a]",
            "-map", "0:v:0", "-map", "[a]",
        ) else listOf("-map", "0:v:0", "-map", "1:a:0")
        return listOf("-y", "-i", video, "-i", dub) + audio +
            listOf("-c:v", "copy", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", output)
    }

    /** Trộn một nhóm đoạn thành WAV trung gian. */
    fun mixWav(inputs: List<MixInput>, output: String): List<String> =
        listOf("-y") + inputs.flatMap { listOf("-i", it.path) } + listOf(
            "-filter_complex", graph(inputs, MONO), "-map", "[out]", "-c:a", "pcm_s16le", output,
        )

    /** Trộn lần cuối, xuất MP3 192 kbps, 44.1 kHz, stereo. */
    fun mixMp3(inputs: List<MixInput>, output: String, minTotalMs: Long = 0): List<String> {
        val pad = if (minTotalMs > 0) "apad=whole_dur=${num(minTotalMs / 1000.0)}," else ""
        val tail = pad + "aformat=sample_rates=44100:channel_layouts=stereo"
        return listOf("-y") + inputs.flatMap { listOf("-i", it.path) } + listOf(
            "-filter_complex", graph(inputs, tail), "-map", "[out]",
            "-c:a", "libmp3lame", "-b:a", "192k", output,
        )
    }
}
