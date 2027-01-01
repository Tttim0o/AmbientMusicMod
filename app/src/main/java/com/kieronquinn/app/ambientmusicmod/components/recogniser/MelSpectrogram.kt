package com.kieronquinn.app.ambientmusicmod.components.recogniser

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 *  The input the fingerprint model was trained on: a Mel spectrogram of one second of 8kHz audio,
 *  in dB below the loudest value, scaled to -1..1. Has to match the Essentia based front end the
 *  model was trained with (Hann window, magnitude spectrum, Slaney Mel bands from 160Hz to 4kHz).
 *
 *  Not thread safe, as the buffers are reused.
 */
class MelSpectrogram {

    companion object {
        const val SAMPLE_RATE = 8000
        const val SEGMENT_LENGTH = SAMPLE_RATE
        const val BANDS = 256
        const val FRAMES = 33

        private const val FFT_SIZE = 1024
        private const val FFT_BITS = 10
        private const val FFT_HOP = 256
        private const val BINS = FFT_SIZE / 2 + 1
        private const val FREQUENCY_MIN = 160.0
        private const val FREQUENCY_MAX = 4000.0
        private const val MIN_MAGNITUDE = 1e-5
        private const val DYNAMIC_RANGE = 80.0

        private val LOG_STEP = ln(6.4) / 27.0

        private fun hzToMel(hz: Double): Double {
            return if(hz < 1000.0) 3.0 * hz / 200.0 else 15.0 + ln(hz / 1000.0) / LOG_STEP
        }

        private fun melToHz(mel: Double): Double {
            return if(mel < 15.0) 200.0 * mel / 3.0 else 1000.0 * exp((mel - 15.0) * LOG_STEP)
        }
    }

    private class Band(val start: Int, val weights: DoubleArray)

    private val window = DoubleArray(FFT_SIZE) { 0.5 - 0.5 * cos(2.0 * PI * it / FFT_SIZE) }
    private val cosTable = DoubleArray(FFT_SIZE / 2) { cos(2.0 * PI * it / FFT_SIZE) }
    private val sinTable = DoubleArray(FFT_SIZE / 2) { sin(2.0 * PI * it / FFT_SIZE) }
    private val reversed = IntArray(FFT_SIZE) { Integer.reverse(it) ushr (32 - FFT_BITS) }
    private val bands = createBands()

    private val real = DoubleArray(FFT_SIZE)
    private val imaginary = DoubleArray(FFT_SIZE)
    private val magnitudes = DoubleArray(BINS)
    private val mel = DoubleArray(BANDS * FRAMES)

    private fun createBands(): Array<Band> {
        val melMin = hzToMel(FREQUENCY_MIN)
        val melMax = hzToMel(FREQUENCY_MAX)
        val edges = DoubleArray(BANDS + 2) {
            melToHz(melMin + (melMax - melMin) * it / (BANDS + 1))
        }
        val hzPerBin = SAMPLE_RATE / FFT_SIZE.toDouble()
        return Array(BANDS) { band ->
            val low = edges[band]
            val centre = edges[band + 1]
            val high = edges[band + 2]
            val weights = DoubleArray(BINS) { bin ->
                val hz = bin * hzPerBin
                val weight = min((hz - low) / (centre - low), (high - hz) / (high - centre))
                max(0.0, weight) * 2.0 / (high - low)
            }
            val start = weights.indexOfFirst { it > 0.0 }
            if(start == -1) return@Array Band(0, DoubleArray(0))
            Band(start, weights.copyOfRange(start, weights.indexOfLast { it > 0.0 } + 1))
        }
    }

    /**
     *  Calculates the spectrogram of [SEGMENT_LENGTH] samples of [audio] from [offset], calling
     *  [output] with each value ordered by band, then frame.
     */
    fun calculate(audio: FloatArray, offset: Int, output: (Float) -> Unit) {
        var peak = 0f
        for(i in offset until offset + SEGMENT_LENGTH) peak = max(peak, abs(audio[i]))
        val scale = if(peak == 0f) 1.0 else 1.0 / peak
        var loudest = MIN_MAGNITUDE
        for(frame in 0 until FRAMES) {
            //Frames are centred, so the first one starts half a frame before the segment
            val frameStart = frame * FFT_HOP - FFT_SIZE / 2
            for(i in 0 until FFT_SIZE) {
                val sample = frameStart + i
                val value = if(sample in 0 until SEGMENT_LENGTH) audio[offset + sample] * scale else 0.0
                real[reversed[i]] = value * window[i]
            }
            imaginary.fill(0.0)
            transform()
            for(bin in 0 until BINS) {
                magnitudes[bin] = sqrt(real[bin] * real[bin] + imaginary[bin] * imaginary[bin])
            }
            for(band in 0 until BANDS) {
                val filter = bands[band]
                var sum = 0.0
                for(i in filter.weights.indices) sum += filter.weights[i] * magnitudes[filter.start + i]
                val value = max(sum, MIN_MAGNITUDE)
                mel[band * FRAMES + frame] = value
                loudest = max(loudest, value)
            }
        }
        for(value in mel) {
            val decibels = max(20.0 * log10(value / loudest), -DYNAMIC_RANGE)
            output((1.0 + decibels / (DYNAMIC_RANGE / 2.0)).toFloat())
        }
    }

    /**
     *  In-place radix-2 FFT, [real] is expected to be in bit reversed order already.
     */
    private fun transform() {
        var size = 2
        while(size <= FFT_SIZE) {
            val half = size / 2
            val step = FFT_SIZE / size
            var start = 0
            while(start < FFT_SIZE) {
                for(i in 0 until half) {
                    val cos = cosTable[i * step]
                    val sin = sinTable[i * step]
                    val upper = start + i
                    val lower = upper + half
                    val r = real[lower] * cos + imaginary[lower] * sin
                    val im = imaginary[lower] * cos - real[lower] * sin
                    real[lower] = real[upper] - r
                    imaginary[lower] = imaginary[upper] - im
                    real[upper] += r
                    imaginary[upper] += im
                }
                start += size
            }
            size *= 2
        }
    }

}
