package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

internal class LyricLookup(
    private val executor: Executor,
    private val cached: (String) -> LyricSources.Cached?,
    private val fetch: (LyricTrack) -> FoundLyrics?
) {
    private class Pending {
        val result = CompletableFuture<FoundLyrics?>()
        val observers = mutableListOf<() -> Boolean>()
    }

    private val pending = mutableMapOf<String, Pending>()

    fun find(track: LyricTrack, isObserved: () -> Boolean = { true }): CompletableFuture<FoundLyrics?> {
        val request = synchronized(pending) {
            cached(track.id)?.let { return CompletableFuture.completedFuture(it.lyrics) }
            pending[track.id]?.let {
                it.observers.add(isObserved)
                return it.result
            }
            Pending().also {
                it.observers.add(isObserved)
                pending[track.id] = it
            }
        }
        try {
            executor.execute {
                try {
                    val observed = synchronized(pending) {
                        request.observers.any { it() }.also {
                            if (!it) pending.remove(track.id)
                        }
                    }
                    request.result.complete(if (observed) fetch(track) else null)
                } catch (failure: Throwable) {
                    request.result.completeExceptionally(failure)
                } finally {
                    synchronized(pending) { pending.remove(track.id, request) }
                }
            }
        } catch (failure: RejectedExecutionException) {
            synchronized(pending) { pending.remove(track.id, request) }
            request.result.completeExceptionally(failure)
        }
        return request.result
    }
}
