package com.windstrom5.rebit.presentation.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.windstrom5.rebit.data.history.ArtistRankRow
import com.windstrom5.rebit.data.history.RankRange
import com.windstrom5.rebit.data.history.StatsMath
import com.windstrom5.rebit.data.settings.SettingsRepository
import com.windstrom5.rebit.presentation.components.ActivityBars
import com.windstrom5.rebit.presentation.components.LedBar
import com.windstrom5.rebit.presentation.components.MiniPlayerBar
import com.windstrom5.rebit.presentation.components.SegmentedTabs
import com.windstrom5.rebit.presentation.components.TrackArtwork
import com.windstrom5.rebit.presentation.components.rememberRemoteImage
import com.windstrom5.rebit.presentation.components.specLabel
import com.windstrom5.rebit.presentation.dialog.TutorialDialog
import com.windstrom5.rebit.presentation.theme.BackgroundInk
import com.windstrom5.rebit.presentation.theme.HifiBrass
import com.windstrom5.rebit.presentation.theme.OutlineStrong
import com.windstrom5.rebit.presentation.theme.SurfacePanel
import com.windstrom5.rebit.presentation.theme.SurfacePanelHigh
import com.windstrom5.rebit.presentation.theme.TextPrimary
import com.windstrom5.rebit.presentation.theme.TextSecondary
import com.windstrom5.rebit.presentation.viewmodel.HomeViewModel
import com.windstrom5.rebit.presentation.viewmodel.RankedTrack
import org.koin.androidx.compose.koinViewModel
import java.util.Calendar

private val PageMargin = 20.dp
private val GroupShape = RoundedCornerShape(16.dp)

/** Tabular figures so counts and durations line up. */
private fun TextStyle.tnum() = copy(fontFeatureSettings = "tnum")

/** One flat fill, no border, no gradient: the only container style on Home. */
private fun Modifier.group(): Modifier =
    padding(horizontal = PageMargin).fillMaxWidth().clip(GroupShape).background(SurfacePanel)

