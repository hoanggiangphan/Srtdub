package com.example.srtdub.offline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.example.srtdub.core.Fbank
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.zip.ZipFile

val CLONE_FILES = listOf("speaker_encoder.onnx", "codec_encoder.onnx", "reference_encoder.onnx")

/** Tạo giọng từ đoạn ghi âm, chuyển từ prepare_reference trong vieneu/v3nano.py (Apache-2.0). */
class VoiceCloner(private val modelDir: File, private val workDir: File) {
    private val env = OrtEnvironment.getEnvironment()

    /** Giải mã bằng FFmpeg thành mono float, cắt khoảng lặng ở đầu. */
    private fun decode(input: File, rate: Int, seconds: Int): FloatArray {
        val out = File(workDir, "ref_$rate.f32")
        val session = FFmpegKit.executeWithArguments(
            arrayOf(
                "-y", "-i", input.path, "-vn", "-ac", "1", "-ar", "$rate",
                "-af", "silenceremove=start_periods=1:start_threshold=-45dB",
                "-t", "$seconds", "-f", "f32le", "-c:a", "pcm_f32le", out.path,
            )
        )
        check(ReturnCode.isSuccess(session.returnCode)) { "Không đọc được file âm thanh này" }
        val buffer = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        out.delete()
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    private fun run(file: String, inputs: (OrtSession) -> Map<String, OnnxTensor>): Pair<FloatArray, LongArray> =
        OrtSession.SessionOptions().use { options ->
            env.createSession(File(modelDir, file).path, options).use { session ->
                val tensors = inputs(session)
                try {
                    session.run(tensors).use { result ->
                        val t = result.get(0) as OnnxTensor
                        val b = t.floatBuffer
                        FloatArray(b.remaining()).also { b.get(it) } to t.info.shape
                    }
                } finally {
                    tensors.values.forEach { it.close() }
                }
            }
        }

    /** Trả về (x-vector 192, style 50x256). */
    fun enroll(input: File): Pair<FloatArray, FloatArray> {
        val wave16 = decode(input, 16000, 30)
        check(wave16.size >= 16000 * 2) { "Đoạn ghi âm ngắn quá, hãy dùng đoạn dài 3–10 giây có tiếng nói rõ" }
        val (frames, features) = Fbank.compute(wave16)
        val speaker = run("speaker_encoder.onnx") { s ->
            mapOf(
                s.inputNames.first() to OnnxTensor.createTensor(
                    env, FloatBuffer.wrap(features), longArrayOf(1, frames.toLong(), Fbank.BINS.toLong()),
                )
            )
        }.first

        val wave24 = decode(input, 24000, 5)
        val (mu, shape) = run("codec_encoder.onnx") { s ->
            mapOf(
                s.inputNames.first() to OnnxTensor.createTensor(
                    env, FloatBuffer.wrap(wave24), longArrayOf(1, 1, wave24.size.toLong()),
                )
            )
        }
        val config = JSONObject(File(modelDir, "config.json").readText())
        val group = config.optInt("group", 6)
        val fps = config.optDouble("flow_fps", 24000.0 / 256 / 6)
        val channels = shape[1].toInt()
        val time = shape[2].toInt()
        val (mean, std, scale) = ZipFile(File(modelDir, "constants.npz")).use { zip ->
            Triple(
                readNpy(zip, "latent_mean"), readNpy(zip, "latent_std"),
                if (zip.getEntry("latent_scale.npy") != null) readNpy(zip, "latent_scale")[0]
                else config.optDouble("latent_scale", 1.0).toFloat(),
            )
        }
        val length = minOf(
            (time + group - 1) / group, (5 * fps).toInt(), config.optInt("ref_max_frames", 140),
        )
        // [C, T] -> [C*group, T/group]
        val grouped = FloatArray(channels * group * length)
        for (c in 0 until channels) for (k in 0 until group) for (t in 0 until length) {
            val at = t * group + k
            if (at < time) grouped[(c * group + k) * length + t] = (mu[c * time + at] - mean[c]) / std[c] * scale
        }
        val style = run("reference_encoder.onnx") {
            mapOf(
                "ref" to OnnxTensor.createTensor(
                    env, FloatBuffer.wrap(grouped), longArrayOf(1, (channels * group).toLong(), length.toLong()),
                ),
                "ref_mask" to OnnxTensor.createTensor(env, arrayOf(BooleanArray(length) { true })),
            )
        }.first
        return speaker to style
    }
}
