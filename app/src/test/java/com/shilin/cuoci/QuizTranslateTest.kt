package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语境辨义答题页「译成中文」（v3.28）。
 *
 * 这个功能唯一的难点是「翻译了但不能剧透」，所以测试重点不在翻译质量，而在：
 * 1. 目标词的任何变形在译文里都必须变成 ____；
 * 2. 模型输出不守规矩（带代码围栏、带序号、给单字段）也要能解析；
 * 3. prompt 里那几条禁令必须真的写进去了，不能被后来的改动悄悄删掉。
 */
class QuizTranslateTest {

    private val options = listOf("v. 启发，开导", "v. 使明亮", "n. 启蒙运动", "adj. 开明的")

    @Test
    fun parseNormalJson() {
        val raw = """{"lines":["他试图 ____ 那个固执的学生。","最后这个学生改变了想法。"],"hint":"第二句是结果，不是转折。"}"""
        val tr = QuizTranslate.parse(raw, "enlighten")
        assertEquals(2, tr.lines.size)
        assertEquals("他试图 ____ 那个固执的学生。", tr.lines[0])
        assertEquals("第二句是结果，不是转折。", tr.hint)
    }

    @Test
    fun parseWithCodeFence() {
        val raw = "```json\n{\"lines\":[\"第一句。\"],\"hint\":\"\"}\n```"
        val tr = QuizTranslate.parse(raw, "sense")
        assertEquals(1, tr.lines.size)
        assertEquals("第一句。", tr.lines[0])
    }

    @Test
    fun parseStripsLeadingIndex() {
        val raw = """{"lines":["1. 第一句。","2） 第二句。"],"hint":"x"}"""
        val tr = QuizTranslate.parse(raw, "sense")
        assertEquals("第一句。", tr.lines[0])
        assertEquals("第二句。", tr.lines[1])
    }

    /** 有的模型不按 lines 给，直接给一整段 translation，要能按句号切 */
    @Test
    fun parseWholeTranslationFallback() {
        val raw = """{"translation":"他读了这本书。他说很好！你信吗？"}"""
        val tr = QuizTranslate.parse(raw, "read")
        assertEquals(3, tr.lines.size)
    }

    @Test
    fun maskReplacesTargetWordAndForms() {
        assertEquals("他试图 ____ 他们。", QuizTranslate.mask("他试图 enlighten 他们。", "enlighten"))
        assertEquals("____ 之后，大家明白了。", QuizTranslate.mask("Enlightened 之后，大家明白了。", "enlighten"))
    }

    /** 遮词只针对目标词，不能把别的词也打成 ____，否则译文全是洞 */
    @Test
    fun maskLeavesOtherWordsAlone() {
        val s = "学生 students 读 reading 这本书。"
        val out = QuizTranslate.mask(s, "enlighten")
        assertEquals(s, out)
        assertFalse(out.contains(QuizTranslate.BLANK))
    }

    @Test
    fun parseThrowsOnEmptyLines() {
        var threw = false
        try {
            QuizTranslate.parse("""{"lines":[]}""", "sense")
        } catch (e: Exception) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun parseThrowsOnNonJson() {
        var threw = false
        try {
            QuizTranslate.parse("抱歉，我无法翻译。", "sense")
        } catch (e: Exception) {
            threw = true
        }
        assertTrue(threw)
    }

    /** 防回归：四处约束缺一不可，否则「翻译」就变成「送答案」 */
    @Test
    fun promptKeepsAntiSpoilerRules() {
        val p = QuizTranslate.buildPrompt("sense", "This makes no sense.", options)
        assertTrue(p.contains("目标词：sense"))
        assertTrue(p.contains(QuizTranslate.BLANK))
        assertTrue(p.contains("任何一个义项的中文说法"))
        assertTrue(p.contains("v. 启发，开导"))
        assertTrue(p.contains("只输出 JSON"))
    }
}
