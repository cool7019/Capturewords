package com.shilin.cuoci

/**
 * 查近义词：结果按词缓存，同一个词永远只查一次。
 * v2：每个条目都要求 AI 带上「词性. 中文释义」，本地词库查不到的词也不会只剩一个光秃秃的英文。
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
        val prompt =
            "给出英语单词 \"$word\" 的 3-6 个意思最接近的近义词。" +
                "每一条都必须写成「单词 词性. 中文释义」，词性用 n./v./adj./adv. 这种缩写，例如：" +
                "boating n. 乘船; cruising v. 巡航航行; navigating v. 领航导航。" +
                "条目之间用分号分隔；只要单词和释义，不要短语、不要整句解释、不要例句。"

        val content = Ai.chat(ctx, null, prompt, maxTokens = 160, temperature = 0.3, readTimeout = 40000)

        val headRe = Regex("^[*•·\\-\\d\\.、\\s]*([a-zA-Z][a-zA-Z'\\-]*(?:\\s+[a-zA-Z][a-zA-Z'\\-]*)?)\\s*(.*)$")
        return content
            .split(Regex("[;；,，、\n]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { piece ->
                val m = headRe.matchEntire(piece) ?: return@mapNotNull null
                val head = m.groupValues[1].lowercase()
                val tail = m.groupValues[2].trim().trimEnd('.', '。')
                if (head.length < 2 || head.length > 18) return@mapNotNull null
                if (head.split(" ").size > 2) return@mapNotNull null
                if (head == word.lowercase()) return@mapNotNull null   // 别把原词自己当近义词
                if (tail.isEmpty()) head else "$head  $tail"
            }
            .distinct()
            .take(6)
    }
}
