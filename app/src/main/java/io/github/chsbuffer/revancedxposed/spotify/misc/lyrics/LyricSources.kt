package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import android.net.Uri
import android.util.Log
import android.util.LruCache
import android.util.Xml
import io.github.chsbuffer.revancedxposed.spotify.createTraditionalToSimplified
import org.json.JSONException
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URI
import kotlin.math.roundToLong

private const val TAG = "ReVancedXposed-Lyrics"
private const val NETEASE_LYRIC_ATTEMPTS = 2

internal data class LyricTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long?
)

internal data class LyricLine(val startMs: Long, val words: String)
internal data class LyricTranslation(val originalLanguage: String, val lines: List<String>)
internal data class FoundLyrics(
    val provider: String,
    val displayName: String,
    val lines: List<LyricLine>,
    val chineseTranslation: LyricTranslation? = null
)

internal class LyricSources(
    private val betterLyrics: Boolean,
    private val netEase: Boolean
) {
    data class Cached(val expiresAt: Long, val lyrics: FoundLyrics?)
    private val cache = LruCache<String, Cached>(64)
    private val metadata by lazy {
        val simplify = runCatching { createTraditionalToSimplified() }.getOrNull()
        LyricMetadata { value ->
            if (simplify == null) value else synchronized(simplify) { simplify(value) }
        }
    }
    private val netEaseMatcher by lazy { NetEaseSongMatcher(metadata) }

    fun cached(trackId: String): Cached? =
        cache.get(trackId)?.takeIf { android.os.SystemClock.elapsedRealtime() < it.expiresAt }

    fun find(track: LyricTrack): FoundLyrics? {
        cached(track.id)?.let { return it.lyrics }
        val result = findUncached(track)
        val completed = android.os.SystemClock.elapsedRealtime()
        return synchronized(cache) {
            val alreadyFound = cache.get(track.id)?.takeIf { completed < it.expiresAt }?.lyrics
            if (result == null && alreadyFound != null) return@synchronized alreadyFound
            val lifetime = if (result == null) 60_000L else 30 * 60_000L
            cache.put(track.id, Cached(completed + lifetime, result))
            result
        }
    }

    private fun findUncached(track: LyricTrack): FoundLyrics? {
        val artist = metadata.deduplicateArtistCredit(track.artist)
        val titles = listOfNotNull(track.title, titleWithoutSuffix(track.title))
        var previousSongs = emptyList<JSONObject>()
        val attemptedSongs = mutableSetOf<Long>()
        var tryBetterLyrics = betterLyrics
        var tryNetEase = netEase
        for ((index, title) in titles.withIndex()) {
            val queryTrack = track.copy(title = title, artist = artist)
            if (tryBetterLyrics) {
                providerLookup("Better Lyrics", onUnavailable = { tryBetterLyrics = false }) {
                    fromBetterLyrics(queryTrack) ?: metadata.simplifiedQuery(queryTrack)?.let(::fromBetterLyrics)
                }?.let { return it }
            }
            if (tryNetEase) {
                providerLookup("NetEase", onUnavailable = { tryNetEase = false }) {
                    val attemptsBefore = attemptedSongs.size
                    if (index > 0) {
                        // NetEase can return the clean title for the original query, even if it had a suffix.
                        val existing = netEaseMatcher.rank(previousSongs, queryTrack, retry = false)
                            .firstOrNull(attemptedSongs::add)
                        existing?.let(::fetchNetEaseLyrics)?.let { return@providerLookup it }
                    }

                    val songs = searchNetEase(queryTrack)
                    // The original query can rank a decorated title higher in NetEase's search.
                    val candidates = netEaseMatcher.rank(songs + previousSongs, queryTrack, retry = index > 0)
                    previousSongs = songs
                    if (candidates.isEmpty()) Log.d(TAG, "NetEase search returned no matching recording")
                    val remainingAttempts = NETEASE_LYRIC_ATTEMPTS - (attemptedSongs.size - attemptsBefore)
                    candidates.asSequence().filter(attemptedSongs::add).take(remainingAttempts)
                        .firstNotNullOfOrNull(::fetchNetEaseLyrics)
                }?.let { return it }
            }
            if (!tryBetterLyrics && !tryNetEase) break
        }
        return null
    }

    private inline fun <T> providerLookup(provider: String, onUnavailable: () -> Unit, lookup: () -> T): T? =
        try {
            lookup()
        } catch (failure: Exception) {
            if (failure is IOException) onUnavailable()
            Log.w(TAG, "$provider lookup failed (${failure.javaClass.simpleName})")
            null
        }

    private fun fromBetterLyrics(track: LyricTrack): FoundLyrics? {
        val uri = Uri.parse("https://api.betterlyrics.org/getLyrics").buildUpon()
            .appendQueryParameter("s", track.title)
            .appendQueryParameter("a", track.artist)
        track.album?.let { uri.appendQueryParameter("al", it) }
        track.durationMs?.let { uri.appendQueryParameter("d", (it / 1000.0).roundToLong().toString()) }
        val ttml = getJson(uri.build())?.optString("ttml").orEmpty()
        val lines = parseTtml(ttml)
        return if (lines.isEmpty()) null else FoundLyrics("better-lyrics", "Better Lyrics", lines)
    }

    private fun searchNetEase(track: LyricTrack): List<JSONObject> {
        val query = Uri.parse("https://music.163.com/api/cloudsearch/pc").buildUpon()
            .appendQueryParameter("s", "${track.title} ${track.artist}")
            .appendQueryParameter("type", "1")
            .appendQueryParameter("limit", "8")
            .build()
        val songs = getJson(query)?.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        return (0 until songs.length()).mapNotNull(songs::optJSONObject)
    }

    private fun fetchNetEaseLyrics(songId: Long): FoundLyrics? {
        val uri = Uri.parse("https://music.163.com/api/song/lyric/v1").buildUpon()
            .appendQueryParameter("id", songId.toString())
            .appendQueryParameter("lv", "0")
            .appendQueryParameter("tv", "0")
            .build()
        val response = getJson(uri) ?: return null
        val lines = parseLrc(response.optJSONObject("lrc")?.optString("lyric").orEmpty())
        if (lines.isEmpty()) return null
        val translatedLines = parseLrc(response.optJSONObject("tlyric")?.optString("lyric").orEmpty())
        val translation = netEaseChineseTranslation(lines, translatedLines)
        return FoundLyrics("netease", "NetEase Cloud Music", lines, translation)
    }

    private fun getJson(uri: Uri): JSONObject? {
        val connection = URI(uri.toString()).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "ReVancedXposedSpotify")
            val status = connection.responseCode
            val isNetEase = uri.host == "music.163.com"
            // Better Lyrics can answer a different query from cache in these two cases.
            val limited = status == 429 && connection.getHeaderField("X-RateLimit-Type") != "cached"
            if (limited || status in 500..599 && (isNetEase || status != 503)) {
                throw IOException("HTTP $status")
            }
            if (status != HttpURLConnection.HTTP_OK) {
                if (isNetEase) Log.w(TAG, "NetEase ${uri.path} returned HTTP $status")
                return null
            }

            return connection.inputStream.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4_096)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 512 * 1024) return null
                    output.write(buffer, 0, count)
                }
                val response = try {
                    JSONObject(output.toString(Charsets.UTF_8.name()))
                } catch (_: JSONException) {
                    Log.w(TAG, "Lyrics response was not valid JSON")
                    return null
                }
                val code = response.optInt("code", HttpURLConnection.HTTP_OK)
                if (isNetEase && code != HttpURLConnection.HTTP_OK) {
                    if (code == 429 || code in 500..599) throw IOException("NetEase code $code")
                    Log.w(TAG, "NetEase ${uri.path} returned code $code")
                    return null
                }
                response
            }
        } finally {
            connection.disconnect()
        }
    }
}

