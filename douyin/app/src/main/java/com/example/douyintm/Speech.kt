package com.example.douyintm

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.example.srtdub.core.SrtLine
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val SENSE =
    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/"
private val MODELS = mapOf(
    "model.int8.onnx" to SENSE + "model.int8.onnx",
    "tokens.txt" to SENSE + "tokens.txt",
    "silero_vad.onnx" to "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
)
private const val RATE = 16_000
private const val WINDOW = 512

/** Tải file về đĩa; chỉ đổi sang tên thật khi đã tải đủ. */
suspend fun fetchFile(
    url: String, target: File, headers: Map<String, String> = emptyMap(), onProgress: (Long) -> Unit,
) = withContext(Dispatchers.IO) {
    val part = File(target.path + ".part")
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 30_000
    connection.readTimeout = 60_000
    headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
    try {
        val code = connection.responseCode
        check(code == 200 || code == 206) { "Tải ${target.name} lỗi HTTP $code" }
        val total = connection.contentLengthLong
        var done = 0L
        connection.inputStream.use { input ->
            part.outputStream().use { output ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    val before = done shr 20
                    done += n
                    check(done < 1L shl 30) { "File quá lớn" }
                    if (done shr 20 != before) onProgress(done shr 20)
                }
            }
        }
        check(total < 0 || done == total) { "Tải ${target.name} bị ngắt giữa chừng" }
        check(part.renameTo(target)) { "Không lưu được ${target.name}" }
    } finally {
        connection.disconnect()
        part.delete()
    }
}

/** Nghe tiếng Trung trong video và trả về từng câu kèm mốc thời gian. */
class Speech(private val context: Context) {
    private val dir = File(context.filesDir, "asr").apply { mkdirs() }

    fun hasModel() = MODELS.keys.all { File(dir, it).exists() }

    suspend fun download(onProgress: (String) -> Unit) {
        for ((name, url) in MODELS) {
            val target = File(dir, name)
            if (!target.exists()) fetchFile(url, target) { onProgress("Đang tải $name: $it MB") }
        }
    }

    suspend fun recognize(video: File, onProgress: (String) -> Unit): List<SrtLine> = withContext(Dispatchers.Default) {
        val pcm = File(context.cacheDir, "speech.pcm")
        val session = FFmpegKit.executeWithArguments(
            arrayOf("-y", "-i", video.path, "-vn", "-ac", "1", "-ar", "$RATE", "-f", "s16le", pcm.path),
        )
        check(ReturnCode.isSuccess(session.returnCode) && pcm.length() > 0) { "Không tách được tiếng từ video" }
        val recognizer = OfflineRecognizer(
            null,
            OfflineRecognizerConfig().apply {
                modelConfig = OfflineModelConfig().apply {
                    senseVoice = OfflineSenseVoiceModelConfig().apply {
                        model = File(dir, "model.int8.onnx").path
                        language = "zh"
                        useInverseTextNormalization = true
                    }
                    tokens = File(dir, "tokens.txt").path
                    numThreads = 4
                }
            },
        )
        val vad = Vad(
            null,
            VadModelConfig().apply {
                sileroVadModelConfig = SileroVadModelConfig().apply {
                    model = File(dir, "silero_vad.onnx").path
                    threshold = 0.5f
                    minSilenceDuration = 0.3f
                    minSpeechDuration = 0.25f
                    windowSize = WINDOW
                    maxSpeechDuration = 8f
                }
                sampleRate = RATE
            },
        )
        val lines = mutableListOf<SrtLine>()
        fun drain() {
            while (!vad.empty()) {
                ensureActive()
                val segment = vad.front()
                val stream = recognizer.createStream()
                stream.acceptWaveform(segment.samples, RATE)
                recognizer.decode(stream)
                val text = recognizer.getResult(stream).text.trim()
                stream.release()
                if (text.any { it.isLetterOrDigit() }) {
                    val start = segment.start * 1000L / RATE
                    val end = start + segment.samples.size * 1000L / RATE
                    lines += SrtLine(lines.size + 1, start, end, text)
                    onProgress("Đã nghe được ${lines.size} câu…")
                }
                vad.pop()
            }
        }
        try {
            DataInputStream(pcm.inputStream().buffered()).use { input ->
                val bytes = ByteArray(WINDOW * 2)
                var left = pcm.length() / bytes.size
                while (left-- > 0) {
                    ensureActive()
                    input.readFully(bytes)
                    val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    vad.acceptWaveform(FloatArray(WINDOW) { shorts.get(it) / 32768f })
                    drain()
                }
            }
            vad.flush()
            drain()
        } finally {
            vad.release()
            recognizer.release()
            pcm.delete()
        }
        lines
    }
}
