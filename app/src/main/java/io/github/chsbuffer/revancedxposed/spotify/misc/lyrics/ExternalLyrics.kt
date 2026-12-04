package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import android.media.MediaMetadata
import android.media.session.MediaSession
import android.util.LruCache
import io.github.chsbuffer.revancedxposed.callMethod
import io.github.chsbuffer.revancedxposed.hookMethod
import io.github.chsbuffer.revancedxposed.spotify.SpotifyHook
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Proxy
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

fun SpotifyHook.ExternalLyrics() {
    val bridge = ExternalLyricsBridge(classLoader, LyricSources(lyricsBetterLyrics, lyricsNetEase))
    val invocation = ::lyricsRetrofitInvocationFingerprint.dexMethod.let {
        classLoader.loadClass(it.className).getDeclaredMethod(
            it.name, Any::class.java, Method::class.java, Array<Any>::class.java
        )
    }
    val codecs = ::lyricsServiceMethodsFingerprint.dexMethodList.mapNotNull {
        val method = it.getMethodInstance(classLoader)
        val result = (method.genericReturnType as? ParameterizedType)
            ?.actualTypeArguments?.singleOrNull() as? Class<*> ?: return@mapNotNull null
        if (result.name != LYRICS_V2 && result.name != LYRICS_V3) return@mapNotNull null
        method to SpotifyLyricsResponse(result)
    }.toMap()
    check(codecs.isNotEmpty()) { "No Spotify lyrics service methods matched" }
    val availability = ::trackLyricsAvailabilityFingerprint.method
    // Hook the requests themselves so existing Retrofit proxies are covered too.
    invocation.hookMethod {
        after { param ->
            if (param.throwable != null) return@after
            val method = param.args[1] as? Method ?: return@after
            val codec = codecs[method] ?: return@after
            val request = param.result ?: return@after
            val trackId = (param.args[2] as? Array<*>)?.firstOrNull() as? String ?: return@after
            param.result = bridge.withFallback(request, codec, trackId)
        }
    }
    availability.hookMethod {
        after { param ->
            if (param.throwable != null) return@after
            val track = param.args[0] ?: return@after
            if (bridge.rememberContextTrack(track) != null && param.result == false) param.result = true
        }
    }
    MediaSession::class.java.getMethod("setMetadata", MediaMetadata::class.java).hookMethod {
        after { param ->
            val metadata = param.args[0] as? MediaMetadata ?: return@after
            bridge.rememberMediaMetadata(metadata)
        }
    }
    installLyricsCard(bridge)
}

internal class ExternalLyricsBridge(loader: ClassLoader, sources: LyricSources) {
    private val trackId = Regex("[A-Za-z0-9]{22}")
    private val tracks = LruCache<String, LyricTrack>(24)
    private val lookup = LyricLookup(
        ThreadPoolExecutor(
            2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(12),
            { task -> Thread(task, "ReVancedXposed-Lyrics").apply { isDaemon = true } }
        ).apply { allowCoreThreadTimeOut(true) },
        sources::cached,
        sources::find
    )

    private val function = loader.loadClass("io.reactivex.rxjava3.functions.Function")
    private val single = loader.loadClass("io.reactivex.rxjava3.core.Single")
    private val onSubscribe = loader.loadClass("io.reactivex.rxjava3.core.SingleOnSubscribe")
    private val emitter = loader.loadClass("io.reactivex.rxjava3.core.SingleEmitter")
    private val httpError = loader.loadClass("retrofit2.HttpException")
    private val create = single.getMethod("create", onSubscribe)
    private val error = single.getMethod("error", Throwable::class.java)
    private val resume = single.getMethod("onErrorResumeNext", function)
    private val flatMap by lazy { single.getMethod("flatMap", function) }
    private val just by lazy { single.getMethod("just", Any::class.java) }
    private val isDisposed = emitter.getMethod("isDisposed")
    private val onSuccess = emitter.getMethod("onSuccess", Any::class.java)
    private val tryOnError = emitter.getMethod("tryOnError", Throwable::class.java)

    fun rememberContextTrack(track: Any): LyricTrack? {
        val id = track.callMethod("uri")?.toString()?.removePrefix("spotify:track:") ?: return null
        if (!trackId.matches(id)) return null
        val metadata = track.callMethod("metadata") as? Map<*, *> ?: return null
        val title = (metadata["title"] as? String)?.takeIf(String::isNotBlank)
        val artist = (metadata["artist_name"] as? String)?.takeIf(String::isNotBlank)
        if (title == null || artist == null) return tracks.get(id)
        val album = (metadata["album_title"] as? String)?.takeIf(String::isNotBlank)
        val duration = metadata["duration"]?.toString()?.toLongOrNull()?.takeIf { it > 0 }
        return remember(LyricTrack(id, title, artist, album, duration))
    }

    fun rememberMediaMetadata(metadata: MediaMetadata) {
        val id = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.removePrefix("spotify:track:") ?: return
        if (!trackId.matches(id)) return
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf(String::isNotBlank) ?: return
        val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf(String::isNotBlank) ?: return
        val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM)?.takeIf(String::isNotBlank)
        val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 }
        remember(LyricTrack(id, title, artist, album, duration))
    }

    @Synchronized
    private fun remember(track: LyricTrack): LyricTrack {
        val old = tracks.get(track.id)
        val merged = track.copy(
            album = track.album ?: old?.album,
            durationMs = track.durationMs ?: old?.durationMs
        )
        tracks.put(track.id, merged)
        return merged
    }

    fun withFallback(request: Any, codec: SpotifyLyricsResponse, trackUri: String): Any {
        val id = trackUri.removePrefix("spotify:track:")
        if (!trackId.matches(id)) return request

        val resumeOnMissing = singleCallback(function, "apply") { cause ->
            val failure = cause as Throwable
            val track = tracks.get(id)
            val missing = httpError.isInstance(failure) &&
                (failure.message == "HTTP 404" || failure.message?.startsWith("HTTP 404 ") == true)
            if (missing && track != null) afterLookup(track) { lyrics ->
                runCatching { lyrics?.let { codec.encode(it, track.durationMs) } }.getOrNull()
                    ?: throw failure
            } else error.invoke(null, failure)
        }
        return checkNotNull(resume.invoke(request, resumeOnMissing))
    }

    fun flatMapSingle(request: Any, mapper: (Any) -> Any): Any =
        checkNotNull(flatMap.invoke(request, singleCallback(function, "apply", mapper)))

    fun singleOf(value: Any): Any = checkNotNull(just.invoke(null, value))

    fun afterLookup(track: LyricTrack, result: (FoundLyrics?) -> Any): Any {
        val subscribe = singleCallback(onSubscribe, "subscribe") { callback ->
            if (isDisposed.invoke(callback) != true) {
                lookup.find(track).whenComplete { lyrics, _ ->
                    if (isDisposed.invoke(callback) == true) return@whenComplete
                    runCatching { result(lyrics) }.fold(
                        onSuccess = { onSuccess.invoke(callback, it) },
                        onFailure = { tryOnError.invoke(callback, it) }
                    )
                }
            }
            null
        }
        return checkNotNull(create.invoke(null, subscribe))
    }

    private fun singleCallback(type: Class<*>, name: String, call: (Any) -> Any?): Any =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method: Method, args ->
            when (method.name) {
                name -> call(requireNotNull(args?.firstOrNull()))
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "ExternalLyricsCallback"
                else -> null
            }
        }
}
