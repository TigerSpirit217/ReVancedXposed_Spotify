package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import org.junit.jupiter.api.Test
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LyricLookupTest {
    private val jobs = ArrayDeque<Runnable>()
    private val executor = Executor { jobs.addLast(it) }
    private val first = LyricTrack("first", "First track", "Artist", null, null)
    private val second = first.copy(id = "second", title = "Second track")
    private val lyrics = FoundLyrics("test", "Test", listOf(LyricLine(0, "Lyrics")))

    @Test
    fun cardAndLyricsRequestWaitForOneLookup() {
        val lookup = LyricLookup(executor, { null }) { lyrics }
        val card = lookup.find(first)
        val request = lookup.find(first)
        assertSame(card, request)
        assertFalse(card.isDone)

        jobs.single().run()
        assertSame(lyrics, card.join())
        assertSame(lyrics, request.join())
    }

    @Test
    fun completesTracksIndependentlyIncludingMisses() {
        val lookup = LyricLookup(executor, { null }) { if (it == first) lyrics else null }
        val oldTrack = lookup.find(first)
        val newTrack = lookup.find(second)

        jobs.removeLast().run()
        assertNull(newTrack.join())
        assertFalse(oldTrack.isDone)
        jobs.removeFirst().run()
        assertSame(lyrics, oldTrack.join())
    }

    @Test
    fun cachedHitsAndMissesCompleteWithoutWaitingForExecutor() {
        val lookup = LyricLookup(executor, {
            LyricSources.Cached(Long.MAX_VALUE, if (it == first.id) lyrics else null)
        }) { error("Unexpected lookup") }

        assertSame(lyrics, lookup.find(first).join())
        assertNull(lookup.find(second).join())
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun rejectedAndFailedLookupsAllowRetry() {
        var attempts = 0
        val rejectingExecutor = Executor { task ->
            if (attempts++ == 0) throw RejectedExecutionException()
            executor.execute(task)
        }
        val lookup = LyricLookup(rejectingExecutor, { null }) {
            if (attempts == 2) error("Provider failed")
            lyrics
        }
        assertTrue(lookup.find(first).isCompletedExceptionally)

        val failed = lookup.find(first)
        jobs.removeFirst().run()
        assertTrue(failed.isCompletedExceptionally)

        val retried = lookup.find(first)
        jobs.removeFirst().run()
        assertEquals(lyrics, retried.join())
    }
}
