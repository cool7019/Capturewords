package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 语境辨义记录层（v3.17）单测：两轮调度、词级累计战绩、手动清理保留次数。
 * 这里不接 Android Context，只验内存态逻辑；persist 落到 null 文件直接跳过。
 */
class SenseRecordTest {

    @Before
    fun setUp() = SenseRecord.resetForTest()

    private fun add(
        word: String,
        ok: Boolean,
        round: Int,
        pool: String = "单词本"
    ) = SenseRecord.add(
        word = word,
        ok = ok,
        picked = "B",
        right = "正确义项",
        ctx = "The $word ...",
        pool = pool,
        round = round,
        sense = "正确义项",
        others = listOf("干扰一", "干扰二"),
        zh = "译文",
        why = "搭配依据"
    )

    @Test
    fun round1DoneAndRound2Pending() {
        add("address", ok = true, round = 1)
        add("figure", ok = false, round = 1)
        add("book", ok = false, round = 1)

        val done = SenseRecord.round1Done()
        assertTrue(done.contains("address"))
        assertTrue(done.contains("figure"))
        assertTrue(done.contains("book"))

        val src = listOf("address", "figure", "book")
        // 二轮只捞首轮答错、且还没做过二轮的
        assertEquals(listOf("figure", "book"), SenseRecord.round2Pending(src, "单词本"))
        assertFalse(SenseRecord.hasRound2("figure"))

        // figure 做了二轮 → 移出待练
        add("figure", ok = true, round = 2)
        assertTrue(SenseRecord.hasRound2("figure"))
        assertEquals(listOf("book"), SenseRecord.round2Pending(src, "单词本"))
    }

    @Test
    fun secondRoundDoesNotLeakOtherPoolWrongWords() {
        add("address", ok = false, round = 1, pool = "错词本")
        // 源词表是单词本，错词本的错题不能被捞进来
        assertTrue(SenseRecord.round2Pending(listOf("address"), "单词本").isEmpty())
    }

    @Test
    fun statsAccumulateAndSurviveClear() {
        add("address", ok = true, round = 1)
        add("figure", ok = false, round = 1)
        add("figure", ok = false, round = 2)

        assertEquals(1, SenseRecord.lifetimeRight())
        assertEquals(2, SenseRecord.lifetimeWrong())
        assertEquals(2, SenseRecord.statOf("figure").wrong)

        // 清空题目记录 → 词级次数保留
        val n = SenseRecord.clearAll()
        assertTrue(n > 0)
        assertEquals(1, SenseRecord.lifetimeRight())
        assertEquals(2, SenseRecord.lifetimeWrong())
        assertEquals(0, SenseRecord.size())
    }

    @Test
    fun clearBeforeAndClearPoolKeepStats() {
        add("address", ok = false, round = 1)
        add("figure", ok = true, round = 1, pool = "错词本")

        SenseRecord.clearBefore(0L)      // 全是更早的
        assertEquals(1, SenseRecord.lifetimeRight())
        assertEquals(1, SenseRecord.lifetimeWrong())

        SenseRecord.clearPool("错词本")
        assertEquals(1, SenseRecord.lifetimeRight())
        assertEquals(1, SenseRecord.lifetimeWrong())
    }

    @Test
    fun upsertSameWordSameRoundReplacesRecord() {
        add("book", ok = false, round = 1)
        add("book", ok = true, round = 1)
        assertEquals(1, SenseRecord.size())
        assertTrue(SenseRecord.all().first().ok)
        // 两次结果都计入战绩：1 错 1 对
        assertEquals(1, SenseRecord.lifetimeRight())
        assertEquals(1, SenseRecord.lifetimeWrong())
    }
}
