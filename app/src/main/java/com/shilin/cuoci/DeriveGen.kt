package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * 派生词：把一个词的同词根不同词性（aggravate → aggravation / aggravating）列出来。
 * 每个词只查一次，结果缓存在 Prefs 里，之后点多少次都不再花 token。
 */
object DeriveGen {

    /** 先查本地导入的词库，再读缓存，都没有才请求。返回形如「aggravation n. 加重」的若干行。 */
    fun get(ctx: Context, word: String): List<String> {
        val local = DeriveBank.lookup(ctx, word)
        if (local.isNotEmpty()) return local

        val cached = Prefs.derive(ctx, word)
        if (cached.isNotEmpty()) {
            return cached.split("|").filter { it.isNotBlank() }
        }
        if (!Ai.available(ctx)) return emptyList()

        val list = ask(ctx, word)
        if (list.isNotEmpty()) Prefs.setDerive(ctx, word, list.joinToString("|"))
        return list
    }

    private fun ask(ctx: Context, word: String): List<String> {
        val prompt = "请列出英语单词 \"$word\" 最常见的派生词（同词根、不同词性，如 -tion/-ment/-ly/-ous/-ive/-ness/-er/-able），最多 5 个。\n" +
            "每行一个，格式：单词 词性 中文简释（简释不超过 8 个字），例如：\n" +
            "aggravation n. 加重，恶化\n" +
            "aggravating adj. 令人恼火的\n" +
            "只输出列表本身，不要编号、不要解释、不要例句。"

        val content = Ai.chat(
            ctx,
            "你是一位英语词汇老师，熟悉词根词缀和构词法，只给准确的派生词。",
            prompt,
            maxTokens = 160,
            temperature = 0.3,
            readTimeout = 40000
        )

        return parse(content, word)
    }

    /** 容忍编号、破折号、中文逗号等杂格式。 */
    private fun parse(content: String, word: String): List<String> {
        val root = word.lowercase(Locale.getDefault()).take(4)
        val out = ArrayList<String>()
        for (raw in content.lines()) {
            var line = raw.trim()
            if (line.isEmpty()) continue
            // 去掉行首编号 / 项目符号
            line = line.replace(Regex("^[0-9]+[.、)）]\\s*"), "")
                .replace(Regex("^[-·•*]\\s*"), "")
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 2) continue
            val w = parts[0].trim().lowercase(Locale.getDefault())
            if (w.length < 3 || w.contains("：") || w.contains(":")) continue
            // 只留跟原词同词根的，避免模型跑题
            if (!w.startsWith(root) && !w.contains(root)) continue
            if (out.any { it.startsWith(w + " ") }) continue
            out.add(line)
            if (out.size >= 5) break
        }
        return out
    }
}
