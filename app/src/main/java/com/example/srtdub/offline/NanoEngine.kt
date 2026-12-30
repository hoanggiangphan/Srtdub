package com.example.srtdub.offline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.util.Half
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt

class Voice(val name: String, val description: String, val speaker: FloatArray, val style: FloatArray)

fun parseVoices(json: String): List<Voice> {
    val presets = JSONObject(json).getJSONObject("presets")
    return presets.keys().asSequence().map { name ->
        val v = presets.getJSONObject(name)
        val spk = v.getJSONArray("speaker_emb")
        val style = v.getJSONArray("style")
        val flat = ArrayList<Float>(50 * 256)
        for (i in 0 until style.length()) {
            val row = style.getJSONArray(i)
            for (j in 0 until row.length()) flat.add(row.getDouble(j).toFloat())
        }
        Voice(
            name, v.optString("description"),
            FloatArray(spk.length()) { spk.getDouble(it).toFloat() }, flat.toFloatArray(),
        )
    }.toList()
}

/** Đọc một mảng số thực trong file .npz của numpy. */
internal fun readNpy(zip: ZipFile, name: String): FloatArray {
    val entry = zip.getEntry("$name.npy") ?: error("Thiếu $name trong constants.npz")
    val bytes = zip.getInputStream(entry).use { it.readBytes() }
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val v1 = bytes[6].toInt() == 1
    val headerLen = if (v1) buf.getShort(8).toInt() and 0xFFFF else buf.getInt(8)
    val start = (if (v1) 10 else 12) + headerLen
    val header = String(bytes, if (v1) 10 else 12, headerLen, Charsets.US_ASCII)
    buf.position(start)
    return when {
        "<f4" in header -> FloatArray((bytes.size - start) / 4) { buf.float }
        "<f8" in header -> FloatArray((bytes.size - start) / 8) { buf.double.toFloat() }
        "<f2" in header -> FloatArray((bytes.size - start) / 2) { Half.toFloat(buf.short) }
        else -> error("Kiểu số chưa hỗ trợ: $header")
    }
}

