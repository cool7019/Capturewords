package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入单词本解析与落盘的单元测试（v3.16）。
 *
 * 覆盖验收要求的三种格式：一行一词 txt、带表头 CSV(word,meaning)、JSON 数组；
 * 以及二次导入全部命中已有词时的计数、重叠词补全。
 */
class ImportParseTest {

    // ---------- 解析预览 ----------

    @Test
    fun 一行一词_txt_全部识别为新词() {
        val text = "highly\nvanish\nexternal\nvalidation\n"
        val p = WordBookImport.parse(text, emptySet())
        assertEquals(4, p.items.size)
        assertEquals(0, p.dup)
        assertEquals(0, p.invalid)
        assertEquals(4, p.lines)
        assertTrue(p.ok)
    }

    @Test
    fun 带表头CSV_识别数据行且表头不计入行数() {
        val text = "word,meaning\ndiligent,adj. 勤奋的\nabandon,v. 放弃\n"
        val p = WordBookImport.parse(text, emptySet())
        assertEquals(2, p.items.size)
        assertEquals(2, p.lines)
        assertEquals(0, p.invalid)
        assertEquals("diligent", p.items[0].word)
        assertTrue(p.items[0].meaning.contains("勤奋"))
    }

    @Test
    fun JSON数组_对象字段解析出词音标释义() {
        val text =
            "[{\"word\":\"diligent\",\"meaning\":\"adj. 勤奋的\",\"phonetic\":\"ˈdɪlɪdʒənt\"}," +
                "{\"word\":\"abandon\",\"meaning\":\"v. 放弃\"}," +
                "{\"word\":\"vanish\",\"meaning\":\"v. 消失\"}]"
        val p = WordBookImport.parse(text, emptySet())
        assertEquals(3, p.items.size)
        val first = p.items[0]
        assertEquals("diligent", first.word)
        assertEquals("ˈdɪlɪdʒənt", first.phonetic)
        assertEquals("adj. 勤奋的", first.meaning)
    }

    @Test
    fun 二次导入_全部命中已有词_零新词并保留dupItems() {
        val text = "diligent,adj. 勤奋的\nabandon,v. 放弃\n"
        val first = WordBookImport.parse(text, emptySet())
        assertEquals(2, first.items.size)

        val existing = first.items.map { it.word.lowercase() }.toSet()
        val second = WordBookImport.parse(text, existing)
        assertEquals(0, second.items.size)
        assertEquals(2, second.dup)
        assertEquals(2, second.dupItems.size)
        assertEquals(false, second.ok)
    }

    @Test
    fun 混排行_中文行计入认不出() {
        val text = "diligent\n这一行不是单词\nabandon\n"
        val p = WordBookImport.parse(text, emptySet())
        assertEquals(2, p.items.size)
        assertEquals(1, p.invalid)
        assertEquals(3, p.lines)
    }

    // ---------- 落盘计数 ----------

    @Test
    fun addBatch_空入参_不算写入失败() {
        val r = WordStore.addBatchWithResult(emptyList(), "2026-12-12", "导入", false)
        assertEquals(0, r.added)
        assertEquals(0, r.updatedExisting)
        // v3.29：空批次是「全已存在 / 没解析出」，上游自己区分；这里不再把空当失败文案
        assertEquals("", r.failure)
    }

    @Test
    fun addBatch_新词新增_二次导入全跳过_勾选后补全已有词() {
        val day = "2026-12-12"
        val fresh = listOf(
            WordStore.Rec("diligent", "导入", 0L, "ˈdɪlɪdʒənt", "adj. 勤奋的"),
            WordStore.Rec("abandon", "导入", 0L, "", "")
        )
        val first = WordStore.addBatchWithResult(fresh, day, "导入", false)
        assertEquals(2, first.added)
        assertEquals(0, first.skippedExisting)
        assertEquals(2, first.addedWords.size)

        // 二次导入：不勾补全 → 全部命中已有，0 新词
        val second = WordStore.addBatchWithResult(fresh, day, "导入", false)
        assertEquals(0, second.added)
        assertEquals(2, second.skippedExisting)
        assertEquals(0, second.updatedExisting)

        // 勾补全：abandon 缺音标/释义，diligent 释义已在 → 只补一条
        val refill = listOf(
            WordStore.Rec("diligent", "导入", 0L, "ˈdɪlɪdʒənt", "adj. 勤奋的"),
            WordStore.Rec("abandon", "导入", 0L, "əˈbændən", "v. 放弃")
        )
        val third = WordStore.addBatchWithResult(refill, day, "导入", true)
        assertEquals(0, third.added)
        assertEquals(1, third.updatedExisting)
    }
}
