package com.kieronquinn.app.ambientmusicmod.repositories

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.gson.Gson
import com.kieronquinn.app.ambientmusicmod.components.recogniser.FingerprintMatcher
import com.kieronquinn.app.ambientmusicmod.components.recogniser.FingerprintMatcher.Match
import com.kieronquinn.app.ambientmusicmod.components.recogniser.FingerprintPack
import com.kieronquinn.app.ambientmusicmod.components.recogniser.FingerprintedTrack
import com.kieronquinn.app.ambientmusicmod.components.recogniser.Fingerprinter
import com.kieronquinn.app.ambientmusicmod.components.recogniser.MelSpectrogram
import com.kieronquinn.app.ambientmusicmod.components.recogniser.Resampler
import com.kieronquinn.app.ambientmusicmod.model.history.LocalHistoryEntry
import com.kieronquinn.app.ambientmusicmod.repositories.RecognitionRepository.RecognitionState
import com.kieronquinn.app.pixelambientmusic.model.RecognitionMetadata
import com.kieronquinn.app.pixelambientmusic.model.RecognitionResult
import com.kieronquinn.app.pixelambientmusic.model.RecognitionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 *  This app's own recogniser, used for songs Pixel Ambient Music doesn't recognise. Compares
 *  recordings with the user's own music and a small pack of freely licensed songs, all on device.
 */
interface LocalRecogniserRepository {

    /**
     *  Number of the user's own songs which can be recognised
     */
    val userTrackCount: Flow<Int>

    suspend fun isEnabled(): Boolean

    /**
     *  Songs which are included with the app
     */
    suspend fun getIncludedTracks(): List<FingerprintedTrack>

    /**
     *  @param audio 16kHz recording from Pixel Ambient Music
     */
    suspend fun recognise(audio: ShortArray): RecognitionState.Recognised?

    fun getTrackFile(key: String): File
    suspend fun onTracksChanged()

    /**
     *  Deletes the fingerprints of songs which aren't in [keys]
     */
    suspend fun retainTracks(keys: Set<String>)

    fun getHistory(): Flow<List<LocalHistoryEntry>>

}

