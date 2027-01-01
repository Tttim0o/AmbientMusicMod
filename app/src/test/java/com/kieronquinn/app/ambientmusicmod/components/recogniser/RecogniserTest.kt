package com.kieronquinn.app.ambientmusicmod.components.recogniser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class RecogniserTest {

    private fun tone(hz: Double, rate: Int, seconds: Int = 2) = ShortArray(rate * seconds) {
        (sin(2 * PI * hz * it / rate) * 16384).toInt().toShort()
    }

    private fun FloatArray.level(): Double {
        //Ignore the edges, where the filter has nothing to work with yet
        val middle = drop(1000).dropLast(1000)
        return sqrt(middle.sumOf { it.toDouble() * it } / middle.size)
    }

    private fun randomTrack(random: Random, count: Int): FingerprintedTrack {
        val fingerprints = ByteArray(count * FingerprintedTrack.SIZE) {
            random.nextInt(-20, 21).toByte()
        }
        return FingerprintedTrack("title", "artist", "", ByteBuffer.wrap(fingerprints))
    }

    /**
     *  The expected values were created by the model's own front end, see its melspectrogram.py
     */
    @Test
    fun melSpectrogramMatchesEssentia() {
        val audio = FloatArray(8000) {
            val t = it / 8000.0
            (0.5 * (sin(2 * PI * (200 + 1500 * t) * t) + 0.3 * sin(2 * PI * 440 * t)
                    + 0.1 * sin(2 * PI * 2500 * t))).toFloat()
        }
        val expected = DataInputStream(
            javaClass.classLoader!!.getResourceAsStream("mel_essentia.bin")!!.buffered()
        ).use { input ->
            FloatArray(MelSpectrogram.BANDS * MelSpectrogram.FRAMES) { input.readFloat() }
        }
        var index = 0
        //Offset to check nothing outside of the segment is used
        MelSpectrogram().calculate(FloatArray(100) { 1f } + audio + FloatArray(100) { 1f }, 100) {
            assertEquals("Value $index", expected[index++], it, 0.001f)
        }
        assertEquals(expected.size, index)
    }

    @Test
    fun resamplerKeepsMusicAndRemovesAliases() {
        for(rate in listOf(8000, 11025, 16000, 22050, 44100, 48000, 96000)) {
            val kept = Resampler.resample(tone(1000.0, rate), rate)
            assertTrue("Length at $rate: ${kept.size}", abs(kept.size - 16000) <= 1)
            assertEquals("Level at $rate", 0.5 / sqrt(2.0), kept.level(), 0.005)
            //Has to stay in time with the source
            for(i in 4000 until 4100) {
                assertEquals("Phase at $rate", 0.5 * sin(2 * PI * i / 8), kept[i].toDouble(), 0.01)
            }
            if(rate >= 16000) {
                val removed = Resampler.resample(tone(5000.0, rate), rate)
                assertTrue("Alias at $rate: ${removed.level()}", removed.level() < 0.001)
            }
        }
    }

    @Test
    fun matcherFindsTrackAndPosition() {
        val random = Random(1)
        val tracks = List(20) { randomTrack(random, 100) } + randomTrack(random, 3)
        val expected = tracks[7]
        val recording = ByteArray(8 * FingerprintedTrack.SIZE)
        repeat(8) {
            expected.fingerprints.array().copyInto(
                recording,
                it * FingerprintedTrack.SIZE,
                (40 + it * FingerprintMatcher.STEP) * FingerprintedTrack.SIZE,
                (41 + it * FingerprintMatcher.STEP) * FingerprintedTrack.SIZE
            )
        }
        val match = FingerprintMatcher.findBest(recording, tracks)!!
        assertSame(expected, match.track)
        assertEquals(20_000L, match.positionMillis)
    }

    @Test
    fun packSurvivesWriting() {
        val directory = Files.createTempDirectory("pack").toFile()
        val file = directory.resolve("track.amfp")
        val fingerprints = Random(2).nextBytes(5 * FingerprintedTrack.SIZE)
        FingerprintPack.write(file, "Čaj", "Ťažký", fingerprints)
        val tracks = listOf(FingerprintPack.map(file)) + FingerprintPack.read(file.inputStream())
        tracks.forEach {
            val read = ByteArray(it.fingerprints.remaining())
            it.fingerprints.duplicate().get(read)
            assertEquals("Čaj", it.title)
            assertEquals("Ťažký", it.artist)
            assertTrue(fingerprints.contentEquals(read))
        }
        assertEquals(listOf("track.amfp"), directory.list()!!.toList())
        directory.deleteRecursively()
    }

}