private val lrcTimestamp = Regex("""\[(\d{1,3}:\d{2}(?:[.:]\d{1,3})?)]""")
private val lrcOffset = Regex("""(?im)^\[offset:\s*([+-]?\d+)]""")

internal fun parseLrc(lrc: String): List<LyricLine> {
    val offset = lrcOffset.find(lrc)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    return lrc.lineSequence().flatMap { line ->
        val timestamps = lrcTimestamp.findAll(line).toList()
        val words = timestamps.lastOrNull()?.let { line.substring(it.range.last + 1).trim() }.orEmpty()
        if (words.isBlank()) emptySequence() else timestamps.asSequence().mapNotNull {
            val time = it.groupValues[1]
            val normalized = time.substringBefore(':') + ":" + time.substringAfter(':').replace(':', '.')
            timedMillis(normalized)?.let { start -> LyricLine((start + offset).coerceAtLeast(0), words) }
        }
    }.distinct().sortedBy { it.startMs }.toList()
}

internal fun parseTtml(ttml: String): List<LyricLine> {
    if (ttml.isBlank()) return emptyList()
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(StringReader(ttml))
    val lines = mutableListOf<LyricLine>()
    val words = StringBuilder()
    var start: Long? = null
    var ignoredDepth = 0
    while (parser.eventType != XmlPullParser.END_DOCUMENT) {
        when (parser.eventType) {
            XmlPullParser.START_TAG -> {
                if (parser.name == "p") {
                    start = parser.getAttributeValue(null, "begin")?.let(::timedMillis)
                    words.setLength(0)
                } else if (start != null && ignoredDepth == 0) {
                    val secondaryText = (0 until parser.attributeCount).any { index ->
                        parser.getAttributeName(index).substringAfter(':') == "role" &&
                            parser.getAttributeValue(index) in setOf("x-translation", "x-roman", "x-bg")
                    }
                    if (secondaryText) ignoredDepth = parser.depth
                }
            }
            XmlPullParser.TEXT -> if (start != null && ignoredDepth == 0) words.append(parser.text)
            XmlPullParser.END_TAG -> {
                if (parser.depth == ignoredDepth) ignoredDepth = 0
                if (parser.name == "p") {
                    val text = words.toString().trim()
                    start?.let { if (text.isNotEmpty()) lines.add(LyricLine(it, text)) }
                    start = null
                }
            }
        }
        parser.next()
    }
    return lines.distinct().sortedBy { it.startMs }
}

internal fun timedMillis(value: String): Long? {
    val milliseconds = when {
        value.endsWith("ms") -> value.removeSuffix("ms").toDoubleOrNull()
        value.endsWith("s") -> value.removeSuffix("s").toDoubleOrNull()?.times(1_000)
        else -> {
            val fields = value.split(':')
            // Better Lyrics omits the minute field for timestamps under one minute.
            if (fields.size > 3) return null
            val seconds = fields.last().toDoubleOrNull() ?: return null
            val minutes = if (fields.size >= 2) fields[fields.size - 2].toIntOrNull() ?: return null else 0
            val hours = if (fields.size == 3) fields[0].toIntOrNull() ?: return null else 0
            (hours * 3_600.0 + minutes * 60.0 + seconds) * 1_000
        }
    }
    return milliseconds?.takeIf { it.isFinite() && it >= 0 }?.roundToLong()
}
