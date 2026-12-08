package com.windstrom5.rebit.presentation.dialog

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseVersionTest {

    @Test
    fun `newer beta, final and patch releases are offered`() {
        assertTrue(ReleaseVersion.isNewer("v1.0.0-beta.3", "1.0.0-beta.2"))
        assertTrue(ReleaseVersion.isNewer("v1.0.0-beta.10", "1.0.0-beta.9"))
        assertTrue(ReleaseVersion.isNewer("v1.0.0", "1.0.0-beta.9"))
        assertTrue(ReleaseVersion.isNewer("v1.0.1", "1.0.0"))
    }

    @Test
    fun `same or older releases are not offered, lite suffix ignored`() {
        assertFalse(ReleaseVersion.isNewer("v1.0.0-beta.3", "1.0.0-beta.3-lite"))
        assertFalse(ReleaseVersion.isNewer("v1.0.0-beta.2", "1.0.0-beta.3"))
        assertFalse(ReleaseVersion.isNewer("v1.0.0-beta.9", "1.0.0"))
        assertFalse(ReleaseVersion.isNewer("nightly", "1.0.0-beta.3"))
    }
}
