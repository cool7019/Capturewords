package com.shilin.cuoci

import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.graphics.Typeface

/**
 * 把正文里命中的错词整词加粗。
 *
 * 旧做法是「按词干前缀去找、只给前缀那一段加粗」，结果 aggravate 只粗了 aggravat、
 * ambiguous 只粗了 ambigu，尾巴还是细的——这就是看着「加粗不完整」的原因。
 * 现在改成：先把正文切成一个一个英文单词，凡是整个单词以词干开头（含 -s/-ed/-ing 等词形变化）
 * 就把这一个完整单词加粗，范围永远是整词，不会再出现半截粗半截细。
 */
object WordHighlight {

    /** [A-Za-z] 开头的词，允许内部带连字符和撇号（well-known、don't） */
    private val TOKEN = Regex("[A-Za-z][A-Za-z'’-]*")

    fun build(text: String, words: List<String>): CharSequence {
        if (text.isEmpty() || words.isEmpty()) return text
        val ss = SpannableString(text)
        val stems = ArrayList<String>()
        for (w in words) {
            val s = EssayGenerator.stem(w)
            if (s.isNotEmpty()) stems.add(s)
        }
        if (stems.isEmpty()) return ss

        for (m in TOKEN.findAll(text)) {
            val token = m.value.lowercase().replace("’", "'")
            if (!hits(token, stems)) continue
            ss.setSpan(
                StyleSpan(Typeface.BOLD),
                m.range.first,
                m.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return ss
    }

    /** 单个词的版本（例句页用） */
    fun buildOne(text: String, word: String): CharSequence {
        val root = EssayGenerator.stem(word)
        if (root.isEmpty()) return text
        return build(text, listOf(word))
    }

    /**
     * 判断这个完整单词是不是目标词的某个词形。
     * 规则：以词干开头，且多出来的后缀是常见词尾（防止 exam 命中 examination? 那属于合理命中）。
     * 这里放宽到「多出的部分不超过 8 个字母」，覆盖 -ing/-ed/-ly/-ment/-ation 这些。
     */
    private fun hits(token: String, stems: List<String>): Boolean {
        for (s in stems) {
            if (!token.startsWith(s)) continue
            val tail = token.length - s.length
            if (tail <= 8) return true
        }
        return false
    }
}
