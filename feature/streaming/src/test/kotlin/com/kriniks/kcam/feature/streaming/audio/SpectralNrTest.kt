package com.kriniks.kcam.feature.streaming.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectralNrTest {
    private fun rms(a: FloatArray, from: Int) = sqrt(a.drop(from).sumOf { (it * it).toDouble() } / (a.size - from)).toFloat()

    @Test fun steadyNoiseIsAttenuated() {
        val rnd = java.util.Random(1)
        val nr = SpectralNr()
        val out = FloatArray(44100 * 3) { nr.push((rnd.nextGaussian() * 800).toFloat()) }
        val inn = FloatArray(out.size) { 800f }
        val r = rms(out, 44100) / rms(inn, 44100)
        assertTrue("noise ratio $r", r < 0.3f)
    }

    @Test fun speechLikeToneOverNoiseSurvives() {
        val rnd = java.util.Random(2)
        val nr = SpectralNr()
        val n = 44100 * 4
        val out = FloatArray(n)
        val tone = FloatArray(n)
        for (i in 0 until n) {
            val t = if (i > 44100 * 2) (6000 * sin(2 * PI * 440 * i / 44100)).toFloat() else 0f
            tone[i] = t
            out[i] = nr.push(t + (rnd.nextGaussian() * 800).toFloat())
        }
        // после 2 с шума включился тон: на нём выход должен сохранить большую часть энергии тона
        val seg = 44100 * 3
        val ratio = rms(out.copyOfRange(seg, n), 0) / rms(tone.copyOfRange(seg, n), 0)
        assertTrue("tone ratio $ratio", ratio in 0.7f..1.3f)
    }
}
