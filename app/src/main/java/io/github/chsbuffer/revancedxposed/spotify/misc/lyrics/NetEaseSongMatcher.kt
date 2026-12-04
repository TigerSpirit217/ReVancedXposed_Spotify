package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

internal class NetEaseSongMatcher(private val metadata: LyricMetadata) {
    private data class Match(
        val id: Long,
        val exactTitle: Boolean,
        val artistMatches: Boolean,
        val albumMatches: Boolean,
        val durationDifferenceMs: Long
    )

    fun rank(songs: List<JSONObject>, track: LyricTrack, retry: Boolean): List<Long> {
        val title = metadata.key(track.title)
        val artist = metadata.key(track.artist)
        if (title.isEmpty() || artist.isEmpty()) return emptyList()
        val listedArtists = metadata.artistKeys(track.artist)
        val album = track.album?.let(metadata::key)?.takeIf(String::isNotEmpty)
        val versionedTitle = hasRecordingVersionSuffix(track.title)

        val matches = songs.mapNotNull { song ->
            val id = song.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
            val primaryTitle = song.optString("name")
            val primaryTitleMatches = metadata.key(primaryTitle) == title
            val translatedTitleMatches = song.optJSONArray("tns").names().any { metadata.key(it) == title } &&
                hasRecordingVersionSuffix(primaryTitle) == versionedTitle
            val exactTitle = primaryTitleMatches || translatedTitleMatches
            if (!exactTitle && (!retry || titleWithoutSuffix(primaryTitle)?.let(metadata::key) != title)) {
                return@mapNotNull null
            }

            val artistArray = song.optJSONArray("ar") ?: return@mapNotNull null
            val credits = (0 until artistArray.length()).mapNotNull { artistArray.optJSONObject(it) }
            val artists = credits.map { metadata.key(it.optString("name")) }.filter(String::isNotEmpty).distinct()
            if (artists.isEmpty()) return@mapNotNull null
            val translatedArtists = credits.flatMap { it.optJSONArray("tns").names() }.map(metadata::key)
            val artistMatches = artist in artists || artist in translatedArtists ||
                artists.joinToString("") == artist || listedArtists == artists.toSet()
            val albumMatches = album != null && metadata.key(song.optJSONObject("al")?.optString("name").orEmpty()) == album
            val duration = song.optLong("dt").takeIf { it > 0 }
            val difference = if (track.durationMs != null && duration != null) {
                abs(track.durationMs - duration)
            } else {
                Long.MAX_VALUE
            }
            if (difference != Long.MAX_VALUE && difference > 5_000) return@mapNotNull null
            if (!exactTitle && !albumMatches && difference == Long.MAX_VALUE) return@mapNotNull null

            if (!artistMatches) {
                // Require a declared alias and corroborate it with the album or duration.
                if (!albumMatches && difference == Long.MAX_VALUE) return@mapNotNull null
                val aliases = credits.filter { it.optLong("id") > 0 }.flatMap {
                    it.optJSONArray("alias").names() + it.optJSONArray("alia").names()
                }
                if (aliases.none { metadata.key(it) == artist }) return@mapNotNull null
            }
            Match(id, exactTitle, artistMatches, albumMatches, difference)
        }

        return matches.sortedWith(
            compareByDescending<Match> { it.artistMatches }.thenByDescending { it.exactTitle }
                .thenByDescending { it.albumMatches }
                .thenBy { it.durationDifferenceMs }
        ).map { it.id }.distinct()
    }

    private fun JSONArray?.names(): List<String> = if (this == null) emptyList()
        else (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }
}
