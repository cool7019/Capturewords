package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject

/**
 * 不背单词「网页生词本」响应解析（v3.26）。
 *
 * 背景：无障碍抓词依赖对方页面把文字暴露给系统，自绘/画布页面可能看不到；
 * 改走网页端已验证的通道：浏览器登录 bbdc.cn 生词本页，复制 Cookie，
 * 分页拉 `https://www.bbdc.cn/api/user-new-word?page={page}`。
 *
 * 本对象只做解析与去重，不碰网络、不碰存储，方便跑单测。
 *
 * 响应结构（据上游工具 ImQQiaoO/BubeiDanci_takeout 实测）：
 *   成功：data_body.pageInfo.totalPage（总页数），data_body.wordList[].word
 *   失败：error_body.user_message / info，顶层 result_code != 20000（未登录返回「请登录」）
 */
object BubeiParse {

    data class Entry(val word: String, val phonetic: String, val meaning: String)

    sealed class Outcome {
        /** 解析成功：本页条目 + 总页数 */
        data class Ok(val entries: List<Entry>, val totalPage: Int) : Outcome()
        /** 登录失效 / Cookie 无效，需要用户重新复制 Cookie */
        data class NeedLogin(val message: String) : Outcome()
        /** 响应结构异常等其它失败 */
        data class Fail(val message: String) : Outcome()
    }

    private val PH_KEYS = listOf(
        "phonetic", "phoneticSymbol", "phonetic_en", "pronounce", "pronunciation", "ipa", "symbol"
    )
    private val MEAN_KEYS = listOf(
        "meaning", "definition", "translation", "chinese", "cn", "explain", "gloss", "summary"
    )

    fun parseJson(raw: String): Outcome {
        val root = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return Outcome.Fail("响应不是 JSON：" + e.message)
        }
        val code = root.optInt("result_code", 20000)
        val err = root.optJSONObject("error_body")
        if (err != null || code != 20000) {
            val msg = if (err != null) {
                err.optString("user_message", "").ifBlank { err.optString("info", "") }
            } else ""
            return Outcome.NeedLogin(msg.ifBlank { "登录已失效（code=$code）" })
        }
        val body = root.optJSONObject("data_body") ?: return Outcome.Fail("响应缺 data_body")
        val totalPage = body.optJSONObject("pageInfo")?.optInt("totalPage", 1) ?: 1
        val arr: JSONArray = body.optJSONArray("wordList") ?: return Outcome.Ok(emptyList(), totalPage.coerceAtLeast(1))

        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val w = o.optString("word", "").trim().trim('"', '\'', '　')
            if (!looksWord(w)) continue
            out.add(Entry(w, firstStr(o, PH_KEYS), firstStr(o, MEAN_KEYS)))
        }
        return Outcome.Ok(out, totalPage.coerceAtLeast(1))
    }

    /** 像不像一个可入库的词条：非空、不含中文、至少一个字母；允许字母、撇号、连字符、空格、点 */
    fun looksWord(w: String): Boolean {
        val s = w.trim()
        if (s.isEmpty() || s.length > 40) return false
        if (s.any { it in '一'..'鿿' }) return false
        return s.any { it.isLetter() } && s.all { it.isLetter() || it in "'’-. " }
    }

    /** 合并去重：忽略大小写；existing 是本机已有的小写词集合，返回真正要入库的条目 */
    fun dedup(entries: List<Entry>, existing: Set<String>): List<Entry> {
        val seen = HashSet<String>(existing.map { it.lowercase() })
        val out = ArrayList<Entry>()
        for (e in entries) {
            val k = e.word.lowercase()
            if (k in seen) continue
            seen.add(k)
            out.add(e)
        }
        return out
    }

    private fun firstStr(o: JSONObject, keys: List<String>): String {
        for (k in keys) {
            val v = o.optString(k, "").trim()
            if (v.isNotEmpty()) return v
        }
        return ""
    }
}
