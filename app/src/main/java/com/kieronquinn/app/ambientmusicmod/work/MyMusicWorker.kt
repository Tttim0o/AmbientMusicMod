package com.kieronquinn.app.ambientmusicmod.work

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import androidx.lifecycle.asFlow
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.kieronquinn.app.ambientmusicmod.R
import com.kieronquinn.app.ambientmusicmod.components.notifications.NotificationChannel
import com.kieronquinn.app.ambientmusicmod.components.notifications.NotificationId
import com.kieronquinn.app.ambientmusicmod.components.notifications.createNotification
import com.kieronquinn.app.ambientmusicmod.components.recogniser.AudioDecoder
import com.kieronquinn.app.ambientmusicmod.components.recogniser.FingerprintPack
import com.kieronquinn.app.ambientmusicmod.components.recogniser.Fingerprinter
import com.kieronquinn.app.ambientmusicmod.repositories.LocalRecogniserRepository
import com.kieronquinn.app.ambientmusicmod.repositories.SettingsRepository
import com.kieronquinn.app.ambientmusicmod.ui.activities.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.security.MessageDigest

/**
 *  Fingerprints the music in the user's selected folder, so [LocalRecogniserRepository] can
 *  recognise it. Songs which were already done are skipped, so this can be stopped at any time.
 */
