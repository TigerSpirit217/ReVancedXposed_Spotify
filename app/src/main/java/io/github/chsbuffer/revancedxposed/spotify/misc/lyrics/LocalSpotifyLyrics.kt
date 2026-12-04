package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import io.github.chsbuffer.revancedxposed.hookMethod
import io.github.chsbuffer.revancedxposed.spotify.SpotifyHook
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal fun SpotifyHook.installLocalLyrics(
    bridge: ExternalLyricsBridge,
    codecs: Map<Method, SpotifyLyricsResponse>
): Boolean {
    val converters = runCatching { ::lyricsResponseConvertersFingerprint.dexMethodList }.getOrNull()
        ?.map { it.getMethodInstance(classLoader).apply { isAccessible = true } }
        ?.associateBy { it.parameterTypes.single() } ?: return false
    val requests = runCatching { ::lyricsLocalRequestMethodsFingerprint.dexMethodList }.getOrNull()
        ?.map { it.getMethodInstance(classLoader) } ?: return false
    val handlers = requests.mapNotNull { request ->
        val codec = codecs.entries.singleOrNull { (endpoint, _) ->
            request.declaringClass.declaredFields.any { it.type == endpoint.declaringClass }
        }?.value ?: return@mapNotNull null
        val converter = converters[codec.responseClass] ?: return@mapNotNull null
        Triple(request, codec, converter)
    }
    if (handlers.isEmpty() || !handlers.map { it.second }.containsAll(codecs.values)) return false
    val notFound = runCatching { spotifyLyricsNotFound(classLoader) }.getOrNull() ?: return false

    for ((request, codec, converter) in handlers) {
        request.hookMethod {
            before { param ->
                val uri = param.args[0] as? String ?: return@before
                if (!uri.startsWith(LOCAL_TRACK_URI_PREFIX)) return@before
                val track = bridge.localTrack(uri)
                param.result = if (track == null) bridge.failedSingle(notFound()) else bridge.afterLookup(track) { lyrics ->
                    val model = lyrics?.let { converter.invoke(null, codec.encode(it, track.durationMs)) }
                    model ?: throw notFound()
                }
            }
        }
    }
    return true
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
