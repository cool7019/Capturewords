package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 在途批次层（v3.20）单测：内存态保存 / 恢复 / 清空。
 * 与 SenseRecordTest 一致，不接 Android Context；persist 落文件在 ctx=null 时直接跳过。
 * JSON 编解码依赖 org.json 壳，纯 JVM 下不走真实 round-trip，留到真机实测。
 */
class SenseBatchTest {

    @Before
    fun setUp() = SenseBatch.resetForTest()

    private fun item(word: String) = SenseGen.Item(
        word = word,
        ctx = "The $word ...",
        zh = "译文",
        sense = "正确义项",
        others = listOf("干扰一", "干扰二", "干扰三"),
        why = "搭配依据"
    )

    @Test
    fun saveThenLoadKeepsProgress() {
        val items = listOf(item("address"), item("figure"))
        val b = SenseBatch.Batch(
            pool = "单词本",
            round = 1,
            items = items,
            answered = booleanArrayOf(true, false),
            correct = 1,
            wrong = emptyList()
        )
        SenseBatch.save(b)

        val got = SenseBatch.load()
        assertFalse(got == null)
        assertEquals("单词本", got!!.pool)
        assertEquals(1, got.round)
        assertEquals(2, got.items.size)
        assertEquals(true, got.answered[0])
        assertEquals(false, got.answered[1])
        assertEquals(1, got.correct)
    }

    @Test
    fun clearDropsBatch() {
        SenseBatch.save(
            SenseBatch.Batch("错词本", 2, listOf(item("book")), booleanArrayOf(false), 0, listOf("book"))
        )
        SenseBatch.clear()
        assertNull(SenseBatch.load())
    }

    @Test
    fun resetForTestEmptiesMemory() {
        SenseBatch.save(
            SenseBatch.Batch("单词本", 1, listOf(item("book")), booleanArrayOf(false), 0, emptyList())
        )
        SenseBatch.resetForTest()
        assertNull(SenseBatch.load())
    }
}
