package com.windstrom5.rebit.desktop.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runs against the real rebit_audio.dll on this machine (skipped where it can't load). */
class NativeAudioSmokeTest {

    @Test
    fun listsDevicesAndRoundTripsDpapi() {
        assumeTrue("native audio: ${NativeAudio.loadError}", NativeAudio.available)
        val json = AudioControl.call { NativeAudio.listDevices() }
        println(json)
        val devices = OutputDevices.parse(json)
        assertTrue("no WASAPI endpoints", devices.wasapi.isNotEmpty())

        val secret = "token-ü-123".toByteArray()
        val sealed = NativeAudio.dpapi(secret, true)
        assertTrue(!sealed.contentEquals(secret))
        assertArrayEquals(secret, NativeAudio.dpapi(sealed, false))
    }
}
