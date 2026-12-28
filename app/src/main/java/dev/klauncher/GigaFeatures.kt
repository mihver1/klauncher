package dev.klauncher

import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** GigaAM v3 CTC: 16 kHz PCM, periodic Hann, no centering, power spectrum, HTK Mel, no normalization. */
internal object GigaFeatures {
    private const val WINDOW = 320
    private const val HOP = 160
    const val BANDS = 64
    private val cosine = FloatArray(WINDOW) { cos(2 * PI * it / WINDOW).toFloat() }
    private val sine = FloatArray(WINDOW) { -sin(2 * PI * it / WINDOW).toFloat() }
    private val hann = FloatArray(WINDOW) { (1f - cosine[it]) / (2 * 32768f) }
    private val weights = Array(BANDS) { band ->
        // Equally spaced Mel edges from 0 to 8 kHz. FFT bins are 50 Hz apart.
        fun edge(i: Int) = 700 * (10.0.pow(log10(1 + 8000.0 / 700) * i / (BANDS + 1)) - 1)
        val left = edge(band)
        val peak = edge(band + 1)
        val right = edge(band + 2)
        FloatArray(WINDOW / 2 + 1) { bin ->
            val hz = bin * 50
            min((hz - left) / (peak - left), (right - hz) / (right - peak)).coerceAtLeast(0.0).toFloat()
        }
    }

    fun extract(samples: ShortArray): FloatArray {
        require(samples.size >= WINDOW)
        val frames = 1 + (samples.size - WINDOW) / HOP
        val mel = FloatArray(BANDS * frames)
        val real = FloatArray(WINDOW)
        val imag = FloatArray(WINDOW)
        val power = FloatArray(WINDOW / 2 + 1)
        for (frame in 0 until frames) {
            for (i in 0 until WINDOW) real[i] = samples[frame * HOP + i] * hann[i]
            imag.fill(0f)
            spectrum(real, imag, power)
            for (band in weights.indices) {
                val filter = weights[band]
                var sum = 0f
                for (bin in filter.indices) sum += filter[bin] * power[bin]
                mel[band * frames + frame] = ln(sum.coerceIn(1e-9f, 1e9f))
            }
        }
        return mel
    }

    // 320 = 5 × 64. Five interleaved radix-2 transforms followed by a five-point DFT.
    // Do not pad to 512: that would move the bins relative to the trained filters.
    private fun spectrum(re: FloatArray, im: FloatArray, power: FloatArray) {
        for (i in 0 until 64) {
            val j = Integer.reverse(i) ushr 26
            if (i < j) for (k in 0..4) {
                val a = 5 * i + k
                val b = 5 * j + k
                val temp = re[a]
                re[a] = re[b]
                re[b] = temp
            }
        }
        var size = 2
        while (size <= 64) {
            val half = size / 2 * 5
            for (start in re.indices step (size * 5)) {
                for (p in 0 until half) {
                    val a = start + p
                    val b = a + half
                    val angle = p / 5 * (WINDOW / size)
                    val r = re[b] * cosine[angle] - im[b] * sine[angle]
                    val i = re[b] * sine[angle] + im[b] * cosine[angle]
                    re[b] = re[a] - r
                    im[b] = im[a] - i
                    re[a] += r
                    im[a] += i
                }
            }
            size *= 2
        }
        for (bin in power.indices) {
            var r = 0f
            var i = 0f
            for (k in 0..4) {
                val at = bin % 64 * 5 + k
                val angle = bin * k % WINDOW
                r += re[at] * cosine[angle] - im[at] * sine[angle]
                i += re[at] * sine[angle] + im[at] * cosine[angle]
            }
            power[bin] = r * r + i * i
        }
    }
}

/** Collapse adjacent repeats before dropping the final blank token, not after. */
internal fun decodeGigaCtc(scores: FloatBuffer): String {
    val letters = " абвгдежзийклмнопрстуфхцчшщъыьэюя"
    val classes = letters.length + 1
    require(scores.remaining() % classes == 0)
    return buildString {
        var previous = -1
        while (scores.hasRemaining()) {
            var best = 0
            var max = scores.get()
            for (id in 1 until classes) {
                val score = scores.get()
                if (score > max) { best = id; max = score }
            }
            if (best != previous && best < letters.length) append(letters[best])
            previous = best
        }
    }.trim()
}
