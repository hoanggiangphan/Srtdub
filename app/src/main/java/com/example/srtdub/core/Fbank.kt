package com.example.srtdub.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/** Kaldi fbank 80 chiều, 16 kHz, cửa sổ povey, trừ trung bình: đầu vào của bộ nhận dạng giọng. */
object Fbank {
    private const val LENGTH = 400
    private const val SHIFT = 160
    private const val FFT = 512
    const val BINS = 80

    private val window = DoubleArray(LENGTH) { (0.5 - 0.5 * cos(2 * PI * it / (LENGTH - 1))).pow(0.85) }

    private fun mel(f: Double) = 1127.0 * ln(1.0 + f / 700.0)

    private val filters: Array<DoubleArray> = run {
        val low = mel(20.0)
        val delta = (mel(8000.0) - low) / (BINS + 1)
        Array(BINS) { b ->
            val left = low + b * delta
            val center = left + delta
            val right = center + delta
            DoubleArray(FFT / 2) { i ->
                val m = mel(i * 16000.0 / FFT)
                when {
                    m <= left || m >= right -> 0.0
                    m <= center -> (m - left) / (center - left)
                    else -> (right - m) / (right - center)
                }
            }
        }
    }

    /** Trả về (số khung, mảng phẳng khung x 80). */
    fun compute(wave: FloatArray): Pair<Int, FloatArray> {
        require(wave.size >= LENGTH) { "Đoạn âm thanh quá ngắn" }
        val frames = 1 + (wave.size - LENGTH) / SHIFT
        val out = FloatArray(frames * BINS)
        val re = DoubleArray(FFT)
        val im = DoubleArray(FFT)
        val x = DoubleArray(LENGTH)
        for (f in 0 until frames) {
            var mean = 0.0
            for (i in 0 until LENGTH) { x[i] = wave[f * SHIFT + i].toDouble(); mean += x[i] }
            mean /= LENGTH
            for (i in 0 until LENGTH) x[i] -= mean
            for (i in LENGTH - 1 downTo 1) x[i] -= 0.97 * x[i - 1]
            x[0] -= 0.97 * x[0]
            re.fill(0.0)
            im.fill(0.0)
            for (i in 0 until LENGTH) re[i] = x[i] * window[i]
            fft(re, im)
            for (b in 0 until BINS) {
                var energy = 0.0
                val w = filters[b]
                for (i in 0 until FFT / 2) if (w[i] != 0.0) energy += w[i] * (re[i] * re[i] + im[i] * im[i])
                out[f * BINS + b] = ln(maxOf(energy, 1.1920929e-7)).toFloat()
            }
        }
        for (b in 0 until BINS) {
            var sum = 0.0
            for (f in 0 until frames) sum += out[f * BINS + b]
            val mean = (sum / frames).toFloat()
            for (f in 0 until frames) out[f * BINS + b] -= mean
        }
        return frames to out
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var len = 2
        while (len <= n) {
            val angle = -2 * PI / len
            for (start in 0 until n step len) {
                for (k in 0 until len / 2) {
                    val wr = cos(angle * k)
                    val wi = sin(angle * k)
                    val a = start + k
                    val b = a + len / 2
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
            }
            len = len shl 1
        }
    }
}
