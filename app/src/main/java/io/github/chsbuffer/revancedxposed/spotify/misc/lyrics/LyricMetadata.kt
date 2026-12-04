package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import java.text.Normalizer
import java.util.Locale

private val artistSeparator = Regex("[,，、;；]")
private val closingBrackets = mapOf(')' to '(', '）' to '(', ']' to '[', '］' to '[', '】' to '【')
private val openingBrackets = mapOf('(' to '(', '（' to '(', '[' to '[', '［' to '[', '【' to '【')
private val recordingVersion = Regex(
    """(?i)(?<![a-z])(?:live|remix|mix|edit|version|acoustic|instrumental|karaoke|cover|demo|""" +
        """remaster(?:ed)?|re-record(?:ed|ing)?|sped[ -]up|slowed|feat(?:uring)?)(?![a-z])""" +
        """|[现現][场場]|演唱[会會]|伴奏|[纯純]音[乐樂]|[翻重][唱录錄制製]|混音|不插[电電]|加速|降速|版\s*$"""
)

internal class LyricMetadata(private val simplifyChinese: (String) -> String) {
    fun deduplicateArtistCredit(credit: String): String {
        val artists = splitArtistCredit(credit)
        val unique = artists.distinctBy(::normalizedText)
        return if (unique.size < artists.size) unique.joinToString(", ") else credit
    }

    fun artistKeys(credit: String): Set<String> =
        splitArtistCredit(credit).map(::key).filter(String::isNotEmpty).toSet()

    fun key(value: String): String = normalizedText(value).filter(Char::isLetterOrDigit)

    fun simplifiedQuery(track: LyricTrack): LyricTrack? =
        track.copy(
            title = simplifiedText(track.title),
            artist = simplifiedText(track.artist),
            album = track.album?.let(::simplifiedText)
        ).takeIf { it != track }

    private fun normalizedText(value: String): String {
        val text = Normalizer.normalize(value, Normalizer.Form.NFKC)
        return simplifiedText(text).trim().lowercase(Locale.ROOT)
    }

    private fun simplifiedText(value: String): String =
        if (value.any(Char::isHan)) simplifyChinese(value) else value

    private fun splitArtistCredit(credit: String): List<String> =
        credit.split(artistSeparator).map(String::trim).filter(String::isNotEmpty)
}

internal fun titleWithoutSuffix(title: String): String? {
    val original = title.trim()
    var remaining = original
    while (remaining.isNotEmpty()) {
        val suffix = findTitleSuffix(remaining) ?: break
        if (recordingVersion.containsMatchIn(suffix.text)) break
        val shorter = remaining.substring(0, suffix.start).trimEnd()
        if (shorter.none(Char::isLetterOrDigit)) break
        remaining = shorter
    }
    return remaining.takeIf { it != original }
}

internal fun hasRecordingVersionSuffix(title: String): Boolean =
    findTitleSuffix(titleWithoutSuffix(title) ?: title.trim())
        ?.let { recordingVersion.containsMatchIn(it.text) } == true

private data class TitleSuffix(val start: Int, val text: String)

private fun findTitleSuffix(title: String): TitleSuffix? {
    if (title.isEmpty()) return null
    val bracket = trailingBracketStart(title)
    val start = bracket ?: lastTitleDash(title) ?: return null
    val end = if (bracket == null) title.length else title.lastIndex
    return TitleSuffix(start, title.substring(start + 1, end).trim())
}

private fun trailingBracketStart(title: String): Int? {
    val opening = closingBrackets[title.last()] ?: return null
    var depth = 0
    for (index in title.indices.reversed()) {
        val character = title[index]
        if (closingBrackets[character] == opening) depth++
        if (openingBrackets[character] == opening && --depth == 0) return index
    }
    return null
}

private fun lastTitleDash(title: String): Int? {
    var depth = 0
    for (index in title.lastIndex downTo 1) {
        when (title[index]) {
            in closingBrackets -> depth++
            in openingBrackets -> depth--
            '-', '－', '–', '—' -> if (depth == 0 && index < title.lastIndex) {
                val left = title[index - 1]
                val right = title[index + 1]
                if (title[index] != '-' || left.isWhitespace() || right.isWhitespace() || left.isHan()) return index
            }
        }
    }
    return null
}

private fun Char.isHan(): Boolean = this in '\u3400'..'\u9fff' || this in '\uf900'..'\ufaff'
