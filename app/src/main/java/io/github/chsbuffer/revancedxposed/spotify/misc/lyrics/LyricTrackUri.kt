package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import java.net.URLDecoder

internal const val LOCAL_TRACK_URI_PREFIX = "spotify:local:"
private val catalogTrackId = Regex("[A-Za-z0-9]{22}")

internal fun lyricTrackId(uri: String): String? =
    if (uri.startsWith(LOCAL_TRACK_URI_PREFIX)) {
        uri.takeIf { localUriParts(it) != null }
    } else {
        uri.removePrefix("spotify:track:").takeIf(catalogTrackId::matches)
    }

internal fun lyricTrackForUri(
    uri: String,
    title: String?,
    artist: String?,
    album: String?,
    durationMs: Long?
): LyricTrack? {
    val id = lyricTrackId(uri) ?: return null
    val parts = localUriParts(id)
    fun tag(value: String?, index: Int): String? =
        value?.takeIf(String::isNotBlank)
            ?: parts?.get(index)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
                ?.takeIf(String::isNotBlank)

    val trackTitle = tag(title, 2) ?: return null
    val trackArtist = tag(artist, 0) ?: return null
    val seconds = parts?.get(3)?.toIntOrNull()?.takeIf { it > 0 }
    return LyricTrack(id, trackTitle, trackArtist, tag(album, 1), durationMs?.takeIf { it > 0 } ?: seconds?.times(1_000L))
}

private fun localUriParts(uri: String): List<String>? =
    if (uri.startsWith(LOCAL_TRACK_URI_PREFIX)) {
        uri.removePrefix(LOCAL_TRACK_URI_PREFIX).split(':', limit = 5).takeIf { it.size == 4 }
    } else null
