package com.windstrom5.rebit.desktop.settings

import com.windstrom5.rebit.desktop.player.DsdMode
import com.windstrom5.rebit.domain.model.DitherMode
import com.windstrom5.rebit.domain.model.ResamplerQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DesktopSettings(
    val outputKey: String? = null,
    val bufferMs: Int = 20,
    val dsdMode: DsdMode = DsdMode.NATIVE,
    /** Off = bit-perfect: nothing touches the samples, and volume is the DAC's. */
    val dspEnabled: Boolean = false,
    val eqGains: List<Float> = List(10) { 0f },
    val preampDb: Float = 0f,
    val volume: Float = 1f,
    val resamplerQuality: ResamplerQuality = ResamplerQuality.BALANCED,
    val ditherMode: DitherMode = DitherMode.TPDF,
    val libraryFolders: List<String> = emptyList(),
    val preferHiRes: Boolean = true,
) {
    /** Only when DSP is on AND something would actually change a sample. */
    val dspActive: Boolean
        get() = dspEnabled && (eqGains.any { it != 0f } || preampDb != 0f || volume < 0.999f)

    fun toJson(): JSONObject = JSONObject()
        .put("outputKey", outputKey ?: JSONObject.NULL)
        .put("bufferMs", bufferMs)
        .put("dsdMode", dsdMode.name)
        .put("dspEnabled", dspEnabled)
        .put("eqGains", JSONArray(eqGains.map { it.toDouble() }))
        .put("preampDb", preampDb.toDouble())
        .put("volume", volume.toDouble())
        .put("resamplerQuality", resamplerQuality.name)
        .put("ditherMode", ditherMode.name)
        .put("libraryFolders", JSONArray(libraryFolders))
        .put("preferHiRes", preferHiRes)

    companion object {
        fun fromJson(o: JSONObject): DesktopSettings {
            val d = DesktopSettings()
            fun <E : Enum<E>> enumOr(values: Array<E>, name: String?, fallback: E) = values.firstOrNull { it.name == name } ?: fallback
            val gains = o.optJSONArray("eqGains")
            val folders = o.optJSONArray("libraryFolders")
            return DesktopSettings(
                outputKey = o.optString("outputKey").takeIf { it.isNotEmpty() && !o.isNull("outputKey") },
                bufferMs = o.optInt("bufferMs", d.bufferMs).coerceIn(3, 200),
                dsdMode = enumOr(DsdMode.entries.toTypedArray(), o.optString("dsdMode"), d.dsdMode),
                dspEnabled = o.optBoolean("dspEnabled", d.dspEnabled),
                eqGains = if (gains != null && gains.length() == 10) List(10) { gains.optDouble(it, 0.0).toFloat() } else d.eqGains,
                preampDb = o.optDouble("preampDb", 0.0).toFloat(),
                volume = o.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f),
                resamplerQuality = enumOr(ResamplerQuality.entries.toTypedArray(), o.optString("resamplerQuality"), d.resamplerQuality),
                ditherMode = enumOr(DitherMode.entries.toTypedArray(), o.optString("ditherMode"), d.ditherMode),
                libraryFolders = (0 until (folders?.length() ?: 0)).map { folders!!.getString(it) },
                preferHiRes = o.optBoolean("preferHiRes", d.preferHiRes),
            )
        }
    }
}

/** %APPDATA%\Re-Bit: settings, library index, encrypted streaming credentials, stream cache. */
object AppDirs {
    val root: File by lazy {
        val base = System.getenv("APPDATA")?.let(::File) ?: File(System.getProperty("user.home"), ".rebit")
        File(base, "Re-Bit").apply { mkdirs() }
    }
    val cache: File by lazy {
        val base = System.getenv("LOCALAPPDATA")?.let(::File) ?: root
        File(base, "Re-Bit").apply { mkdirs() }
    }
}

class SettingsStore(private val file: File = File(AppDirs.root, "settings.json")) {
    private val _state = MutableStateFlow(load())
    val state: StateFlow<DesktopSettings> = _state.asStateFlow()
    val current: DesktopSettings get() = _state.value

    fun update(change: (DesktopSettings) -> DesktopSettings) {
        val next = change(_state.value)
        if (next == _state.value) return
        _state.value = next
        try {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(next.toJson().toString(2))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        } catch (_: Exception) {
            // Settings still apply for this session; the next change retries the write.
        }
    }

    private fun load(): DesktopSettings = try {
        if (file.isFile) DesktopSettings.fromJson(JSONObject(file.readText())) else DesktopSettings()
    } catch (_: Exception) {
        DesktopSettings()
    }
}
