package com.shilin.cuoci

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 单词本档位过滤（v3.23）：截止日含不含今天、边界那两天最容易写错。
 */
class WordBookFilterTest {

    private val today = "2026-12-13"

    @Test
    fun allKeepsEverythingButFuture() {
        assertTrue(WordBookFilter.inRange("2020-01-01", WordBookFilter.ALL, today))
        assertTrue(WordBookFilter.inRange(today, WordBookFilter.ALL, today))
    }

    @Test
    fun todayAndYesterday() {
        assertTrue(WordBookFilter.inRange(today, WordBookFilter.TODAY, today))
        assertFalse(WordBookFilter.inRange("2026-12-12", WordBookFilter.TODAY, today))
        assertTrue(WordBookFilter.inRange("2026-12-12", WordBookFilter.YESTERDAY, today))
        assertFalse(WordBookFilter.inRange("2026-12-11", WordBookFilter.YESTERDAY, today))
    }

    @Test
    fun lastSevenIncludesTodayAndSixDaysBack() {
        assertTrue(WordBookFilter.inRange("2026-12-07", WordBookFilter.LAST_7, today))   // 今天 - 6
        assertFalse(WordBookFilter.inRange("2026-12-06", WordBookFilter.LAST_7, today))  // 今天 - 7
        assertTrue(WordBookFilter.inRange(today, WordBookFilter.LAST_7, today))
    }

    @Test
    fun lastThirtyIncludesTodayAndTwentyNineBack() {
        assertTrue(WordBookFilter.inRange("2026-11-14", WordBookFilter.LAST_30, today))
        assertFalse(WordBookFilter.inRange("2026-11-13", WordBookFilter.LAST_30, today))
    }

    @Test
    fun futureDayNeverMatchesRelativeRanges() {
        assertFalse(WordBookFilter.inRange("2026-12-14", WordBookFilter.TODAY, today))
        assertFalse(WordBookFilter.inRange("2026-12-14", WordBookFilter.LAST_7, today))
        assertFalse(WordBookFilter.inRange("不是日期", WordBookFilter.LAST_7, today))
    }
}
