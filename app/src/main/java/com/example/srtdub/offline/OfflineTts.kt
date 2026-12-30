package com.example.srtdub.offline

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class Speed(val label: String, val steps: Int, val sway: Double, val cfg: Float) {
    TURBO("Siêu nhanh", 6, -1.0, 1f),
    FAST("Nhanh", 8, -1.0, 3f),
    FINE("Kỹ", 16, 0.0, 3f),
}

private const val BASE = "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Nano/resolve/main/"
private val FILES = listOf(
    "text_encoder.onnx", "duration_predictor.onnx", "vector_estimator.onnx",
    "codec_decoder.onnx", "config.json", "constants.npz",
)

/** Giọng đọc VieNeu-TTS v3 Nano chạy hoàn toàn trên máy. */
class OfflineTts(private val context: Context) {
    private val dir = File(context.filesDir, "nano").apply { mkdirs() }
    private var loaded: Pair<Phonemizer, NanoEngine>? = null

    private val presets: List<Voice> by lazy {
        parseVoices(context.assets.open("voices.json").bufferedReader().use { it.readText() })
    }
    private val cloneDir = File(context.filesDir, "voices").apply { mkdirs() }

    fun clonedNames(): List<String> = cloneDir.listFiles { f -> f.extension == "voice" }
        .orEmpty().map { it.nameWithoutExtension }.sorted()

    fun voiceNames(): List<String> = clonedNames() + presets.map { it.name }

    private fun cloneFile(name: String) = File(cloneDir, "$name.voice")

    /** Dấu vân tay của giọng: clone lại cùng tên thì các đoạn cũ được tạo lại. */
    fun voiceId(name: String): String {
        val file = cloneFile(name)
        return if (file.exists()) "$name@${file.lastModified()}" else name
    }

    private fun voice(name: String): Voice {
        val file = cloneFile(name)
        if (!file.exists()) return presets.firstOrNull { it.name == name } ?: error("Không còn giọng \"$name\"")
        val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val speaker = FloatArray(192).also { b.get(it) }
        return Voice(name, "clone", speaker, FloatArray(b.remaining()).also { b.get(it) })
    }

    fun deleteClone(name: String) {
        cloneFile(name).delete()
    }

    /** Tạo và lưu giọng mới từ file ghi âm; trả về tên đã lưu. */
    suspend fun clone(rawName: String, audio: File, onProgress: (String) -> Unit): String {
        check(hasModel()) { "Hãy tải model giọng trước" }
        fetch(CLONE_FILES, onProgress)
        onProgress("Đang phân tích giọng…")
        return withContext(Dispatchers.Default) {
            val name = "★ " + rawName.replace(Regex("""[\\/:*?"<>|]"""), " ").trim().take(30).ifEmpty { "Giọng của tôi" }
            val (speaker, style) = VoiceCloner(dir, context.cacheDir).enroll(audio)
            val b = ByteBuffer.allocate((speaker.size + style.size) * 4).order(ByteOrder.LITTLE_ENDIAN)
            speaker.forEach { b.putFloat(it) }
            style.forEach { b.putFloat(it) }
            cloneFile(name).writeBytes(b.array())
            name
        }
    }

    fun hasModel() = FILES.all { File(dir, it).exists() }

    suspend fun download(onProgress: (String) -> Unit) = fetch(FILES, onProgress)

    private suspend fun fetch(names: List<String>, onProgress: (String) -> Unit) = withContext(Dispatchers.IO) {
        for (name in names) {
            val target = File(dir, name)
            if (target.exists()) continue
            val part = File(dir, "$name.part")
            val connection = URL(BASE + name).openConnection() as HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            try {
                check(connection.responseCode == 200) { "Tải $name lỗi HTTP ${connection.responseCode}" }
                val total = connection.contentLengthLong
                var done = 0L
                var shown = 0L
                connection.inputStream.use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            if (done - shown > 1_000_000) {
                                shown = done
                                onProgress("Đang tải $name: ${done / 1_000_000} / ${total / 1_000_000} MB")
                            }
                        }
                    }
                }
                check(total < 0 || done == total) { "Tải chưa đủ, hãy thử lại" }
                check(part.renameTo(target)) { "Không lưu được $name" }
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun models(): Pair<Phonemizer, NanoEngine> = loaded ?: run {
        val dict = File(context.filesDir, "sea_g2p.bin")
        if (!dict.exists()) {
            val part = File(dict.path + ".part")
            context.assets.open("sea_g2p.bin").use { i -> part.outputStream().use { i.copyTo(it) } }
            check(part.renameTo(dict))
        }
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        (Phonemizer(dict.path) to NanoEngine(dir, threads)).also { loaded = it }
    }

    /** Trả về file WAV 24 kHz mono. */
    suspend fun synthesize(text: String, voiceName: String, speed: Speed, pace: Double): ByteArray =
        withContext(Dispatchers.Default) {
            check(hasModel()) { "Chưa tải model offline. Mở Cài đặt và bấm Tải model." }
            val (phonemizer, engine) = models()
            val voice = voice(voiceName)
            val parts = chunks(prepare(text)).map {
                ensureActive()
                engine.infer(phonemizer.phonemize(it), voice, speed.steps, speed.sway, speed.cfg, pace)
            }
            val gap = 3600
            val all = FloatArray(parts.sumOf { it.size } + gap * maxOf(0, parts.size - 1))
            var at = 0
            parts.forEach { it.copyInto(all, at); at += it.size + gap }
            wav(all)
        }

    /** Đổi thẻ kiểu Gemini sang thẻ VieNeu, bỏ các thẻ khác. */
    private fun prepare(text: String) = text
        .replace("<sigh>", "[thở dài]")
        .replace("<short pause>", ",")
        .replace(Regex("<[^>]*>"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Model chỉ tạo tối đa khoảng 15 giây mỗi lần nên chia đoạn ngắn. */
    private fun chunks(text: String): List<String> =
        text.split(Regex("""(?<=[.!?…])\s+""")).filter { it.isNotBlank() }.flatMap { sentence ->
            val out = mutableListOf<String>()
            for (word in sentence.split(' ')) {
                if (out.isNotEmpty() && out.last().length + word.length < 140) out[out.lastIndex] = "${out.last()} $word"
                else out.add(word)
            }
            out
        }

    private fun wav(samples: FloatArray): ByteArray {
        val b = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(24000).putInt(48000).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(samples.size * 2)
        // Model có lúc vượt quá biên độ tối đa: hạ nhỏ cả đoạn thay vì cắt đỉnh (gây rè)
        var peak = 0f
        for (s in samples) peak = maxOf(peak, kotlin.math.abs(s))
        val gain = if (peak > 0.9f) 0.9f / peak else 1f
        samples.forEach { b.putShort((it * gain * 32767).toInt().toShort()) }
        return b.array()
    }
}
