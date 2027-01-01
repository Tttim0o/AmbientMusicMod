package com.kieronquinn.app.ambientmusicmod.ui.screens.settings.mymusic

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kieronquinn.app.ambientmusicmod.components.recogniser.FingerprintedTrack
import com.kieronquinn.app.ambientmusicmod.repositories.LocalRecogniserRepository
import com.kieronquinn.app.ambientmusicmod.repositories.SettingsRepository
import com.kieronquinn.app.ambientmusicmod.work.MyMusicWorker
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

abstract class SettingsMyMusicViewModel: ViewModel() {

    abstract val state: StateFlow<State>

    abstract fun onEnabledChanged(enabled: Boolean)
    abstract fun onFolderSelected(uri: Uri)
    abstract fun onScanClicked()

    sealed class State {
        object Loading: State()
        data class Loaded(
            val enabled: Boolean,
            val folder: Uri?,
            val scanState: MyMusicWorker.State,
            val trackCount: Int,
            val includedTracks: List<FingerprintedTrack>
        ): State()
    }

}

class SettingsMyMusicViewModelImpl(
    private val settingsRepository: SettingsRepository,
    recogniserRepository: LocalRecogniserRepository,
    context: Context
): SettingsMyMusicViewModel() {

    private val context = context.applicationContext

    override val state = combine(
        settingsRepository.localRecogniserEnabled.asFlow(),
        settingsRepository.localRecogniserFolder.asFlow(),
        MyMusicWorker.getState(context),
        recogniserRepository.userTrackCount,
        flow { emit(recogniserRepository.getIncludedTracks()) }
    ) { enabled, folder, scanState, count, included ->
        State.Loaded(
            enabled,
            folder.takeIf { it.isNotBlank() }?.let { Uri.parse(it) },
            scanState,
            count,
            included
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, State.Loading)

    override fun onEnabledChanged(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.localRecogniserEnabled.set(enabled)
        }
    }

    override fun onFolderSelected(uri: Uri) {
        viewModelScope.launch {
            val flag = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flag)
            val previous = settingsRepository.localRecogniserFolder.get()
            settingsRepository.localRecogniserFolder.set(uri.toString())
            //The periodic backup may be using the same folder, and needs to keep its permission
            if(previous.isNotBlank() && previous != uri.toString()
                && previous != settingsRepository.periodicBackupUri.get()) {
                try {
                    context.contentResolver.releasePersistableUriPermission(
                        Uri.parse(previous), flag
                    )
                }catch (e: SecurityException) {
                    //Already revoked
                }
            }
            MyMusicWorker.start(context)
        }
    }

    override fun onScanClicked() {
        val state = state.value as? State.Loaded ?: return
        if(state.scanState is MyMusicWorker.State.Scanning) {
            MyMusicWorker.stop(context)
        }else{
            MyMusicWorker.start(context)
        }
    }

}
