package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网页生词本响应解析（v3.26）：成功 / 未登录 / 结构异常三条路径，
 * 以及词条长相判断与去重规则。
 */
class BubeiParseTest {

    private fun successBody(words: JSONArray, totalPage: Int): String {
        val root = JSONObject()
        root.put("result_code", 20000)
        val body = JSONObject()
        val pageInfo = JSONObject()
        pageInfo.put("totalPage", totalPage)
        body.put("pageInfo", pageInfo)
        body.put("wordList", words)
        root.put("data_body", body)
        return root.toString()
    }

    @Test
    fun parsesSuccessPageWithPhoneticAndMeaning() {
        val arr = JSONArray()
        val w1 = JSONObject()
        w1.put("word", "basically")
        w1.put("phonetic", "/ˈbeɪsɪkli/")
        w1.put("meaning", "基本地；基本上")
        val w2 = JSONObject()
        w2.put("word", "vanish")
        w2.put("definition", "消失")
        arr.put(w1).put(w2)

        val out = BubeiParse.parseJson(successBody(arr, 3))
        assertTrue(out is BubeiParse.Outcome.Ok)
        val ok = out as BubeiParse.Outcome.Ok
        assertEquals(3, ok.totalPage)
        assertEquals(2, ok.entries.size)
        assertEquals("basically", ok.entries[0].word)
        assertEquals("/ˈbeɪsɪkli/", ok.entries[0].phonetic)
        assertEquals("基本地；基本上", ok.entries[0].meaning)
        assertEquals("消失", ok.entries[1].meaning)
    }

    @Test
    fun needLoginWhenErrorBodyPresent() {
        val root = JSONObject()
        root.put("result_code", 20000)
        val err = JSONObject()
        err.put("user_message", "请登录")
        root.put("error_body", err)

        val out = BubeiParse.parseJson(root.toString())
        assertTrue(out is BubeiParse.Outcome.NeedLogin)
        assertEquals("请登录", (out as BubeiParse.Outcome.NeedLogin).message)
    }

    @Test
    fun needLoginWhenResultCodeNotOk() {
        val root = JSONObject()
        root.put("result_code", 401)
        val out = BubeiParse.parseJson(root.toString())
        assertTrue(out is BubeiParse.Outcome.NeedLogin)
    }

    @Test
    fun failsWhenDataBodyMissing() {
        val out = BubeiParse.parseJson("{\"result_code\":20000}")
        assertTrue(out is BubeiParse.Outcome.Fail)
    }

    @Test
    fun failsWhenNotJson() {
        val out = BubeiParse.parseJson("<html>login</html>")
        assertTrue(out is BubeiParse.Outcome.Fail)
    }

    @Test
    fun looksWordAcceptsWordAndPhraseRejectsChineseDigit() {
        assertTrue(BubeiParse.looksWord("basically"))
        assertTrue(BubeiParse.looksWord("well-known"))
        assertTrue(BubeiParse.looksWord("give up"))
        assertFalse(BubeiParse.looksWord(""))
        assertFalse(BubeiParse.looksWord("15/40"))
        assertFalse(BubeiParse.looksWord("认识"))
        assertFalse(BubeiParse.looksWord("四级备考（陌生单词）"))
    }

    @Test
    fun dedupRemovesInFileRepeatAndExisting() {
        val entries = listOf(
            BubeiParse.Entry("Basically", "", ""),
            BubeiParse.Entry("basically", "", ""),
            BubeiParse.Entry("vanish", "", "")
        )
        val fresh = BubeiParse.dedup(entries, setOf("vanish"))
        assertEquals(1, fresh.size)
        assertEquals("Basically", fresh[0].word)
    }
}
