package com.windstrom5.rebit.desktop

import com.windstrom5.rebit.desktop.audio.AudioControl
import com.windstrom5.rebit.desktop.audio.NativeAudio
import com.windstrom5.rebit.desktop.audio.OutputDevices
import com.windstrom5.rebit.desktop.audio.OutputTarget
import com.windstrom5.rebit.desktop.karaoke.DesktopKaraoke
import com.windstrom5.rebit.desktop.library.Library
import com.windstrom5.rebit.desktop.player.DesktopPlayer
import com.windstrom5.rebit.desktop.settings.DesktopSettings
import com.windstrom5.rebit.desktop.settings.SettingsStore
import com.windstrom5.rebit.desktop.streaming.DesktopStreaming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Everything the window shows, created once at start-up. */
class AppModel {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore()
    val library = Library()
    val streaming = DesktopStreaming()

    private val _devices = MutableStateFlow(OutputDevices.EMPTY)
    val devices: StateFlow<OutputDevices> = _devices.asStateFlow()

    private val _deviceError = MutableStateFlow<String?>(null)
    val deviceError: StateFlow<String?> = _deviceError.asStateFlow()

    val target: OutputTarget
        get() = OutputTarget.fromKey(settings.current.outputKey, _devices.value) ?: OutputTarget.SYSTEM_DEFAULT

    val player = DesktopPlayer(
        settings = { settings.current },
        devices = { _devices.value },
        target = { target },
        streams = streaming,
    )

    val karaoke = DesktopKaraoke(player, scope)

    init {
        refreshDevices()
        streaming.preferHiRes = settings.current.preferHiRes
        // Anything that changes how samples reach the DAC re-plans the playing track.
        scope.launch {
            settings.state
                .map { Triple(it.outputKey, it.dsdMode, it.dspActive) to it.bufferMs }
                .distinctUntilChanged()
                .drop(1)
                .collect { player.reopen() }
        }
        scope.launch {
            settings.state.map { it.preferHiRes }.distinctUntilChanged().collect { streaming.preferHiRes = it }
        }
    }

    fun refreshDevices() {
        scope.launch {
            if (!NativeAudio.available) {
                _deviceError.value = "Native audio failed to load: ${NativeAudio.loadError}"
                return@launch
            }
            try {
                _devices.value = OutputDevices.parse(AudioControl.call { NativeAudio.listDevices() })
                _deviceError.value = null
            } catch (e: Exception) {
                _deviceError.value = e.message
            }
        }
    }

    fun updateSettings(change: (DesktopSettings) -> DesktopSettings) = settings.update(change)

    fun rescanLibrary() {
        scope.launch { library.rescan(settings.current.libraryFolders) }
    }
}
