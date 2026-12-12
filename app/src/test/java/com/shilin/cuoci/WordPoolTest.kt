package com.shilin.cuoci

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.7：单词本池 / 错词池的归类规则。
 * 两个池都从同一份 records.json 里按 reason 分类，所以「导入」这个前缀是唯一的分界线，
 * 一旦有人改文案（比如写成「导入词书」）也必须还能认出来，否则单词本会瞬间空掉。
 */
class WordPoolTest {

    @Test
    fun importedWordGoesToDictionary() {
        val r = WordStore.Rec("abandon", WordStore.REASON_IMPORT, 0L)
        assertTrue(WordStore.isDict(r))
    }

    @Test
    fun importWithSuffixStillDictionary() {
        val r = WordStore.Rec("abandon", "导入·不背单词", 0L)
        assertTrue(WordStore.isDict(r))
    }

    @Test
    fun wrongAnswersAreNotDictionary() {
        for (reason in listOf("选择题·选错", "选择题·看答案", "没记住", "收藏", "手动添加", "语境辨义", "语境辨义答错")) {
            val r = WordStore.Rec("abandon", reason, 0L)
            assertFalse(reason, WordStore.isDict(r))
        }
    }
}