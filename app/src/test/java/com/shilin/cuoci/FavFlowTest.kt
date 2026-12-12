package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.7.1：不背单词现在是「星标 → 将单词收藏至（选词书）→ 已收藏至 X | 修改」三步，
 * 中间活动窗口被弹窗接管，读不到控件状态，只能靠事件文字判。这几条用例就是拿真实日志的文案钉住规则。
 */
class FavFlowTest {

    @Test
    fun dialogTitleIsRecognized() {
        assertTrue(FavRule.isFavDialog("将单词收藏至"))
        assertTrue(FavRule.isFavDialog("收藏到词书"))
    }

    @Test
    fun normalPageTextIsNotDialog() {
        assertFalse(FavRule.isFavDialog("已收藏至 四级备考（陌生单词） | 修改"))
        assertFalse(FavRule.isFavDialog("abandon 放弃"))
    }

    @Test
    fun doneTextIsRecognized() {
        assertTrue(FavRule.isFavDone("已收藏至 四级备考（陌生单词） | 修改"))
        assertTrue(FavRule.isFavDone("收藏成功"))
    }

    @Test
    fun cancelTextIsNotDone() {
        assertFalse(FavRule.isFavDone("取消收藏"))
        assertFalse(FavRule.isFavDone("将单词收藏至"))
    }

    @Test
    fun folderNameIsExtracted() {
        assertEquals("四级备考（陌生单词）", FavRule.folderOf("已收藏至 四级备考（陌生单词） | 修改"))
        assertEquals("", FavRule.folderOf("收藏成功"))
    }
}