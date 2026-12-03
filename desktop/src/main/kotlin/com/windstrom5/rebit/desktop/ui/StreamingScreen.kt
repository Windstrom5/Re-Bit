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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.windstrom5.rebit.desktop.AppModel
import com.windstrom5.rebit.desktop.library.Track
import com.windstrom5.rebit.domain.model.AudioFileFormat
import com.windstrom5.rebit.streaming.StreamTrack
import com.windstrom5.rebit.streaming.StreamingProvider
import com.windstrom5.rebit.streaming.TidalClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.net.URI
import javax.swing.JFileChooser

// One accent for every provider: the service is named in the tab, it doesn't need its brand colour.
@Suppress("UNUSED_PARAMETER")
private fun accent(p: StreamingProvider) = Accent

private fun browse(url: String) = runCatching { Desktop.getDesktop().browse(URI(url)) }

@Composable
fun StreamingScreen(model: AppModel) {
    val streaming = model.streaming
    val signedIn by streaming.signedIn.collectAsState()
    val settings by model.settings.state.collectAsState()
    var tab by remember { mutableStateOf(0) }
    val provider = streaming.providers[tab]

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Streaming", color = TextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("Qobuz hi-res", color = TextSecondary, fontSize = 13.sp)
            Spacer(Modifier.width(8.dp))
            Switch(checked = settings.preferHiRes, onCheckedChange = { on -> model.updateSettings { it.copy(preferHiRes = on) } })
        }
        TabRow(selectedTabIndex = tab, containerColor = BackgroundInk, modifier = Modifier.padding(top = 8.dp)) {
            streaming.providers.forEachIndexed { i, p ->
                Tab(selected = tab == i, onClick = { tab = i }, text = {
                    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(p.displayName, color = if (tab == i) TextPrimary else TextSecondary)
                        if (p in signedIn) StatusDot(StatusGood, Modifier.padding(start = 8.dp))
                    }
                })
            }
        }
        Spacer(Modifier.height(14.dp))
        if (provider in signedIn) SearchPane(model, provider) else Box(Modifier.verticalScroll(rememberScrollState())) {
            when (provider) {
                StreamingProvider.QOBUZ -> QobuzSetup(model)
                StreamingProvider.TIDAL -> TidalSetup(model)
                StreamingProvider.APPLE_MUSIC -> AppleMusicSetup(model)
                StreamingProvider.SPOTIFY -> Unit
            }
        }
    }
}

@Composable
private fun SearchPane(model: AppModel, provider: StreamingProvider) {
    val scope = rememberCoroutineScope()
    var query by remember(provider) { mutableStateOf("") }
    var results by remember(provider) { mutableStateOf<List<StreamTrack>>(emptyList()) }
    var busy by remember(provider) { mutableStateOf(false) }
    var error by remember(provider) { mutableStateOf<String?>(null) }
    val player by model.player.state.collectAsState()

    fun run() {
        if (query.isBlank()) return
        busy = true; error = null
        scope.launch {
            try {
                results = withContext(Dispatchers.IO) { model.streaming.search(provider, query.trim()) }
                if (results.isEmpty()) error = "No results."
            } catch (e: Exception) {
                error = e.message ?: "Search failed."
            } finally {
                busy = false
            }
        }
    }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) },
                placeholder = { Text("Search ${provider.displayName}") },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = ::run, enabled = !busy && query.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = accent(provider))) {
                Text(if (busy) "Searching…" else "Search")
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { model.streaming.signOut(provider) }) { Text("Sign out", color = TextSecondary) }
        }
        if (provider == StreamingProvider.APPLE_MUSIC) {
            Text("Apple Music is DRM-protected: tracks open in the Apple Music app, so they are never bit-perfect.", color = TextTertiary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        error?.let { Text(it, color = StatusError, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(8.dp))
        val queue = remember(results) { results.filter { it.externalUrl == null && it.streamable }.map { it.toTrack() } }
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(results, key = { _, t -> t.remoteId }) { _, t ->
                val isCurrent = player.current?.path == t.uri
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (isCurrent) AccentDim.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable(enabled = t.streamable) {
                            val url = t.externalUrl
                            if (url != null) browse(url)
                            else model.player.play(queue, queue.indexOfFirst { it.path == t.uri })
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = if (t.streamable) TextPrimary else TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(t.artist, t.album).joinToString(" · "), color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Chip(t.qualityLabel, if (t.maxSampleRateHz > 48_000) Accent else TextSecondary)
                    if (t.externalUrl != null) Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open in Apple Music", tint = TextTertiary, modifier = Modifier.padding(start = 8.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(formatTime(t.durationMs), color = TextTertiary, fontSize = 12.sp, modifier = Modifier.width(48.dp))
                }
            }
        }
    }
}

private fun StreamTrack.toTrack() = Track(
    path = uri, title = title, artist = artist, album = album, trackNo = 0, durationMs = durationMs,
    format = AudioFileFormat.FLAC, sampleRate = maxSampleRateHz, bits = maxBitDepth, channels = 2,
)

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, secret: Boolean = false, lines: Int = 1) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) },
        singleLine = lines == 1, minLines = lines,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
}

