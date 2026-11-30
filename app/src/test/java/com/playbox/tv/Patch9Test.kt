package com.playbox.tv

import org.junit.Assert.assertEquals
import org.junit.Test

/** Patch 1.3.2 (Lumen + the crash guard): the pure helpers behind the
 * new default player UI, the VLC crash guard, and the tab slide. */
class Patch9Test {

    private val item = VideoItem(
        path = "/storage/Movies/film.mp4",
        name = "film.mp4",
        durationMs = 7_200_000L,
        sizeBytes = 1_500_000_000L
    )

    @Test
    fun engineFor_media3IsTheDefaultWhenAvailable() {
        // 1.4.0: Media3 is the default again (the 1.3.x VLC default
        // is gone — it crashed on the M31). VLC is still routed for
        // FTP/SFTP and likely-unsupported files, and the user can
        // pick VLC as the default in Settings → Playback → Player.
        assertEquals(PlayerEngine.MEDIA3, engineFor(item, null, vlcAvailable = true))
        assertEquals(PlayerEngine.MEDIA3, engineFor(item, null))
    }

    @Test
    fun engineFor_staleVlcAttemptForcesMedia3WhenThereIsNoOverride() {
        // A VLC crash must never brick playback twice in a row.
        assertEquals(PlayerEngine.MEDIA3, engineFor(item, null, vlcAvailable = false))
    }

    @Test
    fun engineFor_explicitOverrideWinsEvenWhenVlcIsBlocked() {
        // The gear's explicit choice is the user's — the guard only
        // changes the default.
        assertEquals(PlayerEngine.VLC, engineFor(item, PlayerEngine.VLC, vlcAvailable = false))
        assertEquals(PlayerEngine.MEDIA3, engineFor(item, PlayerEngine.MEDIA3, vlcAvailable = false))
    }
    // 2.1.1 (nav pass, E6): tabSlideDirection was dead production
    // code (defined but never called — the tab switch is fade-only),
    // so its two tests tested dead code. Both the function and these
    // tests are removed. If a slide is reintroduced (C2), the
    // function and its tests come back with it.
}
