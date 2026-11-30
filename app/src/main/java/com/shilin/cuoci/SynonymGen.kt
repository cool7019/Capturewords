package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject

/**
 * 查近义词：结果按词缓存，同一个词永远只查一次。
 */
object SynonymGen {

    /** 先查缓存，没有才请求 */
    fun get(ctx: android.content.Context, word: String): List<String> {
        val cached = Prefs.synonym(ctx, word)
        if (cached.isNotEmpty()) {
            return cached.split("|").filter { it.isNotBlank() }
        }
        if (!Ai.available(ctx)) return emptyList()

        val list = ask(ctx, word)
        if (list.isNotEmpty()) Prefs.setSynonym(ctx, word, list.joinToString("|"))
        return list
    }

    private fun ask(ctx: android.content.Context, word: String): List<String> {
        val prompt = "请给出英语单词 \"$word\" 的 3-6 个意思最接近的同义词（只要单词原形，不要短语和解释）。" +
            "只输出用逗号分隔的单词，不要任何其他内容。"

        val content = Ai.chat(ctx, null, prompt, maxTokens = 60, temperature = 0.3, readTimeout = 40000)

        return content
            .replace("\n", ",")
            .replace("，", ",")
            .replace("、", ",")
            .replace(".", "")
            .split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it.length < 20 && it.split(" ").size <= 2 }
            .distinct()
            .take(6)
    }
}
