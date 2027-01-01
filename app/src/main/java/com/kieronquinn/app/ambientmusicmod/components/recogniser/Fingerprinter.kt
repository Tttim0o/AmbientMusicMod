package com.kieronquinn.app.ambientmusicmod.components.recogniser

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

/**
 *  Runs the NMFP fingerprint model (https://zenodo.org/records/15719945, AGPL-3.0) on 8kHz audio.
 */
class Fingerprinter(context: Context, threads: Int): Closeable {

    companion object {
        private const val MODEL = "recogniser/nmfp-triplet.tflite"
    }

    private val interpreter = context.assets.openFd(MODEL).use {
        val model = FileInputStream(it.fileDescriptor).channel.use { channel ->
            channel.map(FileChannel.MapMode.READ_ONLY, it.startOffset, it.declaredLength)
        }
        Interpreter(model, Interpreter.Options().setNumThreads(threads))
    }

    private val melSpectrogram = MelSpectrogram()
    private val input = ByteBuffer
        .allocateDirect(MelSpectrogram.BANDS * MelSpectrogram.FRAMES * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
    private val output = Array(1) { FloatArray(FingerprintedTrack.SIZE) }

    /**
     *  Fingerprints every second of [audio], moving on by [hop] samples each time. [onProgress] is
     *  called before each one, and can throw to cancel.
     */
    fun fingerprint(
        audio: FloatArray,
        offset: Int = 0,
        hop: Int = (MelSpectrogram.SAMPLE_RATE * FingerprintedTrack.HOP_MILLIS / 1000).toInt(),
        onProgress: () -> Unit = {}
    ): ByteArray {
        val available = audio.size - offset - MelSpectrogram.SEGMENT_LENGTH
        if(available < 0) return ByteArray(0)
        val count = available / hop + 1
        val result = ByteArray(count * FingerprintedTrack.SIZE)
        for(segment in 0 until count) {
            onProgress()
            input.rewind()
            melSpectrogram.calculate(audio, offset + segment * hop) { input.putFloat(it) }
            input.rewind()
            interpreter.run(input, output)
            output[0].forEachIndexed { index, value ->
                result[segment * FingerprintedTrack.SIZE + index] =
                    (value * 127f).roundToInt().coerceIn(-127, 127).toByte()
            }
        }
        return result
    }

    override fun close() {
        interpreter.close()
    }

}