/** Runs a sign-in step off the UI thread and reports its error. */
@Composable
private fun rememberAction(model: AppModel): Pair<Boolean, (suspend () -> Unit) -> Unit> {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    return busy to { block ->
        busy = true
        scope.launch {
            try { withContext(Dispatchers.IO) { block() } } finally { busy = false; model.streaming.refreshSessions() }
        }
    }
}

@Composable
private fun QobuzSetup(model: AppModel) {
    val q = model.streaming.qobuz
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var appId by remember { mutableStateOf(q.savedAppId) }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val (busy, act) = rememberAction(model)
    Panel(title = "Sign in to Qobuz") {
        Text("Hi-res FLAC is downloaded and played through the bit-perfect path. The password is used once and never stored.", color = TextSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        Field("Email or username", user, { user = it })
        Field("Password", pass, { pass = it }, secret = true)
        Field("App id", appId, { appId = it })
        Field("App secret", secret, { secret = it }, secret = true)
        error?.let { Text(it, color = StatusError, fontSize = 12.sp) }
        Button(
            onClick = { error = null; act { try { q.login(user, pass, appId, secret) } catch (e: Exception) { error = e.message } } },
            enabled = !busy && user.isNotBlank() && pass.isNotBlank() && appId.isNotBlank() && secret.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = accent(StreamingProvider.QOBUZ)),
        ) { Text(if (busy) "Signing in…" else "Sign in") }
    }
}

@Composable
private fun TidalSetup(model: AppModel) {
    val t = model.streaming.tidal
    var clientId by remember { mutableStateOf(t.savedClientId) }
    var secret by remember { mutableStateOf("") }
    var code by remember { mutableStateOf<TidalClient.DeviceCode?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val (busy, act) = rememberAction(model)
    Panel(title = "Sign in to Tidal") {
        Text("Uses Tidal's device sign-in: you approve Re:Bit in your browser. Playback is CD-quality FLAC.", color = TextSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        val c = code
        if (c == null) {
            Field("Client id", clientId, { clientId = it })
            Field("Client secret (optional)", secret, { secret = it }, secret = true)
            error?.let { Text(it, color = StatusError, fontSize = 12.sp) }
            Button(
                onClick = {
                    error = null
                    act {
                        try {
                            val dc = t.beginDeviceLogin(clientId, secret)
                            code = dc
                            browse(dc.verificationUrl)
                            t.completeDeviceLogin(dc)
                        } catch (e: Exception) {
                            error = e.message
                        } finally {
                            code = null
                        }
                    }
                },
                enabled = !busy && clientId.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = accent(StreamingProvider.TIDAL)),
            ) { Text("Get sign-in code") }
        } else {
            Text("Code", color = TextTertiary, fontSize = 12.sp)
            Text(c.userCode, color = accent(StreamingProvider.TIDAL), fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text("Approve it in the browser page that just opened. Waiting…", color = TextSecondary, fontSize = 13.sp)
            OutlinedButton(onClick = { browse(c.verificationUrl) }) { Text("Open the page again") }
        }
    }
}

@Composable
private fun AppleMusicSetup(model: AppModel) {
    val a = model.streaming.appleMusic
    var team by remember { mutableStateOf(a.savedTeamId) }
    var keyId by remember { mutableStateOf(a.savedKeyId) }
    var p8 by remember { mutableStateOf("") }
    var front by remember { mutableStateOf(a.storefront) }
    var error by remember { mutableStateOf<String?>(null) }
    val (busy, act) = rememberAction(model)
    Panel(title = "Connect Apple Music") {
        Text(
            "Search uses your own MusicKit key (Apple Developer account → Keys → MusicKit). Tracks open in the Apple Music app: it's DRM, so it can't be bit-perfect.",
            color = TextSecondary, fontSize = 13.sp,
        )
        Spacer(Modifier.height(10.dp))
        Field("Team ID", team, { team = it })
        Field("Key ID", keyId, { keyId = it })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Field("Private key (.p8 contents)", p8, { p8 = it }, lines = 3) }
            TextButton(onClick = {
                val chooser = JFileChooser().apply { dialogTitle = "Choose your MusicKit .p8 key" }
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) p8 = File(chooser.selectedFile.path).readText()
            }) { Text("Load .p8") }
        }
        Field("Storefront (country code)", front, { front = it })
        error?.let { Text(it, color = StatusError, fontSize = 12.sp) }
        Button(
            onClick = { error = null; act { try { a.configure(team, keyId, p8, front) } catch (e: Exception) { error = e.message } } },
            enabled = !busy && team.isNotBlank() && keyId.isNotBlank() && p8.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = accent(StreamingProvider.APPLE_MUSIC)),
        ) { Text(if (busy) "Checking key…" else "Connect") }
    }
}
