package com.shilin.cuoci

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页文字兜底识别（v3.23）：id 失效时靠文字长相判断标题词和音标。
 */
class WordTextTest {

    @Test
    fun plainWordAcceptsCommonWords() {
        assertTrue(WordText.isPlainWord("basically"))
        assertTrue(WordText.isPlainWord("don't"))
        assertTrue(WordText.isPlainWord("well-known"))
        assertTrue(WordText.isPlainWord("O'Neil"))
    }

    @Test
    fun plainWordRejectsPhraseDigitChineseAndEmpty() {
        assertFalse(WordText.isPlainWord(""))
        assertFalse(WordText.isPlainWord("15/40"))
        assertFalse(WordText.isPlainWord("认识"))
        assertFalse(WordText.isPlainWord("四级备考（陌生单词）"))
        assertFalse(WordText.isPlainWord("new word"))
        assertFalse(WordText.isPlainWord("a"))
    }

    @Test
    fun phoneticAcceptsSlashAndBracket() {
        assertTrue(WordText.isPhonetic("/ˈbeɪsɪkli/"))
        assertTrue(WordText.isPhonetic("[beɪsɪkli]"))
    }

    @Test
    fun phoneticRejectsWordChineseAndBare() {
        assertFalse(WordText.isPhonetic("basically"))
        assertFalse(WordText.isPhonetic("释义：基本地"))
        assertFalse(WordText.isPhonetic("beɪsɪkli"))
        assertFalse(WordText.isPhonetic(""))
    }
}
