package com.shilin.cuoci

/**
 * 词书无障碍抓取的纯文本判定策略（v3.44）。
 *
 * 从 AccessibilityService 里拆出来，方便 JVM 单测覆盖噪声过滤；
 * 这里不依赖 Android Node，只决定一个候选字符串是否值得进入预览。
 */
object HarvestPolicy {

    private val POS_NOISE = setOf(
        "adj", "adv", "prep", "conj", "pron", "v", "n", "a", "ad",
        "vt", "vi", "aux", "abbr", "phr", "pl", "sing", "art", "num", "int"
    )

    fun cleanWord(word: String): String =
        word.trim().trim('.', '。', '、', ':', '：')

    /**
     * 基础词形判断。
     *
     * @param byWordId 是否来自不背单词专用的 tv_word 节点。专用 id 可信度高，
     *   不再套用“首字母大写且无中文就是标题”的启发式误杀。
     */
    fun looksLikeHeadword(raw: String, byWordId: Boolean): Boolean {
        val w = cleanWord(raw)
        if (w.isEmpty() || w.length == 1) return false

        val lower = w.lowercase()
        if (lower in POS_NOISE) return false

        if (!byWordId && w != lower && !w.any { it.code in 0x4E00..0x9FFF }) {
            return false
        }
        return true
    }

    /**
     * 是否接受一个候选词。
     *
     * 专用词行、带行内/兄弟中文释义的节点可以直接接受；其它通用遍历节点必须命中
     * 内置词库，避免把切页动画、搜索框残留输入（例如随机敲出的 djejkk）当成单词。
     */
    fun acceptCandidate(
        raw: String,
        byWordId: Boolean,
        hasMeaning: Boolean,
        knownWord: Boolean
    ): Boolean {
        if (!looksLikeHeadword(raw, byWordId)) return false
        return byWordId || hasMeaning || knownWord
    }

    /** 同一屏可见词的轻量签名；切本/翻页后即使词已在总表中，也能重置“连续无新词”判停。 */
    fun screenSignature(words: List<String>): String =
        words.take(40).joinToString("|") { cleanWord(it).lowercase() }
}
