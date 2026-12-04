package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import io.github.chsbuffer.revancedxposed.hookMethod
import io.github.chsbuffer.revancedxposed.spotify.SpotifyHook
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal fun SpotifyHook.installLocalLyrics(
    bridge: ExternalLyricsBridge,
    codecs: Map<Method, SpotifyLyricsResponse>
): LocalSpotifyLyricsModel? {
    val converters = ::lyricsResponseConvertersFingerprint.dexMethodList
        .map { it.getMethodInstance(classLoader).apply { isAccessible = true } }
        .associateBy { it.parameterTypes.single() }
    val requests = ::lyricsLocalRequestMethodsFingerprint.dexMethodList.map { it.getMethodInstance(classLoader) }
    val handlers = requests.mapNotNull { request ->
        val codec = codecs.entries.singleOrNull { (endpoint, _) ->
            request.declaringClass.declaredFields.any { it.type == endpoint.declaringClass }
        }?.value ?: return@mapNotNull null
        val converter = converters[codec.responseClass] ?: return@mapNotNull null
        request to LocalSpotifyLyricsModel(codec, converter)
    }
    val models = handlers.map { it.second }
    if (models.isEmpty() || !models.map { it.codec }.containsAll(codecs.values)) return null
    val notFound = spotifyLyricsNotFound(classLoader)

    for ((request, model) in handlers) {
        request.hookMethod {
            before { param ->
                val uri = param.args[0] as? String ?: return@before
                if (!uri.startsWith(LOCAL_TRACK_URI_PREFIX)) return@before
                val track = bridge.localTrack(uri)
                param.result = if (track == null) bridge.failedSingle(notFound()) else bridge.afterLookup(track) { lyrics ->
                    lyrics?.let { model.encode(it, track.durationMs) } ?: throw notFound()
                }
            }
        }
    }
    return models.firstOrNull { it.codec.responseClass.name == LYRICS_V3 } ?: models.first()
}

internal class LocalSpotifyLyricsModel(val codec: SpotifyLyricsResponse, private val converter: Method) {
    fun encode(lyrics: FoundLyrics, durationMs: Long?): Any =
        checkNotNull(converter.invoke(null, codec.encode(lyrics, durationMs)))
}

private fun spotifyLyricsNotFound(loader: ClassLoader): () -> Throwable {
    val exception = loader.loadClass("retrofit2.HttpException")
    val constructor = exception.declaredConstructors.single { it.parameterCount == 1 }
    val response = constructor.parameterTypes.single()
    val error = response.declaredMethods.single {
        Modifier.isStatic(it.modifiers) && it.returnType == response &&
            it.parameterCount == 2 && it.parameterTypes[0] == Int::class.javaPrimitiveType
    }.apply { isAccessible = true }
    val body = error.parameterTypes[1]
    val empty = body.declaredFields.single {
        Modifier.isStatic(it.modifiers) && body.isAssignableFrom(it.type)
    }.apply { isAccessible = true }.get(null)
    return { constructor.newInstance(error.invoke(null, 404, empty)) as Throwable }
}
