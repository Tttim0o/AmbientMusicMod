package com.kieronquinn.app.ambientmusicmod.components.recogniser

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 *  Decodes audio files to what [Fingerprinter] needs, 8kHz mono.
 */
object AudioDecoder {

    private const val TIMEOUT_MICROS = 10_000L
    private const val MAX_STALLED_POLLS = 1000

    /**
     *  Anything after this is ignored, so long mixes and audiobooks don't use up all the memory
     */
    private const val MAX_SECONDS = 20 * 60

    /**
     *  @param onProgress called regularly, can throw to cancel
     */
    fun decode(context: Context, uri: Uri, onProgress: () -> Unit): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            return codec.decodeAll(extractor, format, onProgress)
        }finally {
            codec?.release()
            extractor.release()
        }
    }

    private fun MediaCodec.decodeAll(
        extractor: MediaExtractor,
        inputFormat: MediaFormat,
        onProgress: () -> Unit
    ): FloatArray? {
        val info = MediaCodec.BufferInfo()
        var format = inputFormat
        var resampler: Resampler? = null
        var inputDone = false
        var stalled = 0
        while(true) {
            onProgress()
            if(!inputDone) {
                val index = dequeueInputBuffer(TIMEOUT_MICROS)
                if(index >= 0) {
                    val size = extractor.readSampleData(getInputBuffer(index)!!, 0)
                    if(size < 0) {
                        queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    }else{
                        queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = dequeueOutputBuffer(info, TIMEOUT_MICROS)
            if(index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                format = outputFormat
            }else if(index >= 0) {
                stalled = 0
                if(info.size > 0) {
                    val current = resampler
                        ?: Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE)).also {
                            resampler = it
                        }
                    val buffer = getOutputBuffer(index)!!
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    current.addAll(buffer, format)
                }
                releaseOutputBuffer(index, false)
                val finished = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if(finished || (resampler?.seconds ?: 0) >= MAX_SECONDS) {
                    return resampler?.finish()
                }
            }else if(inputDone && stalled++ > MAX_STALLED_POLLS) {
                //Some decoders never report the end of broken files
                return resampler?.finish()
            }
        }
    }

    private fun Resampler.addAll(buffer: ByteBuffer, format: MediaFormat) {
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val encoding = if(format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        }else AudioFormat.ENCODING_PCM_16BIT
        buffer.order(ByteOrder.nativeOrder())
        when(encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val samples = buffer.asShortBuffer()
                repeat(samples.remaining() / channels) {
                    var sum = 0f
                    repeat(channels) { sum += samples.get() / 32768f }
                    add(sum / channels)
                }
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val samples = buffer.asFloatBuffer()
                repeat(samples.remaining() / channels) {
                    var sum = 0f
                    repeat(channels) { sum += samples.get() }
                    add(sum / channels)
                }
            }
            else -> throw IllegalStateException("Unsupported PCM encoding $encoding")
        }
    }

}
