package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

internal class LyricLookup(
    private val executor: Executor,
    private val cached: (String) -> LyricSources.Cached?,
    private val fetch: (LyricTrack) -> FoundLyrics?
) {
    private val pending = mutableMapOf<String, CompletableFuture<FoundLyrics?>>()

    fun find(track: LyricTrack): CompletableFuture<FoundLyrics?> {
        val result = synchronized(pending) {
            cached(track.id)?.let { return CompletableFuture.completedFuture(it.lyrics) }
            pending[track.id]?.let { return it }
            CompletableFuture<FoundLyrics?>().also { pending[track.id] = it }
        }
        try {
            executor.execute {
                try {
                    result.complete(fetch(track))
                } catch (failure: Throwable) {
                    result.completeExceptionally(failure)
                } finally {
                    synchronized(pending) { pending.remove(track.id) }
                }
            }
        } catch (failure: RejectedExecutionException) {
            synchronized(pending) { pending.remove(track.id) }
            result.completeExceptionally(failure)
        }
        return result
    }
}
