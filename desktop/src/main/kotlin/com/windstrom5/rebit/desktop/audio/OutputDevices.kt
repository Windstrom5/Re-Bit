package com.windstrom5.rebit.desktop.audio

import org.json.JSONObject

/** A WASAPI render endpoint and what it accepts. */
data class WasapiDevice(
    val id: String,
    val name: String,
    val isDefault: Boolean,
    val mixRate: Int,
    val mixChannels: Int,
    val mixBits: Int,
    /** Exclusive mode: sample rate -> valid bit depths the driver accepts. Empty when the
     *  device refuses exclusive mode altogether. */
    val exclusive: Map<Int, Set<Int>>,
)

data class AsioDriver(val name: String)

data class OutputDevices(val wasapi: List<WasapiDevice>, val asio: List<AsioDriver>) {
    companion object {
        val EMPTY = OutputDevices(emptyList(), emptyList())

        fun parse(json: String): OutputDevices {
            val o = JSONObject(json)
            val w = o.optJSONArray("wasapi")
            val a = o.optJSONArray("asio")
            val wasapi = (0 until (w?.length() ?: 0)).map { i ->
                val d = w!!.getJSONObject(i)
                val ex = d.optJSONArray("exclusive")
                val rates = (0 until (ex?.length() ?: 0)).associate { j ->
                    val r = ex!!.getJSONObject(j)
                    val bits = r.getJSONArray("bits")
                    r.getInt("rate") to (0 until bits.length()).map { bits.getInt(it) }.toSet()
                }
                WasapiDevice(
                    id = d.getString("id"),
                    name = d.optString("name", "Output device"),
                    isDefault = d.optBoolean("default"),
                    mixRate = d.optInt("mixRate"),
                    mixChannels = d.optInt("mixChannels"),
                    mixBits = d.optInt("mixBits"),
                    exclusive = rates,
                )
            }
            val asio = (0 until (a?.length() ?: 0)).map { AsioDriver(a!!.getJSONObject(it).getString("name")) }
            return OutputDevices(wasapi, asio)
        }
    }
}

/** Where audio goes. Stored in settings as [key]. */
sealed class OutputTarget {
    abstract val key: String
    abstract val label: String

    data class WasapiExclusive(val deviceId: String, val name: String) : OutputTarget() {
        override val key get() = "wasapi-exclusive:$deviceId"
        override val label get() = "$name · WASAPI exclusive"
    }

    data class WasapiShared(val deviceId: String, val name: String) : OutputTarget() {
        override val key get() = "wasapi-shared:$deviceId"
        override val label get() = "$name · WASAPI shared"
    }

    data class Asio(val driver: String) : OutputTarget() {
        override val key get() = "asio:$driver"
        override val label get() = "$driver · ASIO"
    }

    companion object {
        /** The default device, shared mode: plays on any PC, before anything is chosen. */
        val SYSTEM_DEFAULT = WasapiShared("", "System default")

        fun fromKey(key: String?, devices: OutputDevices): OutputTarget? {
            if (key.isNullOrEmpty()) return null
            val kind = key.substringBefore(':')
            val id = key.substringAfter(':')
            return when (kind) {
                "asio" -> devices.asio.firstOrNull { it.name == id }?.let { Asio(it.name) }
                "wasapi-exclusive" -> devices.wasapi.firstOrNull { it.id == id }?.let { WasapiExclusive(it.id, it.name) }
                "wasapi-shared" -> if (id.isEmpty()) SYSTEM_DEFAULT
                    else devices.wasapi.firstOrNull { it.id == id }?.let { WasapiShared(it.id, it.name) }
                else -> null
            }
        }
    }
}
