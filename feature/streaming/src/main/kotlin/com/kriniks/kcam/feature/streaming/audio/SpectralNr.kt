/**
 * SpectralNr — потоковое шумоподавление одного канала (спектральное вычитание, STFT 512 / шаг 256, окно sqrt-Hann).
 * Уровень шума по каждой частотной полосе отслеживается как «медленно всплывающий минимум» сглаженной мощности:
 * стационарный шум (вентилятор, гул) вычитается ВСЕГДА, в том числе пока человек говорит или печатает.
 * Задержка = один шаг (256 сэмплов ≈ 6 мс). [NOT-TESTED] на слух.
 */

package com.kriniks.kcam.feature.streaming.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

internal class SpectralNr(private val strength: Float = 3.0f, private val floorGain: Float = 0.04f) {
    private val n = 512
    private val hop = 256
    private val bins = n / 2 + 1
    private val win = FloatArray(n) { sqrt(0.5f - 0.5f * cos(2f * PI.toFloat() * it / n)) }
    private val cosT = FloatArray(n / 2) { cos(2f * PI.toFloat() * it / n) }
    private val sinT = FloatArray(n / 2) { -sin(2f * PI.toFloat() * it / n) }

    private val frame = FloatArray(n)
    private val acc = FloatArray(n)
    private val hopIn = FloatArray(hop)
    private var hopOut = FloatArray(hop)
    private var idx = 0
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val smooth = FloatArray(bins)   // быстрая мощность — для усиления
    private val slow = FloatArray(bins)     // медленная мощность — для оценки шума (малый разброс)
    private val noise = FloatArray(bins)
    private val gain = FloatArray(bins) { 1f }
    private var frames = 0

    /** Принимает один сэмпл (−32768..32767), отдаёт очищенный (с задержкой в один шаг). */
    fun push(x: Float): Float {
        hopIn[idx] = x
        val y = hopOut[idx]
        if (++idx == hop) { idx = 0; runFrame() }
        return y
    }

    private fun runFrame() {
        System.arraycopy(frame, hop, frame, 0, hop)
        System.arraycopy(hopIn, 0, frame, hop, hop)
        for (i in 0 until n) { re[i] = frame[i] * win[i]; im[i] = 0f }
        fft(false)
        for (k in 0 until bins) {
            val p = re[k] * re[k] + im[k] * im[k]
            if (frames == 0) { smooth[k] = p; slow[k] = p; noise[k] = p } else {
                smooth[k] = 0.5f * smooth[k] + 0.5f * p
                slow[k] = 0.97f * slow[k] + 0.03f * p
                // вниз — сразу, вверх — очень медленно (рост шума ≈ +6 дБ за пару секунд)
                noise[k] = if (slow[k] < noise[k]) slow[k] else noise[k] * 1.003f
            }
            val g = max(floorGain, 1f - strength * noise[k] / (smooth[k] + 1e-9f))
            gain[k] = 0.6f * gain[k] + 0.4f * g   // сглаживание во времени — без «музыкального» шума
        }
        for (k in 0 until bins) { re[k] *= gain[k]; im[k] *= gain[k] }
        for (k in 1 until n / 2) { re[n - k] = re[k]; im[n - k] = -im[k] }
        fft(true)
        for (i in 0 until n) acc[i] += re[i] / n * win[i]
        System.arraycopy(acc, 0, hopOut, 0, hop)
        System.arraycopy(acc, hop, acc, 0, hop)
        java.util.Arrays.fill(acc, hop, n, 0f)
        frames++
    }

    /** Радикс-2 FFT на месте над [re]/[im]; inverse=true — обратное (без деления на n). */
    private fun fft(inverse: Boolean) {
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val step = n / len
            var s = 0
            while (s < n) {
                for (k in 0 until len / 2) {
                    val wr = cosT[k * step]
                    val wi = if (inverse) -sinT[k * step] else sinT[k * step]
                    val a = s + k
                    val b = a + len / 2
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                s += len
            }
            len = len shl 1
        }
    }
}
