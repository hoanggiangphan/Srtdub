package com.example.srtdub.audio

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.example.srtdub.core.ClipInfo
import com.example.srtdub.core.FfmpegArgs
import com.example.srtdub.core.Placement
import com.example.srtdub.core.Timeline
import com.example.srtdub.core.Wav
import com.example.srtdub.data.sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

class AudioPipeline(context: Context) {
    private val cache = File(context.filesDir, "segments").apply { mkdirs() }
    private val work = File(context.cacheDir, "mix")

    /** Khóa cache phụ thuộc mọi thứ ảnh hưởng tới giọng đọc: đổi cái gì là chỉ đoạn đó tạo lại. */
    fun key(model: String, voice: String, style: String, text: String) =
        sha256(listOf(model, voice, style, text).joinToString("\u0001"))

    private fun rawFile(key: String) = File(cache, "$key.wav")
    fun processedFile(key: String) = File(cache, "$key.clean.wav")
    fun hasRaw(key: String) = rawFile(key).exists()
    fun isReady(key: String) = processedFile(key).exists()

    fun delete(key: String) {
        rawFile(key).delete()
        processedFile(key).delete()
    }

    fun clearCache() {
        cache.listFiles()?.forEach { it.delete() }
    }

    fun saveRaw(key: String, wav: ByteArray) {
        val tmp = File(cache, "$key.tmp")
        tmp.writeBytes(wav)
        check(tmp.renameTo(rawFile(key))) { "Không ghi được cache" }
    }

    /** Cắt lặng + loudnorm. Kết quả được cache bên cạnh file gốc. */
    suspend fun process(key: String): File = withContext(Dispatchers.IO) {
        val out = processedFile(key)
        if (out.exists()) return@withContext out
        val trimmed = File(cache, "$key.trim.wav")
        val partial = File(cache, "$key.part.wav")
        ffmpeg(FfmpegArgs.trim(rawFile(key).path, trimmed.path))
        // Giọng quá nhỏ có thể bị cắt sạch: khi đó giữ bản gốc.
        val source = if (Wav.durationMs(trimmed) >= 100) trimmed else rawFile(key)
        ffmpeg(FfmpegArgs.normalize(source.path, partial.path, Wav.durationMs(source)))
        trimmed.delete()
        check(partial.renameTo(out)) { "Không ghi được cache" }
        out
    }

    data class Segment(val turnId: Int, val startMs: Long, val endMs: Long, val key: String)

    /**
     * Trộn theo từng nhóm 24 đoạn (mỗi nhóm tính mốc từ đầu nhóm) rồi trộn các nhóm lại,
     * tránh mở hàng trăm file cùng lúc.
     */
    suspend fun export(
        segments: List<Segment>,
        minTotalMs: Long,
        onProgress: (String) -> Unit,
    ): Pair<File, List<Placement>> = withContext(Dispatchers.IO) {
        work.deleteRecursively()
        work.mkdirs()
        val files = HashMap<Int, File>()
        val clips = segments.map {
            val f = process(it.key)
            files[it.turnId] = f
            ClipInfo(it.turnId, it.startMs, Wav.durationMs(f), it.endMs)
        }
        val plan = Timeline.plan(clips)
        val groups = plan.chunked(24)
        val mixed = groups.mapIndexed { n, group ->
            ensureActive()
            onProgress("Đang ghép nhóm ${n + 1}/${groups.size}")
            val base = group.first().startMs
            val out = File(work, "group$n.wav")
            ffmpeg(FfmpegArgs.mixWav(group.map {
                FfmpegArgs.MixInput(
                    files.getValue(it.turnId).path, it.startMs - base, it.tempo,
                    if (it.cut) it.outMs else null,
                )
            }, out.path))
            FfmpegArgs.MixInput(out.path, base)
        }
        ensureActive()
        onProgress("Đang xuất MP3…")
        val mp3 = File(work, "dub.mp3")
        ffmpeg(FfmpegArgs.mixMp3(mixed, mp3.path, minTotalMs))
        mp3 to plan
    }

    /** Ghép thuyết minh vào video, trả về file MP4 tạm. */
    suspend fun mux(video: File, dub: File, originalVolume: Double, hasAudio: Boolean): File =
        withContext(Dispatchers.IO) {
            val out = File(work, "video.mp4")
            ffmpeg(FfmpegArgs.muxVideo(video.path, dub.path, out.path, originalVolume, hasAudio))
            out
        }

    private fun ffmpeg(args: List<String>) {
        val session = FFmpegKit.executeWithArguments(args.toTypedArray())
        if (!ReturnCode.isSuccess(session.returnCode)) {
            error("FFmpeg lỗi: " + session.allLogsAsString.takeLast(600))
        }
    }
}
