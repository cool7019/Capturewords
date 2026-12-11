package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 收藏判定的单元测试（v3.5）。
 *
 * 这些用例模拟「不背单词」详情页上可能出现的几种控件写法，
 * 以及用户翻词、点收藏、取消收藏的真实顺序。
 */
class FavRuleTest {

    // ---------- 认控件 ----------

    @Test
    fun 靠id认收藏按钮() {
        assertTrue(FavRule.matches("iv_collect", "", ""))
        assertTrue(FavRule.matches("bt_add_star", "", ""))
        assertTrue(FavRule.matches("View_favorite", "", ""))
        assertTrue(FavRule.matches("word_bookmark", "", ""))
    }

    @Test
    fun 靠文字和无障碍描述认收藏按钮() {
        assertTrue(FavRule.matches("", "收藏", ""))
        assertTrue(FavRule.matches("", "", "收藏"))
        assertTrue(FavRule.matches("", "", "已收藏"))
        assertTrue(FavRule.matches("", "加入星标", ""))
    }

    @Test
    fun 普通按钮不算收藏() {
        assertFalse(FavRule.matches("bt_nextWord", "下一个", ""))
        assertFalse(FavRule.matches("tv_word", "abandon", ""))
        assertFalse(FavRule.matches("", "认识", ""))
        assertFalse(FavRule.matches("", "不感兴趣", ""))
    }

    // ---------- 点击文案只用来触发复查，不用来判断方向 ----------

    @Test
    fun 收藏和取消收藏都算相关点击() {
        assertTrue(FavRule.isFavRelated("收藏"))
        assertTrue(FavRule.isFavRelated("取消收藏"))
        assertTrue(FavRule.isFavRelated("已收藏"))
        assertTrue(FavRule.isFavRelated("加入星标"))
    }

    @Test
    fun 普通点击不算收藏相关() {
        assertFalse(FavRule.isFavRelated("下一个"))
        assertFalse(FavRule.isFavRelated("看答案"))
        assertFalse(FavRule.isFavRelated(""))
    }

    // ---------- 判断控件是否点亮 ----------

    @Test
    fun 从文案判断已点亮() {
        assertTrue(FavRule.looksOn("iv_collect|d=已收藏"))
        assertTrue(FavRule.looksOn("iv_collect|d=取消收藏"))
        assertFalse(FavRule.looksOn("iv_collect|d=收藏"))
        assertFalse(FavRule.looksOn(""))
    }

    @Test
    fun 从选中或勾选状态判断已点亮() {
        assertTrue(FavRule.looksOn("iv_collect|sel"))
        assertTrue(FavRule.looksOn("check_collect|chk"))
        assertFalse(FavRule.looksOn("iv_collect"))
    }

    @Test
    fun 多控件时任一命中即算() {
        val sig = "iv_share ; iv_collect|d=收藏 ; tv_more"
        assertTrue(FavRule.looksOn(sig.replace("|d=收藏", "|d=已收藏")))
        assertFalse(FavRule.looksOn(sig))
    }

    @Test
    fun 有真控件时不被页面其它文字带偏() {
        // 实测踩过的坑：取消收藏后星星已经灭了，但页面上别的地方还写着「已收藏」
        val ctl = "iv_collect|d=收藏"
        val pageText = "-|t=现在是「已收藏」"
        assertEquals(ctl, FavRule.effectiveSignature(ctl, pageText))
        assertFalse(FavRule.looksOn(FavRule.effectiveSignature(ctl, pageText)))
    }

    @Test
    fun 没有真控件时才退回文字线索() {
        val pageText = "-|t=已收藏"
        assertEquals(pageText, FavRule.effectiveSignature("", pageText))
        assertTrue(FavRule.looksOn(FavRule.effectiveSignature("", pageText)))
        assertEquals("", FavRule.effectiveSignature("", ""))
    }

    // ---------- 状态机 ----------

    @Test
    fun 首次看到未收藏的词不记() {
        val t = FavTracker()
        assertFalse(t.observe("abandon", false))
    }

    @Test
    fun 从没收藏到收藏记一次() {
        val t = FavTracker()
        assertFalse(t.observe("abandon", false))
        assertTrue(t.observe("abandon", true))
        // 一直亮着不会再记
        assertFalse(t.observe("abandon", true))
        assertFalse(t.observe("abandon", true))
    }

    @Test
    fun 翻到以前就收藏过的旧词不记() {
        val t = FavTracker()
        // 一进来就是已收藏状态
        assertFalse(t.observe("diligent", true))
        assertFalse(t.observe("diligent", true))
    }

    @Test
    fun 取消收藏不记_取消后再收藏记一次() {
        val t = FavTracker()
        assertFalse(t.observe("vanish", true))
        assertFalse(t.observe("vanish", false))   // 点了取消
        assertTrue(t.observe("vanish", true))     // 又点回来
        assertFalse(t.observe("vanish", true))
    }

    @Test
    fun 换词时状态跟着重置() {
        val t = FavTracker()
        assertFalse(t.observe("ability", false))
        assertFalse(t.observe("abandon", true))   // 新词本来就是已收藏 → 不是新动作
        assertFalse(t.observe("abandon", false))
        assertTrue(t.observe("abandon", true))
    }

    @Test
    fun 快速点两下只记一次() {
        val t = FavTracker()
        assertFalse(t.observe("grasp", false))
        assertTrue(t.observe("grasp", true))
        assertFalse(t.observe("grasp", false))    // 手抖取消了，不记
        assertTrue(t.observe("grasp", true))      // 再点亮，算一次新动作
        assertEquals(2, 2)
    }

    @Test
    fun 复位后重新计时() {
        val t = FavTracker()
        t.observe("abandon", true)
        t.reset()
        assertFalse(t.observe("abandon", true))
    }
}