/** Home: what you've been listening to (top tracks/artists by Today / 7 days / 30 days / All time). */
@Composable
fun HomeScreen(
    onNavigateToPlayer: () -> Unit,
    onOpenWrapped: () -> Unit,
    onOpenNews: () -> Unit,
    onOpenLab: () -> Unit,
    onOpenStreaming: () -> Unit = {},
    viewModel: HomeViewModel = koinViewModel()
) {
    val range by viewModel.range.collectAsStateWithLifecycle()
    val topTracks by viewModel.topTracks.collectAsStateWithLifecycle()
    val topArtists by viewModel.topArtists.collectAsStateWithLifecycle()
    val totals by viewModel.totals.collectAsStateWithLifecycle()
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    val activity by viewModel.activity.collectAsStateWithLifecycle()
    val streak by viewModel.streakDays.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val artistImages by viewModel.artistImages.collectAsStateWithLifecycle()
    val newsPreview by viewModel.newsPreview.collectAsStateWithLifecycle()
    val newsUnread by viewModel.newsUnread.collectAsStateWithLifecycle()
    val hiResGems by viewModel.hiResGems.collectAsStateWithLifecycle()
    val rediscover by viewModel.rediscover.collectAsStateWithLifecycle()
    val gear by viewModel.gear.collectAsStateWithLifecycle()
    var editGear by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val settingsRepository = remember { SettingsRepository(context) }
    var showTutorial by remember { mutableStateOf(!settingsRepository.hasCompletedTutorial()) }
    var tutorialInitialStep by remember { mutableIntStateOf(0) }

    if (showTutorial) {
        TutorialDialog(
            initialStepIndex = tutorialInitialStep,
            onOpenStreaming = { showTutorial = false; onOpenStreaming() },
            onDismiss = { dontShowAgain ->
                if (dontShowAgain) {
                    settingsRepository.setTutorialCompleted(true)
                }
                showTutorial = false
            }
        )
    }

    com.windstrom5.rebit.presentation.dialog.AppUpdatePrompts(settingsRepository, blocked = showTutorial)

    val greeting = remember { StatsMath.greeting(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }
    var confirmReset by remember { mutableStateOf(false) }

    if (editGear) {
        GearDialog(initial = gear, onDismiss = { editGear = false }, onSave = { viewModel.saveGear(it); editGear = false })
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset listening history?") },
            text = { Text("This clears your rankings, streak and activity. Liked songs are kept. It can't be undone.") },
            confirmButton = {
                TextButton(onClick = { viewModel.clearHistory(); confirmReset = false }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } }
        )
    }

    Scaffold(
        containerColor = BackgroundInk,
        bottomBar = { MiniPlayerBar(onOpenPlayer = onNavigateToPlayer) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // ── Greeting ──
            item {
                Row(
                    Modifier
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                        .padding(start = PageMargin, end = 8.dp, top = 24.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(greeting, style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
                        if (totals.plays == 0 && range == RankRange.ALL) {
                            Text(
                                "Play something and your listening shows up here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }
                    IconButton(onClick = { tutorialInitialStep = 0; showTutorial = true }) {
                        Icon(Icons.AutoMirrored.Filled.HelpOutline, "Beginner guide", tint = TextSecondary)
                    }
                    IconButton(onClick = onOpenNews) {
                        BadgedBox(badge = { if (newsUnread > 0) Badge { Text(if (newsUnread > 9) "9+" else newsUnread.toString()) } }) {
                            Icon(Icons.Filled.Notifications, "Artist news", tint = TextSecondary)
                        }
                    }
                }
            }

            // ── Setup, recap and streaming: one list instead of stacked banners ──
            item {
                Column(Modifier.group()) {
                    LinkRow(
                        Icons.Filled.Usb,
                        "Set up bit-perfect USB output",
                        "Send audio straight to your USB DAC, past Android's 48 kHz resampler.",
                        onClick = { tutorialInitialStep = 0; showTutorial = true }
                    )
                    RowDivider()
                    LinkRow(
                        Icons.Filled.Radio,
                        "Streaming FAQ",
                        "Spotify, Tidal, Qobuz and free lossless radio.",
                        onClick = { tutorialInitialStep = 5; showTutorial = true }
                    )
                    RowDivider()
                    LinkRow(
                        Icons.Filled.Cloud,
                        "Stream with your account",
                        "Qobuz and Tidal lossless through the USB driver. Spotify via its app.",
                        onClick = onOpenStreaming
                    )
                    RowDivider()
                    LinkRow(
                        Icons.Filled.Insights,
                        "Wrapped",
                        "Weekly, monthly and yearly recaps you can save as images.",
                        onClick = onOpenWrapped
                    )
                }
            }

            // ── Range + headline numbers ──
            item {
                Column(
                    Modifier.padding(start = PageMargin, end = PageMargin, top = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    SegmentedTabs(
                        options = RankRange.entries.map { it.label },
                        selectedIndex = range.ordinal,
                        onSelect = { viewModel.setRange(RankRange.entries[it]) }
                    )
                    Row {
                        Stat("Listening", StatsMath.formatListening(totals.listenedMs), Modifier.weight(1f))
                        Stat("Plays", totals.plays.toString(), Modifier.weight(1f))
                        Stat("Day streak", "$streak ${if (streak == 1) "day" else "days"}", Modifier.weight(1f))
                    }
                }
            }

            // ── Top tracks ──
            item {
                Header(
                    title = "Top tracks",
                    subtitle = rangeSubtitle(range),
                    trailing = {
                        if (topTracks.any { it.available }) {
                            IconButton(onClick = { viewModel.playAll(topTracks, shuffle = true) }) {
                                Icon(Icons.Filled.Shuffle, "Shuffle top tracks", tint = TextSecondary)
                            }
                            IconButton(onClick = { viewModel.playAll(topTracks, shuffle = false) }) {
                                Icon(Icons.Filled.PlayArrow, "Play top tracks", tint = HifiBrass)
                            }
                        }
                    }
                )
            }
            if (topTracks.isEmpty()) {
                item { EmptyNote("Nothing here yet", "A song counts as a play after you've listened for 30 seconds.") }
            } else {
                items(topTracks.take(10), key = { "top-${it.row.filePath}" }) { item ->
                    RankRow(item) { viewModel.play(item, topTracks) }
                }
            }

            // ── Top artists ──
            if (topArtists.isNotEmpty()) {
                item { Header("Top artists", subtitle = rangeSubtitle(range)) }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = PageMargin),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items(topArtists.withIndex().toList(), key = { it.value.artist }) { (i, a) ->
                            ArtistChip(i + 1, a, artistImages[a.artist])
                        }
                    }
                }
            }

            // ── 14-day activity ──
            item {
                val values = activity.map { it.second }
                Header(
                    "Listening activity",
                    subtitle = "Last 14 days",
                    trailing = {
                        Text(
                            StatsMath.formatListening(values.sum()),
                            style = MaterialTheme.typography.titleMedium.tnum(),
                            color = TextPrimary,
                            modifier = Modifier.padding(end = 12.dp)
                        )
                    }
                )
            }
            item {
                Column(Modifier.padding(horizontal = PageMargin)) {
                    ActivityBars(activity.map { it.second }, accent = TextSecondary.copy(alpha = 0.6f))
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth()) {
                        val letters = "MTWTFSS"
                        activity.forEach { (day, _) ->
                            Text(
                                letters[((day + 3) % 7).toInt()].toString(),
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            // ── Recently played ──
            if (recent.isNotEmpty()) {
                item { Header("Recently played") }
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = PageMargin),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(recent, key = { "recent-${it.row.filePath}" }) { item ->
                            CoverTile(
                                filePath = item.row.filePath, title = item.row.title, artist = item.row.artist,
                                enabled = item.available, badge = null
                            ) { viewModel.play(item, recent) }
                        }
                    }
                }
            }

            // ── Artist news ──
            item {
                Header(
                    title = "Artist news",
                    subtitle = "New releases and headlines from your library",
                    trailing = { TextButton(onClick = onOpenNews) { Text("See all", color = HifiBrass) } }
                )
            }
            item {
                if (newsPreview.isEmpty()) {
                    Column(Modifier.group()) {
                        LinkRow(
                            Icons.Filled.Notifications,
                            "Release alerts",
                            "Get alerts when artists you listen to release new music.",
                            onClick = onOpenNews
                        )
                    }
                } else {
                    Column(Modifier.group().clickable(onClick = onOpenNews).padding(vertical = 8.dp)) {
                        newsPreview.forEach { n ->
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(n.artist, style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                                Text(n.title, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            // ── Hi-Res gems: owned but never played ──
            if (hiResGems.isNotEmpty()) {
                item { Header("Hi-res you haven't played", subtitle = "Your highest-resolution files with no plays yet") }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = PageMargin), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(hiResGems, key = { "gem-${it.filePath}" }) { t ->
                            CoverTile(
                                filePath = t.filePath, title = t.title, artist = t.artist, enabled = true,
                                badge = specLabel(t.pcm.sampleRateHz, t.pcm.bitDepth)
                            ) { viewModel.playOne(t, hiResGems) }
                        }
                    }
                }
            }

            // ── Rediscover ──
            if (rediscover.isNotEmpty()) {
                item { Header("Rediscover", subtitle = "Played often, not lately") }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = PageMargin), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(rediscover, key = { "redis-${it.row.filePath}" }) { item ->
                            CoverTile(
                                filePath = item.row.filePath, title = item.row.title, artist = item.row.artist,
                                enabled = item.available, badge = "${item.row.plays}× played"
                            ) { viewModel.play(item, rediscover) }
                        }
                    }
                }
            }

            // ── Liked songs, setup, lab ──
            item { Header("Your library and gear") }
            item {
                Column(Modifier.group()) {
                    LikedRow(
                        count = favorites.size,
                        onPlay = { viewModel.playTracksList(favorites, shuffle = false) },
                        onShuffle = { viewModel.playTracksList(favorites, shuffle = true) }
                    )
                    RowDivider()
                    GearRow(gear) { editGear = true }
                    RowDivider()
                    LinkRow(
                        Icons.Filled.GraphicEq,
                        "Listening lab",
                        "Test tones, sweep, pink noise, channel and polarity checks",
                        onClick = onOpenLab
                    )
                }
            }

            // ── Quality mix ──
            if (totals.plays > 0) {
                item { QualityMix(hiRes = totals.hiResPlays, total = totals.plays, range = range) }
            }

            // ── Privacy ──
            item {
                Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                    TextButton(onClick = { confirmReset = true }) {
                        Text("Reset listening history", color = TextSecondary)
                    }
                }
            }
        }
    }
}

private fun rangeSubtitle(range: RankRange) = when (range) {
    RankRange.TODAY -> "Since midnight"
    RankRange.WEEK -> "Last 7 days"
    RankRange.MONTH -> "Last 30 days"
    RankRange.ALL -> "All time"
}

/** Section heading: more space above than below, sentence case, no decoration. */
@Composable
private fun Header(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = PageMargin, end = 8.dp, top = 24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
        trailing?.invoke(this)
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(Modifier.padding(start = 56.dp), thickness = 1.dp, color = OutlineStrong.copy(alpha = 0.6f))
}

/** A tappable list row: neutral icon, title, one line of what it does, chevron. */
@Composable
private fun LinkRow(icon: ImageVector, title: String, body: String, onClick: () -> Unit) {
    ListRow(icon, title, body, Modifier.clickable(onClick = onClick)) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = TextSecondary)
    }
}