/** Chuyển từ vieneu/v3nano.py (Apache-2.0). */
class NanoEngine(private val dir: File, threads: Int) {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(threads)
        setInterOpNumThreads(1)
    }
    private fun session(name: String) = env.createSession(File(dir, name).path, options)
    private val textEncoder = session("text_encoder.onnx")
    private val duration = session("duration_predictor.onnx")
    private val estimator = session("vector_estimator.onnx")
    private val decoder = session("codec_decoder.onnx")

    private val config = JSONObject(File(dir, "config.json").readText())
    private val vocab = config.getJSONObject("vocab")
    private val emotions = config.optJSONObject("emotion_tags")
    private val bos = config.getLong("bos_id")
    private val eos = config.getLong("eos_id")
    private val pad = config.getLong("pad_id")
    private val fps = config.optDouble("flow_fps", 24000.0 / 256 / 6)

    private val nullSpeaker: FloatArray
    private val nullStyle: FloatArray

    init {
        ZipFile(File(dir, "constants.npz")).use {
            nullSpeaker = readNpy(it, "null_spk")
            nullStyle = readNpy(it, "null_style")
        }
    }

    private fun floats(data: FloatArray, vararg shape: Long) =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun styleTensor(data: FloatArray) = floats(data, 1, (data.size / 256).toLong(), 256)

    private class Output(val data: FloatArray, val shape: LongArray)

    private fun run(session: OrtSession, inputs: Map<String, OnnxTensor>): Output =
        session.run(inputs).use { result ->
            val t = result.get(0) as OnnxTensor
            val buf = t.floatBuffer
            Output(FloatArray(buf.remaining()).also { buf.get(it) }, t.info.shape)
        }

    private fun ids(phones: String): LongArray {
        var s = phones
        emotions?.keys()?.forEach { tag -> s = s.replace(tag, emotions.getString(tag)) }
        val out = mutableListOf(bos)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val ch = String(Character.toChars(cp))
            if (vocab.has(ch)) out += vocab.getLong(ch)
            i += Character.charCount(cp)
        }
        out += eos
        return out.toLongArray()
    }

    /** Trả về sóng âm 24 kHz. */
    fun infer(phones: String, voice: Voice, steps: Int, sway: Double, cfg: Float = 3f, pace: Double = 1.0): FloatArray {
        val idArray = ids(phones)
        val idTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(idArray), longArrayOf(1, idArray.size.toLong()))
        val mask = OnnxTensor.createTensor(env, arrayOf(BooleanArray(idArray.size) { idArray[it] != pad }))
        val speaker = floats(voice.speaker, 1, voice.speaker.size.toLong())
        val style = styleTensor(voice.style)

        val context = run(textEncoder, mapOf("ids" to idTensor, "style" to style))
        val ctx = floats(context.data, *context.shape)
        val logSeconds = run(duration, mapOf("ctx" to ctx, "ctx_mask" to mask, "spk" to speaker)).data[0]
        // pace > 1: ít khoảng trống thừa nên model đỡ đọc lặp chữ
        val seconds = minOf(exp(logSeconds.toDouble()) / pace, 15.0)
        val frames = maxOf(2, (seconds * fps).roundToInt())

        // Ngữ cảnh "rỗng" cho classifier-free guidance
        val nullIdArray = longArrayOf(bos, eos)
        val nullIds = OnnxTensor.createTensor(env, LongBuffer.wrap(nullIdArray), longArrayOf(1, 2))
        val nullStyleT = styleTensor(nullStyle)
        val nullContext = run(textEncoder, mapOf("ids" to nullIds, "style" to nullStyleT))
        val nullCtx = floats(nullContext.data, *nullContext.shape)
        val nullMask = OnnxTensor.createTensor(env, arrayOf(booleanArrayOf(bos != pad, eos != pad)))
        val nullSpk = floats(nullSpeaker, 1, nullSpeaker.size.toLong())

        val random = java.util.Random()
        val x = FloatArray(144 * frames) { random.nextGaussian().toFloat() }
        val grid = DoubleArray(steps + 1) { i ->
            val u = i.toDouble() / steps
            u + sway * (cos(PI / 2 * u) - 1 + u)
        }
        for (i in 0 until steps) {
            val xT = floats(x, 1, 144, frames.toLong())
            val t = floats(floatArrayOf(grid[i].toFloat()), 1)
            val v = run(estimator, mapOf("x" to xT, "t" to t, "ctx" to ctx, "ctx_mask" to mask, "spk" to speaker, "style" to style)).data
            val vu = if (cfg == 1f) v else run(estimator, mapOf("x" to xT, "t" to t, "ctx" to nullCtx, "ctx_mask" to nullMask, "spk" to nullSpk, "style" to nullStyleT)).data
            val dt = (grid[i + 1] - grid[i]).toFloat()
            for (k in x.indices) x[k] += dt * (vu[k] + cfg * (v[k] - vu[k]))
            xT.close(); t.close()
        }
        val xT = floats(x, 1, 144, frames.toLong())
        val wav = run(decoder, mapOf("x" to xT)).data
        listOf(xT, idTensor, mask, speaker, style, ctx, nullIds, nullStyleT, nullCtx, nullMask, nullSpk).forEach { it.close() }
        return trim(wav)
    }

    private fun trim(wav: FloatArray): FloatArray {
        val first = wav.indexOfFirst { abs(it) > 0.006f }
        if (first < 0) return wav
        val keep = 720
        val out = wav.copyOfRange(maxOf(0, first - keep), minOf(wav.size, wav.indexOfLast { abs(it) > 0.006f } + keep))
        val fade = minOf(240, out.size / 2)
        for (i in 0 until fade) {
            out[i] *= i.toFloat() / fade
            out[out.size - 1 - i] *= i.toFloat() / fade
        }
        return out
    }
}
