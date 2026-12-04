package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import io.github.chsbuffer.revancedxposed.MainHook
import io.github.chsbuffer.revancedxposed.callMethod
import io.github.chsbuffer.revancedxposed.hookMethod
import io.github.chsbuffer.revancedxposed.spotify.SpotifyHook
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Modifier

private const val TAG = "ReVancedXposed-Lyrics"

internal fun SpotifyHook.installLocalLyricsCard(bridge: ExternalLyricsBridge, lyricsModel: LocalSpotifyLyricsModel) {
    runCatching {
        val input = ::lyricsScrollInputFingerprint.method
        val card = LocalSpotifyLyricsCard(
            ::lyricsLocalScrollTrackFingerprint.field,
            ::lyricsLocalScrollResultFingerprint.member as Constructor<*>,
            ::lyricsLocalCardModelFingerprint.member as Constructor<*>,
            ::lyricsLocalCardItemFingerprint.member as Constructor<*>,
            lyricsModel
        )
        input.hookMethod {
            before { param ->
                val effect = param.args[0] ?: return@before
                val contextTrack = card.contextTrack(effect) ?: return@before
                val uri = contextTrack.callMethod("uri") as? String ?: return@before
                if (!uri.startsWith(LOCAL_TRACK_URI_PREFIX)) return@before
                val track = bridge.rememberContextTrack(contextTrack) ?: return@before

                // Render the same native card item as the catalog path, using the shared local lookup.
                param.result = bridge.afterLookup(track) { lyrics ->
                    card.result(effect, contextTrack, track, lyrics)
                }
            }
        }
    }.onFailure { MainHook.log(TAG, "Unable to hook local lyrics cards", it) }
}

internal class LocalSpotifyLyricsCard(
    private val trackField: Field,
    private val result: Constructor<*>,
    private val model: Constructor<*>,
    private val item: Constructor<*>,
    private val lyricsModel: LocalSpotifyLyricsModel
) {
    private val effectFields = trackField.declaringClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
    private val playback = effectFields.singleOrNull { it.type == String::class.java }
    private val position = effectFields.singleOrNull { it.type == result.parameterTypes.last() }

    init {
        listOfNotNull(trackField, playback, position).forEach { it.isAccessible = true }
        listOf(result, model, item).forEach { it.isAccessible = true }
    }

    fun contextTrack(effect: Any): Any? =
        if (trackField.declaringClass.isInstance(effect)) trackField.get(effect) else null

    fun result(effect: Any, contextTrack: Any, track: LyricTrack, lyrics: FoundLyrics?): Any {
        val card = lyrics?.let {
            runCatching {
                val metadata = contextTrack.callMethod("metadata") as? Map<*, *>
                val image = (metadata?.get("image_url") as? String).orEmpty()
                val playbackId = (playback?.get(effect) as? String) ?: "absent"
                val data = lyricsModel.encode(it, track.durationMs)
                item.newInstance(model.newInstance(data, track.id, playbackId, track.title, track.artist, image))
            }.onFailure { error -> MainHook.log(TAG, "Unable to build a local lyrics card", error) }.getOrNull()
        }
        return result.newInstance(contextTrack, null, listOfNotNull(card), emptyList<Any>(), position?.get(effect))
    }
}
