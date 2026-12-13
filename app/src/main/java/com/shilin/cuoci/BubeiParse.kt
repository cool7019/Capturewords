package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject

/**
 * 不背单词「网页生词本」响应解析（v3.26，v3.26.1 按真实响应修正）。
 *
 * 背景：无障碍抓词依赖对方页面把文字暴露给系统，自绘/画布页面可能看不到；
 * 改走网页端已验证的通道：浏览器登录 bbdc.cn 生词本页，复制 Cookie，
 * 分页拉 `https://www.bbdc.cn/api/user-new-word?page={page}`。
 *
 * 实测真实响应（2026-12-13 用真实 Cookie 抓取）：
 *   成功：{"result_code":200,"data_body":{"wordList":[{word, ukpron, uspron, updatetime, interpret?}],
 *          "pageInfo":{totalRecord,pageSize,totalPage,currentPage}}}
 *          ——成功码是 200，不是 20000；成功时**没有** error_body。
 *   未登录：{"result_code":20000,"error_body":{"user_message":"请登录",...}}
 *          ——未登录反而返回 20000，所以不能拿 result_code 判成功，必须先看 data_body。
 *   分页：page 从 0 开始，pageSize 固定 24，返回条数 < 24 说明到底（网页 JS 同逻辑）。
 *
 * 本对象只做解析与去重，不碰网络、不碰存储，方便跑单测。
 */
object BubeiParse {

    data class Entry(val word: String, val phonetic: String, val meaning: String)

    /** 网页端每页固定 24 条，少于它说明是最后一页 */
    const val PAGE_SIZE = 24

    sealed class Outcome {
        /** 解析成功：本页条目 + 总页数 */
        data class Ok(val entries: List<Entry>, val totalPage: Int) : Outcome()
        /** 登录失效 / Cookie 无效，需要用户重新复制 Cookie */
        data class NeedLogin(val message: String) : Outcome()
        /** 响应结构异常等其它失败 */
        data class Fail(val message: String) : Outcome()
    }

    private val MEAN_KEYS = listOf(
        "interpret", "meaning", "definition", "translation", "chinese", "cn", "explain", "gloss"
    )
    private val PH_KEYS = listOf(
        "ukpron", "uspron", "phonetic", "phoneticSymbol", "pronounce", "pronunciation", "ipa", "symbol"
    )

    fun parseJson(raw: String): Outcome {
        val root = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return Outcome.Fail("响应不是 JSON：" + e.message)
        }

        // 先看有没有 data_body：有就是成功页（成功码 200 / 20000 都出现过）
        val body = root.optJSONObject("data_body")
        if (body != null) {
            val totalPage = body.optJSONObject("pageInfo")?.optInt("totalPage", 1) ?: 1
            val arr: JSONArray = body.optJSONArray("wordList")
                ?: return Outcome.Ok(emptyList(), totalPage.coerceAtLeast(1))

            val out = ArrayList<Entry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val w = o.optString("word", "").trim().trim('"', '\'', '　')
                if (!looksWord(w)) continue
                out.add(Entry(w, phoneticOf(o), meaningOf(o)))
            }
            return Outcome.Ok(out, totalPage.coerceAtLeast(1))
        }

        // 没有 data_body：看 error_body 判未登录
        val err = root.optJSONObject("error_body")
        if (err != null) {
            val msg = err.optString("user_message", "").ifBlank { err.optString("info", "") }
            return Outcome.NeedLogin(msg.ifBlank { "请登录" })
        }
        return Outcome.Fail("响应缺 data_body（result_code=" + root.optInt("result_code", -1) + "）")
    }

    /** 音标：ukpron/uspron 是裸文本（如 ɪnˈlaɪtn），补 / / 与 App 内格式对齐；已带分隔符的不重复包 */
    private fun phoneticOf(o: JSONObject): String {
        for (k in PH_KEYS) {
            val v = o.optString(k, "").trim()
            if (v.isEmpty()) continue
            if (WordText.isPhonetic(v)) return v
            return "/" + v.trim('/', '[', ']').trim() + "/"
        }
        return ""
    }

    /** 释义：interpret 可能是多行，折成一行分号 */
    private fun meaningOf(o: JSONObject): String {
        for (k in MEAN_KEYS) {
            val v = o.optString(k, "").trim()
            if (v.isEmpty()) continue
            return v.replace(Regex("\\r?\\n+"), "；").trim().trim('；')
        }
        return ""
    }

    /** 像不像一个可入库的词条：非空、不含中文、至少一个字母；允许字母、撇号、连字符、空格、点 */
    fun looksWord(w: String): Boolean {
        val s = w.trim()
        if (s.isEmpty() || s.length > 40) return false
        if (s.any { it in '一'..'鿿' }) return false
        return s.any { it.isLetter() } && s.all { it.isLetter() || it in "'’-. " }
    }

    /** 合并去重：忽略大小写；existing 是本机已有的小写词集合，返回真正要入库的条目 */
    fun dedup(entries: List<Entry>, existing: Set<String>): List<Entry> =
        splitExisting(entries, existing).first

    /**
     * 拆成「要新增」和「已存在跳过」两组（v3.29）。
     *
     * 之前只回新增列表，同步时如果 4 个词全已在本机，App 就报「解析出 0 条，没有可写入的词」——
     * 看着像解析失败，实际是全部去重跳过。把跳过名单也带出来，界面才能说清「哪几个早就有了」。
     */
    fun splitExisting(entries: List<Entry>, existing: Set<String>): Pair<List<Entry>, List<String>> {
        val seen = HashSet<String>(existing.map { it.lowercase() })
        val fresh = ArrayList<Entry>()
        val skipped = ArrayList<String>()
        for (e in entries) {
            val k = e.word.lowercase()
            if (k in seen) {
                skipped.add(e.word)
                continue
            }
            seen.add(k)
            fresh.add(e)
        }
        return fresh to skipped
    }

    /** 这一页是不是最后一页：总页数到了，或返回条数少于每页条数 */
    fun isLastPage(page: Int, fetchedOnPage: Int, totalPage: Int): Boolean =
        page + 1 >= totalPage || fetchedOnPage < PAGE_SIZE
}
