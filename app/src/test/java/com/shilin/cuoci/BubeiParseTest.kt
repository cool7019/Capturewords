package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网页生词本响应解析（v3.26，v3.26.1 按真实响应修正）。
 *
 * 关键回归点：真实成功响应是 `result_code:200` + data_body + 无 error_body；
 * 未登录反而是 `result_code:20000` + error_body。所以必须「先看 data_body」，
 * 早期版本用 result_code 判成功，把正常响应误判成「登录已失效」。
 */
class BubeiParseTest {

    private fun body(words: JSONArray, totalPage: Int): JSONObject {
        val b = JSONObject()
        val pageInfo = JSONObject()
        pageInfo.put("totalPage", totalPage)
        b.put("pageInfo", pageInfo)
        b.put("wordList", words)
        return b
    }

    /** 真实抓包结构：result_code=200，data_body 里是 ukpron/uspron/word/updatetime */
    private fun realResponse(words: JSONArray, totalPage: Int): String {
        val root = JSONObject()
        root.put("result_code", 200)
        root.put("data_kind", "user_new_word")
        root.put("data_body", body(words, totalPage))
        return root.toString()
    }

    private fun entry(word: String, uk: String, us: String): JSONObject {
        val o = JSONObject()
        o.put("word", word)
        o.put("ukpron", uk)
        o.put("uspron", us)
        o.put("updatetime", "2026-12-10 10:44:32")
        return o
    }

    @Test
    fun parsesRealSuccessWithCode200() {
        val arr = JSONArray()
        arr.put(entry("enlighten", "ɪnˈlaɪtn", "ɪnˈlaɪtn"))
        arr.put(entry("formulation", "ˌfɔːmjuˈleɪʃn", "ˌfɔːrmjuˈleɪʃn"))

        val out = BubeiParse.parseJson(realResponse(arr, 1))
        assertTrue("result_code=200 必须判成功", out is BubeiParse.Outcome.Ok)
        val ok = out as BubeiParse.Outcome.Ok
        assertEquals(1, ok.totalPage)
        assertEquals(2, ok.entries.size)
        assertEquals("enlighten", ok.entries[0].word)
        // ukpron 是裸文本，补成 /.../
        assertEquals("/ɪnˈlaɪtn/", ok.entries[0].phonetic)
        assertEquals("/ˌfɔːmjuˈleɪʃn/", ok.entries[1].phonetic)
    }

    @Test
    fun parsesCode20000SuccessToo() {
        val arr = JSONArray()
        arr.put(entry("skip", "skɪp", "skɪp"))
        val root = JSONObject()
        root.put("result_code", 20000)
        root.put("data_body", body(arr, 1))
        val out = BubeiParse.parseJson(root.toString())
        assertTrue(out is BubeiParse.Outcome.Ok)
        assertEquals(1, (out as BubeiParse.Outcome.Ok).entries.size)
    }

    @Test
    fun phoneticAlreadyWrappedIsNotDoubled() {
        val arr = JSONArray()
        val o = JSONObject()
        o.put("word", "basically")
        o.put("phonetic", "/ˈbeɪsɪkli/")
        arr.put(o)
        val ok = BubeiParse.parseJson(realResponse(arr, 1)) as BubeiParse.Outcome.Ok
        assertEquals("/ˈbeɪsɪkli/", ok.entries[0].phonetic)
    }

    @Test
    fun interpretFieldBecomesMeaning() {
        val arr = JSONArray()
        val o = entry("vanish", "ˈvænɪʃ", "ˈvænɪʃ")
        o.put("interpret", "v. 消失\nv. 突然不见")
        arr.put(o)
        val ok = BubeiParse.parseJson(realResponse(arr, 1)) as BubeiParse.Outcome.Ok
        assertEquals("v. 消失；v. 突然不见", ok.entries[0].meaning)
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
    fun failsWhenNoDataBodyNoErrorBody() {
        val out = BubeiParse.parseJson("{\"result_code\":500}")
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

    @Test
    fun lastPageByPageCountOrShortPage() {
        // 只有 1 页，第 0 页就是最后一页
        assertTrue(BubeiParse.isLastPage(0, 24, 1))
        // 返回 4 条（< 24）也算到底，即使 totalPage 报大
        assertTrue(BubeiParse.isLastPage(0, 4, 9))
        // 满页且还有后续页
        assertFalse(BubeiParse.isLastPage(0, 24, 9))
    }

    /** 线上真实响应原文（2026-12-13 抓包），防止以后再按 result_code 误判 */
    @Test
    fun parsesCapturedRealResponse() {
        val raw = "{\"result_code\":200,\"data_kind\":\"user_new_word\",\"data_version\":\"1.0\"," +
            "\"data_body\":{\"wordList\":[" +
            "{\"ukpron\":\"ɪnˈlaɪtn\",\"updatetime\":\"2026-12-10 10:44:32\",\"word\":\"enlighten\",\"uspron\":\"ɪnˈlaɪtn\"}," +
            "{\"ukpron\":\"ˌfɔːmjuˈleɪʃn\",\"updatetime\":\"2026-11-28 14:48:58\",\"word\":\"formulation\",\"uspron\":\"ˌfɔːrmjuˈleɪʃn\"}," +
            "{\"ukpron\":\"ˌjuːnɪˈfɔːməti\",\"updatetime\":\"2026-11-27 08:24:26\",\"word\":\"uniformity\",\"uspron\":\"ˌjuːnɪˈfɔːrməti\"}," +
            "{\"ukpron\":\"skɪp\",\"updatetime\":\"2022-07-04 10:48:04\",\"word\":\"skip\",\"uspron\":\"skɪp\"}" +
            "],\"pageInfo\":{\"totalRecord\":4.0,\"pageSize\":24.0,\"totalPage\":1.0,\"currentPage\":1.0}}}"

        val out = BubeiParse.parseJson(raw)
        assertTrue("真实响应必须判成功，不能报登录失效", out is BubeiParse.Outcome.Ok)
        val ok = out as BubeiParse.Outcome.Ok
        assertEquals(1, ok.totalPage)
        assertEquals(4, ok.entries.size)
        assertEquals(
            listOf("enlighten", "formulation", "uniformity", "skip"),
            ok.entries.map { it.word }
        )
        assertEquals("/ɪnˈlaɪtn/", ok.entries[0].phonetic)
        assertTrue(BubeiParse.isLastPage(0, ok.entries.size, ok.totalPage))
    }

    /** v3.29：去重要把「已存在跳过」的名单也带出来，不能只说「解析出 0 条」 */
    @Test
    fun splitExistingKeepsSkippedList() {
        val entries = listOf(
            BubeiParse.Entry("Enlighten", "/ɪn/", "启发"),
            BubeiParse.Entry("formulation", "/f/", ""),
            BubeiParse.Entry("uniformity", "/u/", ""),
            BubeiParse.Entry("skip", "/s/", "")
        )
        // 本机已有 enlighten / skip（忽略大小写）
        val existing = setOf("enlighten", "skip")
        val (fresh, skipped) = BubeiParse.splitExisting(entries, existing)

        assertEquals(listOf("formulation", "uniformity"), fresh.map { it.word })
        assertEquals(listOf("Enlighten", "skip"), skipped)

        // 全已存在：fresh 空，但 skipped 把名单留住，界面才能说清哪几个早就有了
        val (allFresh, allSkipped) = BubeiParse.splitExisting(entries, existing + setOf("formulation", "uniformity"))
        assertTrue(allFresh.isEmpty())
        assertEquals(4, allSkipped.size)
    }
}
