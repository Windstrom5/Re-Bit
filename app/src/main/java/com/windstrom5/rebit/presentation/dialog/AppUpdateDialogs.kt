package com.windstrom5.rebit.presentation.dialog

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.windstrom5.rebit.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/** Shown once after updating to this build. Rewrite on every release. */
private val WHATS_NEW = listOf(
    "Karaoke scoring: sing along and get scored against the song's real melody, with a live pitch lane and a result panel.",
    "4-stem separation (vocals, drums, bass, other) with the Spleeter U-Net model in the full edition.",
    "Karaoke on the Windows app too.",
    "Fixed: skipping tracks quickly could play the wrong song, or leave a song playing that Pause couldn't stop.",
    "The app now tells you when a newer version is out."
)

private const val RELEASES_API = "https://api.github.com/repos/Windstrom5/Re-Bit/releases?per_page=5"

/** Once per app launch, so going back to Home doesn't re-ask after "Later". */
private var updateCheckedThisLaunch = false

internal data class LatestRelease(val tag: String, val pageUrl: String)

internal object ReleaseVersion {
    private val PATTERN = Regex("""(\d+)\.(\d+)\.(\d+)(?:-beta\.(\d+))?""")

    /** True if release tag [candidate] (e.g. "v1.0.0-beta.4") is newer than [installed]
     *  (the app's versionName, which may carry a "-lite" suffix). A final release beats its betas. */
    fun isNewer(candidate: String, installed: String): Boolean {
        val a = key(candidate) ?: return false
        val b = key(installed) ?: return false
        for (i in a.indices) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    private fun key(v: String): List<Int>? {
        val m = PATTERN.find(v) ?: return null
        val (major, minor, patch, beta) = m.destructured
        return listOf(major.toInt(), minor.toInt(), patch.toInt(), beta.toIntOrNull() ?: Int.MAX_VALUE)
    }
}

/** Newest non-draft GitHub release (all Re:Bit releases are prereleases, so /latest can't be used). Null on any failure. */
private suspend fun fetchLatestRelease(): LatestRelease? = withContext(Dispatchers.IO) {
    runCatching {
        val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Re-Bit")
        }
        try {
            if (conn.responseCode != 200) return@runCatching null
            val releases = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            (0 until releases.length()).map { releases.getJSONObject(it) }
                .firstOrNull { !it.optBoolean("draft") }
                ?.let { LatestRelease(it.getString("tag_name"), it.getString("html_url")) }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}

private fun installedVersion(context: Context): Pair<Long, String> {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    @Suppress("DEPRECATION")
    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
    return code to (info.versionName ?: "")
}

/**
 * "What's new" once after an update, then an "Update available" prompt when GitHub has a newer
 * release. Shows nothing while [blocked] (the first-run tutorial is open).
 */
@Composable
fun AppUpdatePrompts(settingsRepository: SettingsRepository, blocked: Boolean) {
    val context = LocalContext.current
    val (versionCode, versionName) = remember { installedVersion(context) }
    var showWhatsNew by remember {
        val updated = settingsRepository.lastSeenVersionCode() < versionCode
        // A fresh install gets the tutorial instead; release notes only matter to people who updated.
        val freshInstall = !settingsRepository.hasCompletedTutorial()
        if (updated && freshInstall) settingsRepository.setLastSeenVersionCode(versionCode)
        mutableStateOf(updated && !freshInstall)
    }
    var update by remember { mutableStateOf<LatestRelease?>(null) }

    LaunchedEffect(Unit) {
        if (updateCheckedThisLaunch) return@LaunchedEffect
        updateCheckedThisLaunch = true
        update = fetchLatestRelease()?.takeIf { ReleaseVersion.isNewer(it.tag, versionName) }
    }

    if (blocked) return

    if (showWhatsNew) {
        val close = { settingsRepository.setLastSeenVersionCode(versionCode); showWhatsNew = false }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("What's new in $versionName") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WHATS_NEW.forEach { Text("• $it") }
                }
            },
            confirmButton = { TextButton(onClick = close) { Text("Got it") } }
        )
        return
    }

    update?.let { release ->
        AlertDialog(
            onDismissRequest = { update = null },
            title = { Text("Update available") },
            text = {
                Text(
                    "Re:Bit ${release.tag.removePrefix("v")} is out (you have $versionName). " +
                        "Download the APK for your edition from the release page and install it over this one."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.pageUrl))) }
                    update = null
                }) { Text("Download") }
            },
            dismissButton = { TextButton(onClick = { update = null }) { Text("Later") } }
        )
    }
}
