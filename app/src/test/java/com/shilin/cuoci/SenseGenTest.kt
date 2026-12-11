package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语境辨义解析层单测：模型返回的排版五花八门，解析必须稳住。
 * 这些用例都是真实见过的形态：半角/全角冒号、字段换行、模型多说一句、编号跳号。
 */
class SenseGenTest {

    private val sample = """
        好的，下面是题目：

        [1] address
        CTX: The mayor will address the crowd at noon. Later he will address
        the housing problem in a written report.
        ZH: 市长中午将向人群讲话。之后他会在一份书面报告里处理住房问题。
        SENSE: v. 处理、应对（问题）
        D1: n. 地址
        D2: v. 对……讲话
        D3: v. 称呼（某人）
        WHY: 后面接 the housing problem 是「要解决的问题」，所以取「处理」义。

        [2] figure
        CTX：The figure on the screen kept changing.
        ZH：屏幕上的数字一直在变。
        SENSE：n. 数字、数据
        D1：n. 身材
        D2：n. 人物
        D3：v. 认为、估计
        WHY：与 on the screen、changing 搭配，指的是屏幕上的数字。

        [3] 缺字段的词
        CTX: Something is here.
        SENSE: n. 某义
        D1: n. 另一义
    """.trimIndent()

    @Test
    fun parseKeepsValidItemsOnly() {
        val items = SenseGen.parse(sample)
        // 第三条只有 1 个干扰项，凑不出 4 个选项，必须丢掉
        assertEquals(2, items.size)
        assertEquals("address", items[0].word)
        assertEquals("figure", items[1].word)
    }

    @Test
    fun parseJoinsWrappedLines() {
        val a = SenseGen.parse(sample)[0]
        assertTrue(a.ctx.contains("address the crowd"))
        assertTrue("换行的后半句要接上", a.ctx.contains("address the housing problem"))
        assertTrue(a.ctx.contains("written report"))
        assertTrue(a.zh.startsWith("市长中午"))
    }

    @Test
    fun parseAcceptsFullWidthColon() {
        val f = SenseGen.parse(sample)[1]
        assertEquals("n. 数字、数据", f.sense)
        assertEquals(listOf("n. 身材", "n. 人物", "v. 认为、估计"), f.others)
        assertTrue(f.why.contains("屏幕"))
    }

    @Test
    fun optionsAlwaysFourAndShuffledDeterministically() {
        val a = SenseGen.parse(sample)[0]
        val o1 = a.options()
        val o2 = a.options()
        assertEquals(4, o1.size)
        assertEquals("同一个词两次进入选项顺序要一致", o1, o2)
        assertTrue(o1.contains(a.sense))
        assertEquals(a.answerIndex(), a.answerIndex())
        assertTrue(a.answerIndex() in 0..3)
    }

    @Test
    fun parseDropsDuplicateDistractors() {
        val raw = """
            [1] book
            CTX: He booked a table for two.
            SENSE: v. 预订
            D1: n. 书
            D2: n. 书
            D3: v. 预订
        """.trimIndent()
        // 去重后只剩 1 个干扰项 → 不够 4 个选项，丢弃
        assertTrue(SenseGen.parse(raw).isEmpty())
    }

    // 注：JSON 缓存层（toJson/fromJson）依赖 Android 的 org.json，纯 JVM 单测里是空壳，
    // 这条链路在模拟器上按「当天复用缓存」实测，这里只测容错分支。
    @Test
    fun fromJsonToleratesGarbage() {
        assertTrue(SenseGen.fromJson("").isEmpty())
        assertTrue(SenseGen.fromJson("not json").isEmpty())
        assertTrue(SenseGen.fromJson("[]").isEmpty())
    }
}