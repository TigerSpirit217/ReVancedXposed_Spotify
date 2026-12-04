package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LyricTrackUriTest {
    @Test
    fun decodesTheLocalUriAndKeepsItAsTheLookupKey() {
        val uri = "spotify:local:%E9%93%B6%E6%B2%B3+%2B+%E5%BF%AB%E9%80%92::Track%3A+Part+2:201"
        assertEquals(
            LyricTrack(uri, "Track: Part 2", "银河 + 快递", null, 201_000L),
            lyricTrackForUri(uri, null, null, null, null)
        )
    }

    @Test
    fun usesPlayerTagsAndKeepsDifferentLocalRecordingsSeparate() {
        val first = "spotify:local:Artist:Album:Song:201"
        val second = "spotify:local:Artist:Album:Song:202"
        assertEquals(
            LyricTrack(first, "Song", "Tagged artist", "Album", 201_500L),
            lyricTrackForUri(first, "", "Tagged artist", null, 201_500L)
        )
        assertEquals(second, lyricTrackId(second))
    }

    @Test
    fun rejectsUnmatchableLocalFilesAndKeepsCatalogIds() {
        val catalogId = "7u6txC6wKwnb9MLmUQDhG6"
        assertEquals(catalogId, lyricTrackId("spotify:track:$catalogId"))
        assertNull(lyricTrackId("spotify:episode:$catalogId"))
        assertNull(lyricTrackForUri("spotify:local::Album:Song:200", null, null, null, null))
        assertNull(lyricTrackForUri("spotify:local:%ZZ:Album:Song:200", null, null, null, null))
        assertNull(lyricTrackId("spotify:local:invalid"))
    }
}