class MyMusicWorker(
    private val context: Context, workerParams: WorkerParameters
): CoroutineWorker(context, workerParams), KoinComponent {

    companion object {
        private const val TAG = "my_music"
        private const val THREADS = 4
        private const val KEY_DONE = "done"
        private const val KEY_TOTAL = "total"
        private const val KEY_FAILED = "failed"

        fun start(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                TAG,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<MyMusicWorker>().build()
            )
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(TAG)
        }

        fun getState(context: Context): Flow<State> {
            return WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData(TAG).asFlow()
                .map { list ->
                    val info = list.firstOrNull() ?: return@map State.Idle
                    when {
                        !info.state.isFinished -> State.Scanning(
                            info.progress.getInt(KEY_DONE, 0), info.progress.getInt(KEY_TOTAL, 0)
                        )
                        info.state == WorkInfo.State.FAILED -> State.Failed
                        info.state == WorkInfo.State.SUCCEEDED -> State.Finished(
                            info.outputData.getInt(KEY_FAILED, 0)
                        )
                        else -> State.Idle
                    }
                }
        }
    }

    sealed class State {
        object Idle: State()
        data class Scanning(val done: Int, val total: Int): State()
        data class Finished(val unreadable: Int): State()
        object Failed: State()
    }

    private data class Song(val uri: Uri, val name: String, val key: String)

    private val settingsRepository by inject<SettingsRepository>()
    private val recogniserRepository by inject<LocalRecogniserRepository>()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            setForeground(createForegroundInfo(0, 0))
        }catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            //Not allowed from the background, carry on for as long as the system lets us
            Log.w(TAG, "Unable to start in the foreground", e)
        }
        try {
            scan()
        }catch (e: CancellationException) {
            throw e
        }catch (e: Throwable) {
            Log.e(TAG, "Unable to scan music", e)
            Result.failure()
        }finally {
            recogniserRepository.reload()
        }
    }

    private suspend fun LocalRecogniserRepository.reload() {
        //Also show what was added if the scan is being cancelled
        withContext(NonCancellable) { onTracksChanged() }
    }

    private suspend fun scan(): Result {
        val folder = settingsRepository.localRecogniserFolder.get().takeIf { it.isNotBlank() }
            ?: return Result.failure()
        val songs = findSongs(Uri.parse(folder))
        //More likely to be storage that is not available than music that was all deleted
        if(songs.isEmpty()) return Result.failure()
        recogniserRepository.retainTracks(songs.map { it.key }.toSet())
        val newSongs = songs.filterNot { recogniserRepository.getTrackFile(it.key).exists() }
        var failed = 0
        if(newSongs.isNotEmpty()) {
            Fingerprinter(context, THREADS).use { fingerprinter ->
                newSongs.forEachIndexed { index, song ->
                    updateProgress(index, newSongs.size)
                    if(!addSong(fingerprinter, song)) failed++
                }
            }
        }
        return Result.success(workDataOf(KEY_FAILED to failed))
    }

    private fun throwIfStopped() {
        if(isStopped) throw CancellationException("Stopped")
    }

    private fun addSong(fingerprinter: Fingerprinter, song: Song): Boolean {
        return try {
            val audio = AudioDecoder.decode(context, song.uri, ::throwIfStopped) ?: return false
            val fingerprints = fingerprinter.fingerprint(audio, onProgress = ::throwIfStopped)
            if(fingerprints.isEmpty()) return false
            val (title, artist) = getMetadata(song)
            FingerprintPack.write(
                recogniserRepository.getTrackFile(song.key), title, artist, fingerprints
            )
            true
        }catch (e: CancellationException) {
            throw e
        }catch (e: Exception) {
            Log.w(TAG, "Unable to read a song", e)
            false
        }
    }

    private fun getMetadata(song: Song): Pair<String, String> {
        val retriever = MediaMetadataRetriever()
        val metadata = try {
            retriever.setDataSource(context, song.uri)
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            Pair(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), artist)
        }catch (e: Exception) {
            Pair(null, null)
        }finally {
            retriever.release()
        }
        //Untagged files are usually named "Artist - Title"
        val name = song.name.substringBeforeLast(".")
        val title = metadata.first?.takeIf { it.isNotBlank() }
            ?: name.substringAfter(" - ").trim()
        val artist = metadata.second?.takeIf { it.isNotBlank() }
            ?: name.substringBefore(" - ", "").trim()
        return Pair(title, artist)
    }

    private fun findSongs(tree: Uri): List<Song> {
        val songs = ArrayList<Song>()
        val folders = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree)))
        val seen = HashSet(folders)
        while(folders.isNotEmpty()) {
            throwIfStopped()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, folders.removeFirst()
            )
            val cursor = context.contentResolver.query(
                children,
                arrayOf(
                    Document.COLUMN_DOCUMENT_ID,
                    Document.COLUMN_MIME_TYPE,
                    Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_SIZE,
                    Document.COLUMN_LAST_MODIFIED
                ),
                null, null, null
            ) ?: throw IllegalStateException("Unable to read folder")
            cursor.use {
                while(it.moveToNext()) {
                    val id = it.getString(0) ?: continue
                    val type = it.getString(1) ?: continue
                    val name = it.getString(2) ?: ""
                    if(type == Document.MIME_TYPE_DIR) {
                        if(seen.add(id)) folders.add(id)
                    }else if(type.startsWith("audio/") || type == "application/ogg") {
                        songs.add(Song(
                            DocumentsContract.buildDocumentUriUsingTree(tree, id),
                            name,
                            "$id|${it.getLong(3)}|${it.getLong(4)}".sha256()
                        ))
                    }
                }
            }
        }
        return songs
    }

    private fun String.sha256(): String {
        return MessageDigest.getInstance("SHA-256").digest(toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private suspend fun updateProgress(done: Int, total: Int) {
        setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(
            NotificationId.MY_MUSIC.ordinal, createForegroundInfo(done, total).notification
        )
    }

    private fun createForegroundInfo(done: Int, total: Int): ForegroundInfo {
        val notification = context.createNotification(NotificationChannel.MY_MUSIC) {
            it.setContentTitle(context.getString(R.string.notification_my_music_title))
            if(total > 0) {
                it.setContentText(context.getString(R.string.my_music_scanning, done, total))
            }
            it.setProgress(total, done, total == 0)
            it.setSmallIcon(R.drawable.ic_notification)
            it.setOngoing(true)
            it.setOnlyAlertOnce(true)
            it.setContentIntent(
                PendingIntent.getActivity(
                    context,
                    NotificationId.MY_MUSIC.ordinal,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            it.addAction(
                0,
                context.getString(android.R.string.cancel),
                WorkManager.getInstance(context).createCancelPendingIntent(id)
            )
        }
        return if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ForegroundInfo(
                NotificationId.MY_MUSIC.ordinal,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        }else{
            ForegroundInfo(NotificationId.MY_MUSIC.ordinal, notification)
        }
    }

}
