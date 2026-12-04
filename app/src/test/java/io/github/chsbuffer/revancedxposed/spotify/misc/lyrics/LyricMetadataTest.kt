package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricMetadataTest {
    @Test
    fun removesDecorativeSuffixes() {
        val examples = mapOf(
            "我想当风（电影《抓娃娃》片尾曲）" to "我想当风",
            "都挺好 - Autumn" to "都挺好",
            "寄往未来的信(Time Machine)" to "寄往未来的信",
            "后来的雨天（Always)" to "后来的雨天",
            "善良的我們— 影集片尾曲" to "善良的我們",
            "绽放（For my love）（《你好1983》影视剧插曲）" to "绽放",
            "歌名[电影 (新版) 片尾曲]" to "歌名"
        )
        for ((title, expected) in examples) {
            assertEquals(expected, titleWithoutSuffix(title), title)
        }
    }

    @Test
    fun keepsRecordingVersionsAndHyphenatedTitles() {
        assertNull(titleWithoutSuffix("我想当风 (伴奏)"))
        assertNull(titleWithoutSuffix("來吧，佔領我的無私 - 銀河大獎live版"))
        assertNull(titleWithoutSuffix("A-Punk"))
        assertNull(titleWithoutSuffix("歌名（甲 - 乙）续"))
        assertEquals("Song (Live)", titleWithoutSuffix("Song (Live) [Movie soundtrack]"))
        assertTrue(hasRecordingVersionSuffix("Song (Live) [Movie soundtrack]"))
    }

    @Test
    fun removesRepeatedCreditsAndKeepsCollaborators() {
        val metadata = LyricMetadata { it.replace('黃', '黄').replace('齡', '龄') }
        assertEquals("黄龄", metadata.deduplicateArtistCredit("黄龄，黄龄"))
        assertEquals("黃齡", metadata.deduplicateArtistCredit("黃齡, 黄龄"))
        assertEquals("刘宇宁、银河快递", metadata.deduplicateArtistCredit("刘宇宁、银河快递"))
        assertEquals("Earth, Wind & Fire", metadata.deduplicateArtistCredit("Earth, Wind & Fire"))
    }

    @Test
    fun retriesTraditionalMetadataWithoutChangingTrackIdentityOrDuration() {
        val metadata = LyricMetadata { it.replace('愛', '爱').replace('發', '发').replace('黃', '黄') }
        val spotify = LyricTrack("track-id", "愛河", "ZaZaZsu", "第一千夜", 197_000)
        val playground = spotify.copy(title = "爱河")
        assertEquals(playground, metadata.simplifiedQuery(spotify))
        assertNull(metadata.simplifiedQuery(playground))
        assertNull(metadata.simplifiedQuery(spotify.copy(title = "Song", album = null)))
        assertEquals(
            spotify.copy(title = "爱河", artist = "黄", album = "发"),
            metadata.simplifiedQuery(spotify.copy(artist = "黃", album = "發"))
        )
    }
}
