package com.shilin.cuoci

/**
 * 单词页文字识别的纯规则（v3.23）。
 *
 * 不依赖 Android API，方便跑单测。无障碍控件 id 在不同版本的「不背单词」
 * 上会变，所以 id 读不到时退回到「按文字长相打分」：
 *  - 详情页标题：纯英文词（允许撇号、连字符），不含数字、中文、空格短语；
 *  - 音标：被 / / 或 [ ] 包住的那一行。
 */
object WordText {

    /** 纯英文单词：字母开头，后续只允许字母、撇号、连字符，长度 2~31 */
    private val WORD_RE = Regex("^[A-Za-z][A-Za-z'’\\-]{1,30}$")

    /** 像不像详情页标题词 */
    fun isPlainWord(t: String): Boolean {
        val s = t.trim()
        if (s.length < 2 || s.length > 31) return false
        return WORD_RE.matches(s)
    }

    /** 像不像音标行：/ˈbeɪsɪkli/ 或 [beɪsɪkli] */
    fun isPhonetic(t: String): Boolean {
        val s = t.trim()
        if (s.length < 3 || s.length > 40) return false
        val open = s[0]
        val close = s[s.length - 1]
        val wrapped = (open == '/' && close == '/') || (open == '[' && close == ']')
        if (!wrapped) return false
        // 音标里允许国际音标字符、空格、重音符号；不应出现中文
        if (s.any { it in '一'..'鿿' }) return false
        return true
    }
}