@Composable
private fun ListRow(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = TextSecondary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
            Text(body, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
        Text(value, style = MaterialTheme.typography.titleLarge.tnum(), color = TextPrimary, maxLines = 1)
    }
}

@Composable
private fun EmptyNote(title: String, body: String) {
    Column(Modifier.padding(horizontal = PageMargin, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun RankRow(item: RankedTrack, onClick: () -> Unit) {
    val row = item.row
    val alpha = if (item.available) 1f else 0.4f
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = item.available, onClick = onClick)
            .padding(horizontal = PageMargin, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            item.position.toString(),
            style = MaterialTheme.typography.titleSmall.tnum(),
            color = (if (item.position == 1) HifiBrass else TextSecondary).copy(alpha = alpha),
            textAlign = TextAlign.Center,
            modifier = Modifier.width(24.dp)
        )
        Spacer(Modifier.width(12.dp))
        TrackArtwork(
            uriString = row.filePath,
            title = row.title,
            artist = row.artist,
            isPlaying = false,
            isLarge = false,
            cornerRadius = 8.dp,
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                row.title,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary.copy(alpha = alpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                (row.artist ?: "Unknown artist") + if (!item.available) " · file missing" else "",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary.copy(alpha = alpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                "${row.plays} ${if (row.plays == 1) "play" else "plays"}",
                style = MaterialTheme.typography.labelLarge.tnum(),
                color = TextPrimary.copy(alpha = alpha)
            )
            Text(
                StatsMath.formatListening(row.listenedMs),
                style = MaterialTheme.typography.bodySmall.tnum(),
                color = TextSecondary.copy(alpha = alpha)
            )
        }
    }
}

@Composable
private fun ArtistChip(rank: Int, artist: ArtistRankRow, imageUrl: String?) {
    val image = rememberRemoteImage(imageUrl)
    Column(Modifier.width(88.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(SurfacePanelHigh),
            contentAlignment = Alignment.Center
        ) {
            if (image != null) {
                Image(image, artist.artist, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(
                    artist.artist.trim().take(1).uppercase(),
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextSecondary
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            artist.artist,
            style = MaterialTheme.typography.labelLarge,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Text(
            "#$rank · ${artist.plays} plays",
            style = MaterialTheme.typography.bodySmall.tnum(),
            color = TextSecondary,
            maxLines = 1
        )
    }
}

@Composable
private fun LikedRow(count: Int, onPlay: () -> Unit, onShuffle: () -> Unit) {
    ListRow(
        Icons.Filled.Favorite,
        "Liked songs",
        if (count == 0) "Tap the heart in the player to like a song"
        else "$count ${if (count == 1) "song" else "songs"}"
    ) {
        if (count > 0) {
            IconButton(onClick = onShuffle) { Icon(Icons.Filled.Shuffle, "Shuffle liked songs", tint = TextSecondary) }
            IconButton(onClick = onPlay) { Icon(Icons.Filled.PlayArrow, "Play liked songs", tint = HifiBrass) }
        }
    }
}

@Composable
private fun GearRow(gear: com.windstrom5.rebit.data.gear.Gear, onEdit: () -> Unit) {
    val summary = listOf(gear.headphones, gear.dac, gear.amp).filter { it.isNotBlank() }.joinToString(" · ")
    ListRow(
        Icons.Filled.Usb,
        "My setup",
        if (gear.isEmpty) "Add your headphones, DAC and amp. They appear on your Wrapped card." else summary,
        Modifier.clickable(onClick = onEdit)
    ) {
        Text(if (gear.isEmpty) "Add" else "Edit", style = MaterialTheme.typography.labelLarge, color = HifiBrass)
    }
}

@Composable
private fun QualityMix(hiRes: Int, total: Int, range: RankRange) {
    val pct = if (total == 0) 0 else (hiRes * 100f / total).toInt()
    Column(Modifier.padding(start = PageMargin, end = PageMargin, top = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hi-res share", style = MaterialTheme.typography.titleMedium, color = TextPrimary, modifier = Modifier.weight(1f))
            Text("$pct%", style = MaterialTheme.typography.titleMedium.tnum(), color = TextPrimary)
        }
        Spacer(Modifier.height(12.dp))
        LedBar(fraction = pct / 100f, color = HifiBrass, segments = 24)
        Spacer(Modifier.height(8.dp))
        Text(
            "$hiRes of $total plays (${rangeSubtitle(range).lowercase()}) were 24-bit or 96 kHz+",
            style = MaterialTheme.typography.bodySmall.tnum(),
            color = TextSecondary
        )
    }
}

@Composable
private fun CoverTile(
    filePath: String,
    title: String,
    artist: String?,
    enabled: Boolean,
    badge: String?,
    onClick: () -> Unit
) {
    val alpha = if (enabled) 1f else 0.4f
    Column(
        Modifier.width(116.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick)
    ) {
        Box {
            TrackArtwork(
                uriString = filePath, title = title, artist = artist,
                isPlaying = false, isLarge = false, cornerRadius = 12.dp, modifier = Modifier.size(116.dp)
            )
            if (badge != null) {
                Text(
                    badge,
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.labelLarge, color = TextPrimary.copy(alpha = alpha), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(artist ?: "Unknown artist", style = MaterialTheme.typography.bodySmall, color = TextSecondary.copy(alpha = alpha), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GearDialog(initial: com.windstrom5.rebit.data.gear.Gear, onDismiss: () -> Unit, onSave: (com.windstrom5.rebit.data.gear.Gear) -> Unit) {
    var hp by remember { mutableStateOf(initial.headphones) }
    var dac by remember { mutableStateOf(initial.dac) }
    var amp by remember { mutableStateOf(initial.amp) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("My setup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(hp, { hp = it }, label = { Text("Headphones / speakers") }, singleLine = true)
                OutlinedTextField(dac, { dac = it }, label = { Text("DAC") }, singleLine = true)
                OutlinedTextField(amp, { amp = it }, label = { Text("Amp") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(com.windstrom5.rebit.data.gear.Gear(hp, dac, amp)) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
