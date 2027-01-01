package com.kieronquinn.app.ambientmusicmod.ui.screens.lockscreen.action

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kieronquinn.app.ambientmusicmod.model.settings.BaseSettingsItem
import com.kieronquinn.app.ambientmusicmod.model.settings.BaseSettingsItemType
import com.kieronquinn.app.ambientmusicmod.repositories.SettingsRepository
import com.kieronquinn.app.ambientmusicmod.repositories.SettingsRepository.LockscreenOnTrackClicked
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

abstract class LockScreenActionViewModel: ViewModel() {

    companion object {
        const val ARG_LONG_PRESS = "longPress"
    }

    abstract val state: StateFlow<State>

    abstract fun setLongPress(longPress: Boolean)
    abstract fun onActionClicked(action: LockscreenOnTrackClicked)

    sealed class State {
        object Loading: State()
        data class Loaded(val action: LockscreenOnTrackClicked): State()
    }

    sealed class LockScreenActionSettingsItem(val type: ItemType): BaseSettingsItem(type) {

        data class Action(
            val action: LockscreenOnTrackClicked,
            val enabled: Boolean,
            val onClicked: (action: LockscreenOnTrackClicked) -> Unit
        ): LockScreenActionSettingsItem(ItemType.ACTION) {
            override fun equals(other: Any?): Boolean {
                return false
            }
        }

        enum class ItemType: BaseSettingsItemType {
            ACTION
        }
    }

}

class LockScreenActionViewModelImpl(
    settings: SettingsRepository
): LockScreenActionViewModel() {

    private val clickAction = settings.lockscreenOverlayClicked
    private val longClickAction = settings.lockscreenOverlayLongClicked

    private val longPress = MutableStateFlow(false)

    private val currentSetting
        get() = if(longPress.value) longClickAction else clickAction

    override val state = longPress.flatMapLatest {
        (if(it) longClickAction else clickAction).asFlow()
    }.map {
        State.Loaded(it)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, State.Loading)

    override fun setLongPress(longPress: Boolean) {
        this.longPress.value = longPress
    }

    override fun onActionClicked(action: LockscreenOnTrackClicked) {
        viewModelScope.launch {
            currentSetting.set(action)
        }
    }

}
