package com.example.vieneutest

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONArray
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.text.Normalizer

const val VIETVOICE_URL = "https://huggingface.co/nguyenvulebinh/VietVoice-TTS/resolve/main/model-bin.pt"
private val GRAPHS = listOf("preprocess.onnx", "transformer.onnx", "decode.onnx")
private const val RATE = 24000
private const val HOP = 256

fun vietVoiceDir(context: Context) = File(context.filesDir, "vietvoice").apply { mkdirs() }
fun hasVietVoice(context: Context) = File(vietVoiceDir(context), "done").exists()

fun installVietVoice(context: Context, archive: File) {
    val dir = vietVoiceDir(context)
    untar(archive, dir) { name ->
        val base = name.substringAfterLast('/')
        when {
            GRAPHS.any { base.endsWith(it) } -> GRAPHS.first { base.endsWith(it) }
            base == "vocab.txt" || base == "audio_metadata.json" -> base
            name.startsWith("cleaned_audios/") -> name
            else -> null
        }
    }
    check((GRAPHS + "vocab.txt" + "audio_metadata.json").all { File(dir, it).exists() }) { "File model thiếu thành phần" }
    File(dir, "done").writeText("ok")
    archive.delete()
}

class Sample(val file: File, val text: String, val gender: String, val area: String, val emotion: String, val group: String) {
    val label get() = listOf(
        mapOf("male" to "Nam", "female" to "Nữ")[gender] ?: gender,
        mapOf("southern" to "miền Nam", "northern" to "miền Bắc", "central" to "miền Trung")[area] ?: area,
        emotion, group, file.nameWithoutExtension.takeLast(6),
    ).joinToString(" · ")
}

fun vietVoiceSamples(context: Context): List<Sample> {
    val dir = vietVoiceDir(context)
    val array = JSONArray(File(dir, "audio_metadata.json").readText())
    return (0 until array.length()).map {
        val o = array.getJSONObject(it)
        Sample(
            File(dir, "cleaned_audios/" + o.getString("file_name")), o.getString("text"),
            o.optString("gender"), o.optString("area"), o.optString("emotion"), o.optString("group"),
        )
    }
}

/** Chuyển từ vietvoicetts/core (mã nguồn giấy phép MIT của Nguyen Binh). */
class VietVoiceEngine(context: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private val dir = vietVoiceDir(context)
    private val options = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads((Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4))
    }
    private val sessions = GRAPHS.map { env.createSession(File(dir, it).path, options) }
    private val vocab = File(dir, "vocab.txt").readLines().withIndex().associate { it.value to it.index }

    private val letters = "abcdefghijklmnopqrstuvwxyz"
    private val vietnamese = "àáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệđìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳỵỷỹý"
    private val valid = (letters + letters.uppercase() + "0123456789" + vietnamese + vietnamese.uppercase() + " .,!?'@\$%&/:;()").toSet()

    private fun clean(raw: String): String {
        var t = Normalizer.normalize(raw, Normalizer.Form.NFC).replace('\n', ' ')
        t = t.map { if (it in valid) it else ' ' }.joinToString("").trim()
        t = t.replace(Regex("[;:()]"), ",").replace(Regex("\\.+"), ".").replace(Regex(",+"), ",").replace(Regex("\\s+"), " ")
        return if (t.isNotEmpty() && t.last() !in ".?!,") "$t." else t
    }

    private fun length(t: String) = t.toByteArray().size + 3 * Regex(".,?!:").findAll(t).count()

    private fun split(text: String, max: Int): List<String> {
        val out = mutableListOf<String>()
        for (word in text.split(' ')) {
            val last = out.lastOrNull()
            if (last != null && last.length + word.length < max && last.last() !in ".?!") out[out.lastIndex] = "$last $word"
            else out.add(word)
        }
        return out
    }

    /** Trả về sóng âm 24 kHz trong khoảng -1..1. */
    fun infer(text: String, refFile: File, refText: String, onStep: (String) -> Unit, checkActive: () -> Unit): FloatArray {
        val ref = decodeMono(refFile, RATE)
        val mean = ref.fold(0.0) { a, s -> a + s } / ref.size
        val peak = ref.maxOf { Math.abs(it - mean) }
        val audio = ShortArray(ref.size) { ((ref[it] - mean) * (if (peak > 0) 29491.0 / peak else 1.0)).toInt().toShort() }
        val prompt = clean(refText)
        val refSeconds = audio.size.toDouble() / RATE
        check(refSeconds < 13) { "Đoạn giọng mẫu dài quá, hãy dùng đoạn 3–8 giây" }
        val speakingRate = length(prompt) / refSeconds
        val maxChars = (speakingRate * (15 - refSeconds - 1)).toInt().coerceAtLeast(20)
        val chunks = split(clean(text), maxChars)
        val parts = chunks.mapIndexed { n, chunk ->
            checkActive()
            val seconds = maxOf(length(chunk) / speakingRate, 1.0)
            val frames = (audio.size / HOP + 1) + ((seconds * RATE).toInt() / HOP + 1)
            chunkAudio(audio, prompt + chunk, frames.toLong(), { onStep("Đoạn ${n + 1}/${chunks.size}: $it") }, checkActive)
        }
        val all = FloatArray(parts.sumOf { it.size })
        var at = 0
        parts.forEach { it.copyInto(all, at); at += it.size }
        return all
    }

    private fun chunkAudio(
        audio: ShortArray, text: String, frames: Long, onStep: (String) -> Unit, checkActive: () -> Unit,
    ): FloatArray {
        val (preprocess, transformer, decode) = sessions
        val ids = text.map { vocab[it.toString()] ?: 0 }.toIntArray()
        val shorts = ByteBuffer.allocateDirect(audio.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        shorts.put(audio).rewind()
        val audioT = OnnxTensor.createTensor(env, shorts, longArrayOf(1, 1, audio.size.toLong()))
        val idsT = OnnxTensor.createTensor(env, IntBuffer.wrap(ids), longArrayOf(1, ids.size.toLong()))
        val framesT = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(frames)), longArrayOf(1))
        val stepT = OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(0)), longArrayOf(1))

        fun names(s: OrtSession) = s.inputNames.toList()
        val pre = names(preprocess)
        val prepared = preprocess.run(mapOf(pre[0] to audioT, pre[1] to idsT, pre[2] to framesT))
        val tr = names(transformer)
        var previous: OrtSession.Result? = null
        var noise = prepared.get(0) as OnnxTensor
        var step: OnnxTensor = stepT
        try {
            for (i in 0 until 31) {
                checkActive()
                onStep("bước ${i + 1}/31")
                val inputs = HashMap<String, OnnxTensor>()
                inputs[tr[0]] = noise
                for (k in 1..6) inputs[tr[k]] = prepared.get(k) as OnnxTensor
                inputs[tr[7]] = step
                val result = transformer.run(inputs)
                previous?.close()
                previous = result
                noise = result.get(0) as OnnxTensor
                step = result.get(1) as OnnxTensor
            }
            val dec = names(decode)
            return decode.run(mapOf(dec[0] to noise, dec[1] to prepared.get(7) as OnnxTensor)).use { out ->
                val t = out.get(0) as OnnxTensor
                if (t.info.type == OnnxJavaType.INT16) {
                    val b = t.shortBuffer
                    FloatArray(b.remaining()) { b.get() / 32768f }
                } else {
                    val b = t.floatBuffer
                    FloatArray(b.remaining()) { b.get() }
                }
            }
        } finally {
            previous?.close()
            prepared.close()
            listOf(audioT, idsT, framesT, stepT).forEach { it.close() }
        }
    }
}
