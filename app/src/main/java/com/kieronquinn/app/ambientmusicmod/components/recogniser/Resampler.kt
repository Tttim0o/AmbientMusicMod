package com.kieronquinn.app.ambientmusicmod.components.recogniser

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 *  Streaming mono resampler to the 8kHz used by [MelSpectrogram], using a windowed sinc filter to
 *  remove everything that would alias.
 */
class Resampler(sourceRate: Int) {

    companion object {
        private const val TARGET_RATE = MelSpectrogram.SAMPLE_RATE
        private const val ZERO_CROSSINGS = 16
        private const val ROLLOFF = 0.95

        fun resample(audio: ShortArray, sourceRate: Int): FloatArray {
            return Resampler(sourceRate).run {
                audio.forEach { add(it / 32768f) }
                finish()
            }
        }

        private fun greatestCommonDivisor(a: Int, b: Int): Int {
            return if(b == 0) a else greatestCommonDivisor(b, a % b)
        }
    }

    private val divisor = greatestCommonDivisor(sourceRate, TARGET_RATE)
    private val phases = TARGET_RATE / divisor
    private val step = sourceRate / divisor

    //As a proportion of the source rate
    private val cutoff = min(sourceRate, TARGET_RATE) * ROLLOFF / 2.0 / sourceRate
    private val halfWidth = ceil(ZERO_CROSSINGS / (2.0 * cutoff)).toInt()
    private val taps = halfWidth * 2
    private val filters = Array(phases) { createFilter(it / phases.toDouble()) }

    private val history = FloatArray(taps * 2)
    private var position = 0
    private var received = 0L
    private var produced = 0L

    private var output = FloatArray(TARGET_RATE * 60)
    private var outputSize = 0

    val seconds
        get() = outputSize / TARGET_RATE

    private fun createFilter(fraction: Double): FloatArray {
        val filter = DoubleArray(taps) {
            val distance = it - (halfWidth - 1) - fraction
            val x = 2.0 * cutoff * distance
            val sinc = if(x == 0.0) 1.0 else sin(PI * x) / (PI * x)
            val window = 0.5 + 0.5 * cos(PI * (distance / halfWidth).coerceIn(-1.0, 1.0))
            sinc * window
        }
        val sum = filter.sum()
        return FloatArray(taps) { (filter[it] / sum).toFloat() }
    }

    fun add(sample: Float) {
        //Written twice, so the last [taps] samples can always be read without wrapping
        history[position] = sample
        history[position + taps] = sample
        position = (position + 1) % taps
        received++
        //The next output sits between source samples, and needs halfWidth of them after it
        while(produced * step / phases + halfWidth < received) {
            val filter = filters[(produced * step % phases).toInt()]
            var sum = 0f
            for(i in 0 until taps) sum += filter[i] * history[position + i]
            if(outputSize == output.size) output = output.copyOf(output.size * 2)
            output[outputSize++] = sum
            produced++
        }
    }

    fun finish(): FloatArray {
        repeat(halfWidth) { add(0f) }
        return output.copyOf(outputSize)
    }

}
