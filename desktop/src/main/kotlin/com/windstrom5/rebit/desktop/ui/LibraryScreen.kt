package com.windstrom5.rebit.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.windstrom5.rebit.desktop.AppModel
import java.io.File
import javax.swing.JFileChooser

@Composable
fun LibraryScreen(model: AppModel) {
    val tracks by model.library.tracks.collectAsState()
    val scan by model.library.scan.collectAsState()
    val settings by model.settings.state.collectAsState()
    val player by model.player.state.collectAsState()
    var query by remember { mutableStateOf("") }

    val shown = remember(tracks, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) tracks else tracks.filter {
            it.title.lowercase().contains(q) || it.artist.lowercase().contains(q) || it.album?.lowercase()?.contains(q) == true
        }
    }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Library", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(12.dp))
            Text("${tracks.size} tracks", color = TextTertiary)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = {
                chooseFolder()?.let { dir ->
                    model.updateSettings { it.copy(libraryFolders = (it.libraryFolders + dir.absolutePath).distinct()) }
                    model.rescanLibrary()
                }
            }) {
                Icon(Icons.Default.CreateNewFolder, null, Modifier.padding(end = 6.dp))
                Text("Add folder")
            }
            Spacer(Modifier.width(8.dp))
            Button(onClick = model::rescanLibrary, enabled = !scan.running && settings.libraryFolders.isNotEmpty()) {
                Icon(Icons.Default.Refresh, null, Modifier.padding(end = 6.dp))
                Text("Rescan")
            }
        }
        if (settings.libraryFolders.isNotEmpty()) {
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                settings.libraryFolders.forEach { dir ->
                    Row(
                        Modifier.background(SurfacePanel, RoundedCornerShape(8.dp)).padding(start = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(dir, color = TextSecondary, fontSize = 12.sp, maxLines = 1)
                        IconButton(onClick = {
                            model.updateSettings { it.copy(libraryFolders = it.libraryFolders - dir) }
                            model.rescanLibrary()
                        }) { Icon(Icons.Default.Close, "Remove folder", tint = TextTertiary) }
                    }
                }
            }
        }
        if (scan.running) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp), color = Accent)
            Text("Scanning… ${scan.scanned} files, ${scan.found} tracks  ${scan.current.orEmpty()}", color = TextTertiary, fontSize = 12.sp)
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            placeholder = { Text("Search title, artist or album") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
        )
        Spacer(Modifier.height(10.dp))

        if (tracks.isEmpty() && !scan.running) {
            Panel(title = "Get started") {
                Text("Add the folders that hold your music. Re:Bit reads FLAC, WAV, AIFF, ALAC, DSF/DFF, MP3 and AAC.", color = TextSecondary)
            }
            return@Column
        }

        val listState = rememberLazyListState()
        Box(Modifier.fillMaxSize()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(end = 12.dp)) {
                itemsIndexed(shown, key = { _, t -> t.path }) { i, t ->
                    val isCurrent = player.current?.path == t.path
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (isCurrent) AccentDim.copy(alpha = 0.5f) else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable { model.player.play(shown, i) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(t.title, color = if (isCurrent) Accent else TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(t.artist, t.album).joinToString(" · "), color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        t.format?.let { Chip(it.label) }
                        Spacer(Modifier.width(6.dp))
                        if (t.qualityLabel.isNotEmpty()) Chip(t.qualityLabel, if (t.format?.isDsd == true || t.sampleRate > 48_000) Accent else TextSecondary)
                        Spacer(Modifier.width(12.dp))
                        Text(formatTime(t.durationMs), color = TextTertiary, fontSize = 12.sp, modifier = Modifier.width(48.dp))
                    }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd))
        }
    }
}

private fun chooseFolder(): File? {
    val chooser = JFileChooser().apply {
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        dialogTitle = "Add a music folder"
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

@Suppress("unused")
private val keepButtonDefaults = ButtonDefaults
