package com.kieronquinn.app.ambientmusicmod.components.recogniser

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kieronquinn.app.ambientmusicmod.repositories.LocalRecogniserRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.Random

/**
 *  Runs the whole recogniser, from decoding a file to finding the song, with a clip of a song from
 *  the included pack ("Welcome to Neverland!" by De ImperfAction, CC BY 4.0, 90 seconds in).
 */
@RunWith(AndroidJUnit4::class)
class LocalRecogniserTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository = GlobalContext.get().get<LocalRecogniserRepository>()

    private fun decodeClip(): FloatArray {
        val file = File(context.cacheDir, "clip.mp3")
        InstrumentationRegistry.getInstrumentation().context.assets
            .open("welcome_to_neverland.mp3").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
        return AudioDecoder.decode(context, Uri.fromFile(file)) {}!!
    }

    /**
     *  8 seconds of 16kHz audio with some noise, like the recordings from Pixel Ambient Music
     */
    private fun FloatArray.toRecording(): ShortArray {
        val random = Random(1)
        return ShortArray(8 * 16000) {
            val index = 2 * 8000 + it / 2
            val sample = if(it % 2 == 0) this[index] else (this[index] + this[index + 1]) / 2
            (sample * 8000 + random.nextGaussian() * 200).toInt().toShort()
        }
    }

    @Test
    fun recognisesIncludedSong() = runBlocking {
        val clip = decodeClip()
        assertTrue("Decoded ${clip.size} samples", clip.size in 13 * 8000..15 * 8000)
        val state = repository.recognise(clip.toRecording())
        assertNotNull(state)
        assertEquals("Welcome to Neverland!", state!!.recognitionResult.trackName)
        assertEquals("De ImperfAction", state.recognitionResult.artist)
        val position = state.metadata!!.currentPos
        assertTrue("Position $position", position in 97_000L..103_000L)
        assertEquals("Welcome to Neverland!", repository.getHistory().first().first().title)
    }

    @Test
    fun ignoresNoise() = runBlocking {
        val random = Random(2)
        assertNull(repository.recognise(ShortArray(8 * 16000) {
            (random.nextGaussian() * 2000).toInt().toShort()
        }))
    }

    @Test
    fun recognisesUserSong() = runBlocking {
        val file = repository.getTrackFile("test")
        try {
            val fingerprints = Fingerprinter(context, 2).use { it.fingerprint(decodeClip()) }
            FingerprintPack.write(file, "User", "Song", fingerprints)
            repository.onTracksChanged()
            assertEquals(1, repository.userTrackCount.first())
            val state = repository.recognise(decodeClip().toRecording())
            assertEquals("User", state?.recognitionResult?.trackName)
        }finally {
            file.delete()
            repository.onTracksChanged()
        }
    }

}
