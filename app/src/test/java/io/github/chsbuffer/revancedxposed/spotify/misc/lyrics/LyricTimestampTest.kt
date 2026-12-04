package io.github.chsbuffer.revancedxposed.spotify.misc.lyrics

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LyricTimestampTest {
    @Test
    fun parsesBetterLyricsTimestampsBeforeAndAfterOneMinute() {
        assertEquals(8_980L, timedMillis("8.980"))
        assertEquals(27_733L, timedMillis("27.733"))
        assertEquals(60_918L, timedMillis("1:00.918"))
        assertEquals(63_398L, timedMillis("1:03.398"))
    }

    @Test
    fun preservesClockAndUnitFormatsAndRejectsInvalidTimes() {
        assertEquals(0L, timedMillis("0"))
        assertEquals(3_601_000L, timedMillis("1:00:01"))
        assertEquals(250L, timedMillis("250ms"))
        assertEquals(1_250L, timedMillis("1.25s"))
        assertNull(timedMillis("-1"))
        assertNull(timedMillis("NaN"))
        assertNull(timedMillis("1:2:3:4"))
    }
}