class LocalRecogniserRepositoryImpl(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val gson: Gson
): LocalRecogniserRepository {

    companion object {
        private const val TAG = "LocalRecogniser"
        private const val INCLUDED_PACK = "recogniser/included.amfp"
        private const val TRACK_EXTENSION = "amfp"
        private const val RECORDING_SAMPLE_RATE = 16000
        private const val THREADS = 4
        private const val MAX_HISTORY = 2000

        /**
         *  The same song within this time is most likely still the same playback
         */
        private const val HISTORY_REPEAT_MILLIS = 10 * 60 * 1000L
    }

    private val tracksDir = File(context.filesDir, "recogniser")
    private val historyFile = File(context.filesDir, "recogniser_history.json")

    private val tracksLock = Mutex()
    private val recogniseLock = Mutex()
    private val historyLock = Mutex()
    private var userTracks: List<FingerprintedTrack>? = null
    private var includedTracks: List<FingerprintedTrack>? = null

    private val _userTrackCount = MutableStateFlow(0)
    private val _history = MutableStateFlow<List<LocalHistoryEntry>?>(null)

    override val userTrackCount = flow {
        getUserTracks()
        emitAll(_userTrackCount)
    }.flowOn(Dispatchers.IO)

    override suspend fun isEnabled(): Boolean {
        return settingsRepository.localRecogniserEnabled.get()
    }

    override fun getTrackFile(key: String): File {
        tracksDir.mkdirs()
        return File(tracksDir, "$key.$TRACK_EXTENSION")
    }

    private suspend fun getUserTracks(): List<FingerprintedTrack> = tracksLock.withLock {
        userTracks ?: loadUserTracks()
    }

    private fun loadUserTracks(): List<FingerprintedTrack> {
        val files = tracksDir.listFiles { file -> file.extension == TRACK_EXTENSION } ?: emptyArray()
        return files.mapNotNull {
            try {
                FingerprintPack.map(it)
            }catch (e: Exception) {
                //Will be created again the next time the music is scanned
                Log.w(TAG, "Deleting invalid track ${it.name}", e)
                it.delete()
                null
            }
        }.also {
            userTracks = it
            _userTrackCount.value = it.size
        }
    }

    override suspend fun getIncludedTracks() = withContext(Dispatchers.IO) {
        tracksLock.withLock {
            includedTracks ?: FingerprintPack.read(context.assets.open(INCLUDED_PACK)).also {
                includedTracks = it
            }
        }
    }

    override suspend fun onTracksChanged() {
        withContext(Dispatchers.IO) {
            tracksLock.withLock { loadUserTracks() }
        }
    }

    override suspend fun retainTracks(keys: Set<String>) = withContext(Dispatchers.IO) {
        tracksDir.listFiles()?.forEach {
            if(it.nameWithoutExtension !in keys) it.delete()
        }
        onTracksChanged()
    }

    override suspend fun recognise(
        audio: ShortArray
    ): RecognitionState.Recognised? = withContext(Dispatchers.Default) {
        try {
            recogniseLock.withLock { findMatch(audio) }?.toState(audio)
        }catch (e: CancellationException) {
            throw e
        }catch (e: Throwable) {
            //Includes the native library failing to load, the original result is used instead
            Log.e(TAG, "Unable to recognise", e)
            null
        }
    }

    private suspend fun findMatch(audio: ShortArray): Match? {
        val tracks = getUserTracks() + getIncludedTracks()
        val recording = Resampler.resample(audio, RECORDING_SAMPLE_RATE)
        val hop = MelSpectrogram.SAMPLE_RATE * FingerprintedTrack.HOP_MILLIS.toInt() / 1000
        //The model isn't kept loaded as recognitions are usually minutes apart. The second set of
        //fingerprints is half way between the positions songs are fingerprinted at.
        val recordings = Fingerprinter(context, THREADS).use { fingerprinter ->
            listOf(0, hop / 2).map {
                fingerprinter.fingerprint(recording, it, hop * FingerprintMatcher.STEP)
            }
        }
        val best = coroutineScope {
            (0 until THREADS).map { thread ->
                async {
                    val share = tracks.filterIndexed { index, _ -> index % THREADS == thread }
                    recordings.mapNotNull { FingerprintMatcher.findBest(it, share) }
                }
            }.awaitAll().flatten().maxByOrNull { it.score }
        }
        Log.d(TAG, "Best score ${best?.score} of ${tracks.size} tracks")
        return best?.takeIf { it.score >= FingerprintMatcher.MIN_SCORE }
    }

    private suspend fun Match.toState(audio: ShortArray): RecognitionState.Recognised {
        val now = System.currentTimeMillis()
        addToHistory(LocalHistoryEntry(now, track.title, track.artist))
        val position = positionMillis + audio.size * 1000L / RECORDING_SAMPLE_RATE
        val query = Uri.encode("${track.title} ${track.artist}")
        return RecognitionState.Recognised(
            RecognitionResult(
                track.title,
                track.artist,
                RecognitionSource.NNFP,
                arrayOf("https://music.youtube.com/search?q=$query"),
                null,
                audio
            ),
            RecognitionMetadata(now, position, (track.durationMillis - position).coerceAtLeast(0L))
        )
    }

    private fun loadHistory(): List<LocalHistoryEntry> {
        if(!historyFile.exists()) return emptyList()
        return try {
            gson.fromJson(historyFile.readText(), Array<LocalHistoryEntry>::class.java).toList()
        }catch (e: Exception) {
            emptyList()
        }
    }

    private suspend fun getOrLoadHistory() = historyLock.withLock {
        _history.value ?: loadHistory().also { _history.value = it }
    }

    private suspend fun addToHistory(entry: LocalHistoryEntry) = withContext(Dispatchers.IO) {
        getOrLoadHistory()
        historyLock.withLock {
            val history = _history.value ?: emptyList()
            val last = history.firstOrNull()
            if(last != null && last.title == entry.title && last.artist == entry.artist
                && entry.timestamp - last.timestamp < HISTORY_REPEAT_MILLIS) return@withLock
            val updated = (listOf(entry) + history).take(MAX_HISTORY)
            historyFile.writeText(gson.toJson(updated))
            _history.value = updated
        }
    }

    override fun getHistory(): Flow<List<LocalHistoryEntry>> = flow {
        getOrLoadHistory()
        _history.collect { emit(it ?: emptyList()) }
    }.flowOn(Dispatchers.IO)

}
