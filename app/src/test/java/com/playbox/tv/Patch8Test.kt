package com.playbox.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Patch 1.3.1: the pure helpers behind the two player UIs and the
 * Video information panel. */
class Patch8Test {

    @Test
    fun videoInfoRows_haveAllEightRowsInOrder() {
        val item = VideoItem(
            path = "/storage/Movies/film.mp4",
            name = "film.mp4",
            durationMs = 7_200_000L,
            sizeBytes = 1_500_000_000L
        )
        val rows = videoInfoRows(item, "1.4 GB", "1920×1080", 2, 1)
        assertEquals(
            listOf("File", "Format", "Size", "Date", "Duration", "Resolution", "Audio tracks", "Subtitle tracks"),
            rows.map { it.first }
        )
        assertEquals("film.mp4", rows[0].second)
        assertEquals("MP4", rows[1].second)
        assertEquals("1.4 GB", rows[2].second)
        assertEquals("—", rows[3].second)
        assertEquals("2:00:00", rows[4].second)
        assertEquals("1920×1080", rows[5].second)
        assertEquals("2", rows[6].second)
        assertEquals("1", rows[7].second)
    }

    @Test
    fun videoInfoRows_unknownResolutionShowsADash() {
        val item = VideoItem(path = "ftp://host/film.mkv", name = "film.mkv", durationMs = 60_000L)
        val rows = videoInfoRows(item, "100 MB", "", 1, 0)
        assertEquals("—", rows[5].second)
        assertTrue(rows[4].second.isNotBlank())
    }
}
