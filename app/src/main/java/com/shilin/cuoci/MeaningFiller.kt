package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject

/**
 * 用 AI 批量补全单词的音标和中文释义。
 */
object MeaningFiller {

    class Item(val word: String, val phonetic: String, val meaning: String)

    fun fill(ctx: android.content.Context, words: List<String>): List<Item> {
        if (words.isEmpty()) return emptyList()

        // 先查本地词库，命中就不花钱了
        val out = ArrayList<Item>()
        val need = ArrayList<String>()
        for (w in words) {
            val hit = WordBank.lookup(w)
            if (hit != null && hit.meaning.isNotEmpty()) {
                out.add(Item(w, hit.phonetic, hit.meaning))
            } else {
                need.add(w)
            }
        }

        // 本地没有的才交给 AI
        if (need.isNotEmpty() && Ai.available(ctx)) {
            out.addAll(aiFill(ctx, need))
        }
        return out
    }

    private fun aiFill(ctx: android.content.Context, words: List<String>): List<Item> {
        val resp = Ai.chat(
            ctx, null, buildPrompt(words),
            // 每个词约 45 token（音标+释义），加一点余量
            maxTokens = minOf(150 + words.size * 45, 1400),
            temperature = 0.3,
            readTimeout = 90000
        )
        return parse(resp)
    }

    private fun buildPrompt(words: List<String>): String {
        val sb = StringBuilder()
        sb.append("请给出下面每个英语单词的音标和中文释义。要求：\n")
        sb.append("1. 音标用美式或英式均可，用 / / 包起来；\n")
        sb.append("2. 中文释义写成「词性. 中文」的形式，最多 3 个义项，简洁明了；\n")
        sb.append("3. 只输出一个 JSON 数组，不要输出其他任何内容，格式为：\n")
        sb.append("[{\"w\":\"单词\",\"ph\":\"/音标/\",\"m\":\"词性. 释义\"}]\n\n")
        sb.append("单词列表：")
        sb.append(words.joinToString(", "))
        return sb.toString()
    }

    private fun parse(content: String): List<Item> {
        val start = content.indexOf('[')
        val end = content.lastIndexOf(']')
        if (start < 0 || end <= start) throw RuntimeException("模型返回格式不对")

        val arr = JSONArray(content.substring(start, end + 1))
        val out = ArrayList<Item>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val w = o.optString("w", "").trim()
            if (w.isEmpty()) continue
            val ph = o.optString("ph", "").replace("*", "").trim()
            val m = o.optString("m", "").replace("*", "").replace("\n", " ").trim()
            out.add(Item(w, ph, m))
        }
        return out
    }
}
