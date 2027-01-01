package com.kieronquinn.app.ambientmusicmod.ui.screens.settings.mymusic

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kieronquinn.app.ambientmusicmod.R
import com.kieronquinn.app.ambientmusicmod.components.recogniser.FingerprintedTrack
import com.kieronquinn.app.ambientmusicmod.model.settings.BaseSettingsItem
import com.kieronquinn.app.ambientmusicmod.model.settings.GenericSettingsItem
import com.kieronquinn.app.ambientmusicmod.ui.base.BackAvailable
import com.kieronquinn.app.ambientmusicmod.ui.base.settings.BaseSettingsFragment
import com.kieronquinn.app.ambientmusicmod.ui.screens.settings.SettingsAdapter
import com.kieronquinn.app.ambientmusicmod.ui.screens.settings.mymusic.SettingsMyMusicViewModel.State
import com.kieronquinn.app.ambientmusicmod.utils.extensions.whenResumed
import com.kieronquinn.app.ambientmusicmod.work.MyMusicWorker
import org.koin.androidx.viewmodel.ext.android.viewModel

class SettingsMyMusicFragment: BaseSettingsFragment(), BackAvailable {

    override val addAdditionalPadding = true

    private val viewModel by viewModel<SettingsMyMusicViewModel>()

    private val folderPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
            if(it == null) return@registerForActivityResult
            viewModel.onFolderSelected(it)
        }

    override val adapter by lazy {
        SettingsAdapter(binding.settingsBaseRecyclerView, emptyList())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        handleState(viewModel.state.value)
        whenResumed {
            viewModel.state.collect {
                handleState(it)
            }
        }
    }

    private fun handleState(state: State) {
        binding.settingsBaseLoading.isVisible = state is State.Loading
        binding.settingsBaseRecyclerView.isVisible = state is State.Loaded
        if(state is State.Loaded) {
            adapter.update(loadItems(state), binding.settingsBaseRecyclerView)
        }
    }

    private fun loadItems(state: State.Loaded): List<BaseSettingsItem> = listOfNotNull(
        GenericSettingsItem.Switch(
            state.enabled,
            getString(R.string.my_music_switch),
            viewModel::onEnabledChanged
        ),
        GenericSettingsItem.Setting(
            getString(R.string.my_music_folder),
            state.folder?.getFolderName() ?: getString(R.string.my_music_folder_content),
            R.drawable.ic_backup_periodic_location,
            onClick = ::onFolderClicked
        ),
        if(state.folder != null) {
            GenericSettingsItem.Setting(
                getString(R.string.my_music_scan),
                state.getScanContent(),
                R.drawable.ic_music_database,
                onClick = viewModel::onScanClicked
            )
        }else null,
        GenericSettingsItem.Setting(
            getString(R.string.my_music_included),
            getString(R.string.my_music_included_content, state.includedTracks.size),
            R.drawable.ic_ambient_music,
            onClick = { showIncludedTracks(state.includedTracks) }
        )
    )

    private fun State.Loaded.getScanContent(): String {
        val count = getString(R.string.my_music_count, trackCount)
        return when(scanState) {
            is MyMusicWorker.State.Scanning -> if(scanState.total > 0) {
                getString(R.string.my_music_scanning_stop, scanState.done, scanState.total)
            }else getString(R.string.my_music_scanning_start)
            is MyMusicWorker.State.Failed -> getString(R.string.my_music_failed)
            is MyMusicWorker.State.Finished -> if(scanState.unreadable > 0) {
                getString(R.string.my_music_unreadable, count, scanState.unreadable)
            }else count
            is MyMusicWorker.State.Idle -> count
        }
    }

    private fun onFolderClicked() {
        try {
            folderPickerLauncher.launch(null)
        }catch (e: ActivityNotFoundException) {
            Toast.makeText(requireContext(), R.string.my_music_no_picker, Toast.LENGTH_LONG).show()
        }
    }

    private fun Uri.getFolderName(): String {
        return DocumentsContract.getTreeDocumentId(this).substringAfter(":").ifBlank { toString() }
    }

    private fun showIncludedTracks(tracks: List<FingerprintedTrack>) {
        val list = tracks.groupBy { it.artist }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { (artist, songs) ->
                artist + songs.joinToString("") { "\n  ${it.title} (${it.licence})" }
            }.joinToString("\n\n")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.my_music_included)
            .setMessage(getString(R.string.my_music_included_dialog, list))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

}
