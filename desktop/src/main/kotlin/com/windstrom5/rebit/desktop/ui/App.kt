package com.windstrom5.rebit.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.windstrom5.rebit.desktop.AppModel

private enum class Page(val title: String, val icon: ImageVector) {
    LIBRARY("Library", Icons.Default.LibraryMusic),
    STREAMING("Streaming", Icons.Default.Cloud),
    OUTPUT("Output", Icons.Default.Speaker),
    SOUND("Sound", Icons.Default.Equalizer),
    KARAOKE("Karaoke", Icons.Default.Mic),
}

@Composable
fun App(model: AppModel) {
    var page by remember { mutableStateOf(Page.LIBRARY) }
    var signal by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(BackgroundInk)) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            NavigationRail(Modifier.fillMaxHeight(), containerColor = SurfaceInk) {
                Page.entries.forEach { p ->
                    NavigationRailItem(selected = !signal && page == p, onClick = { page = p; signal = false }, icon = { Icon(p.icon, null) }, label = { Text(p.title) })
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (signal) SignalView(model) else when (page) {
                    Page.LIBRARY -> LibraryScreen(model)
                    Page.STREAMING -> StreamingScreen(model)
                    Page.OUTPUT -> OutputScreen(model)
                    Page.SOUND -> SoundScreen(model)
                    Page.KARAOKE -> KaraokeScreen(model)
                }
            }
        }
        NowPlayingBar(model, signalOpen = signal, onToggleSignal = { signal = !signal })
    }
}
