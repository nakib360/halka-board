package com.nakib.halkaboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Update-check version comparison (pure logic, no Android). */
class UpdateVersionTest {

    @Test
    fun newerVersionsAreDetected() {
        assertTrue(UpdateCheck.isNewer("1.3.0", "1.2.0"))
        assertTrue(UpdateCheck.isNewer("v1.3.0", "1.2.0"))
        assertTrue(UpdateCheck.isNewer("1.2.1", "1.2.0"))
        assertTrue(UpdateCheck.isNewer("2.0.0", "1.9.9"))
        assertTrue(UpdateCheck.isNewer("1.10.0", "1.9.0"))
    }

    @Test
    fun sameOrOlderVersionsAreNotUpdates() {
        // The real GitHub Release at 1.2.0 ship time is v1.0.0:
        // installing 1.2.0 must not notify about the older release.
        assertFalse(UpdateCheck.isNewer("1.0.0", "1.2.0"))
        assertFalse(UpdateCheck.isNewer("v1.0.0", "1.2.0"))
        assertFalse(UpdateCheck.isNewer("1.2.0", "1.2.0"))
        assertFalse(UpdateCheck.isNewer("1.1.2", "1.2.0"))
    }

    @Test
    fun malformedTagsAreRejected() {
        assertFalse(UpdateCheck.isNewer(null, "1.2.0"))
        assertFalse(UpdateCheck.isNewer("", "1.2.0"))
        assertFalse(UpdateCheck.isNewer("latest", "1.2.0"))
        assertFalse(UpdateCheck.isNewer("1.3.0-beta", "1.2.0"))
        assertFalse(UpdateCheck.isNewer("v1.x.0", "1.2.0"))
    }

    @Test
    fun apkUrlFollowsReleaseNaming() {
        assertTrue(
            UpdateCheck.apkUrl("1.3.0") ==
                "https://github.com/nakib360/halka-board/releases/" +
                "download/v1.3.0/HalkaBoard-1.3.0.apk"
        )
    }
}
