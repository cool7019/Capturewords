package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 语境辨义 · 答题页的「译成中文」（v3.28）。
 *
 * 为什么不能直接把整段译文摆出来：SenseGen 出题时本来就带了一份 zh（整段翻译），
 * 但译文里目标词的中文就是答案本身——答题前给出去等于送分。所以这个功能走一条独立请求：
 *
 *  1. 让模型逐句翻译，但**目标词留英文原形不译**，学生照样能靠中文读懂句子结构；
 *  2. 额外禁止译文出现 4 个选项里的任何一种中文说法（同义改写也不行），堵住间接剧透；
 *  3. 本地再做一次遮词兜底：模型不听话、把词译了，也会被正则打回 ____。
 *
 * 解析出来的结果缓存到内存（按 词+语境 的哈希），同一道题再点不用二次请求。
 */
object QuizTranslate {

    /** 一道题的译文：逐句中文 + 一句结构提示 */
    class Tr(val lines: List<String>, val hint: String) {
        fun text(): String = lines.joinToString("\n")
    }

    private const val SYSTEM =
        "你是一位英语精读老师，任务是帮学生读懂句子结构。你严格不下答案，也不暗示答案。"

    /** 目标词在译文里统一留成这个占位，既保留位置又不给中文 */
    const val BLANK = "____"

    fun buildPrompt(word: String, ctx: String, options: List<String>): String {
        val opts = options.mapIndexed { i, s ->
            val l = ('A' + i)
            "$l. $s"
        }.joinToString("\n")
        return """
目标词：$word
英文原文：
$ctx

学生要选的 4 个义项（这是答案，绝对不能在译文里透露）：
$opts

请输出 JSON，只有两个字段：
{"lines":["第1句译文","第2句译文"],"hint":"一句话提示"}

硬性要求：
1. lines 按原文句子顺序逐句翻译，一句一条，条数和原文句子数一致，不要合并。
2. 目标词 $word 以及它的任何变形（复数、过去式、ing 形式等），在译文里一律写成 $BLANK，保留原位置；不要翻译成中文，也不要加括号解释它在这句里是什么意思。
3. 译文里不能出现上面 A/B/C/D 任何一个义项的中文说法，同义改写也不行；也不要出现「这里的 XX 表示……」这类判断句。
4. hint 只讲句子结构或上下文逻辑（转折、因果、让步、举例），不涉及目标词的含义。
5. 只输出 JSON，不要代码围栏，不要任何解释。
""".trim()
    }

    /**
     * 本地兜底遮词：模型把目标词译成中文（或原样保留）时，统一换成 ____。
     * 只处理英文原词；中文译法靠 prompt 约束，本地无法可靠识别。
     */
    fun mask(text: String, word: String): String {
        if (text.isBlank() || word.isBlank()) return text
        val stem = EssayGenerator.stem(word).ifBlank { word }
        val re = try {
            Regex("(?i)\\b" + Regex.escape(stem) + "[A-Za-z]{0,9}\\b")
        } catch (e: Exception) {
            return text
        }
        return re.replace(text, BLANK)
    }

    /** 解析模型输出：容忍代码围栏、前后废话、字段名小写/大写混用。 */
    fun parse(raw: String, word: String = ""): Tr {
        val s = raw.replace(Regex("(?is)```[a-zA-Z]*"), "").trim()
        val l = s.indexOf('{')
        val r = s.lastIndexOf('}')
        if (l < 0 || r <= l) throw RuntimeException("模型没按 JSON 返回：" + s.take(120))
        val o = try {
            JSONObject(s.substring(l, r + 1))
        } catch (e: Exception) {
            throw RuntimeException("译文 JSON 解析失败：" + s.take(120))
        }

        val lines = ArrayList<String>()
        val arr = o.optJSONArray("lines")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val t = arr.optString(i, "").trim()
                if (t.isNotEmpty()) lines.add(t)
            }
        }
        if (lines.isEmpty()) {
            // 兜底：有些模型给的是整段 translation 字段，按句号切
            val whole = o.optString("translation", "").ifBlank { o.optString("zh", "") }.trim()
            if (whole.isNotEmpty()) {
                whole.split(Regex("(?<=[。！？!?])")).map { it.trim() }
                    .filter { it.isNotEmpty() }.forEach { lines.add(it) }
            }
        }
        if (lines.isEmpty()) throw RuntimeException("译文是空的，重试一次或换个模型")

        val masked = lines.map { mask(stripIndex(it), word) }
        val hint = o.optString("hint", "").trim()
        return Tr(masked, hint)
    }

    /** 模型有时给「1. xxx」，行首序号对阅读没用，去掉 */
    private fun stripIndex(s: String): String =
        s.replace(Regex("^\\s*[0-9]{1,2}[.、)）]\\s*"), "").trim()

    /** 走一次 AI：失败直接把原始异常抛给界面，由界面显示可操作的原因 */
    fun translate(ctx: Context, word: String, ctxText: String, options: List<String>): Tr {
        val raw = Ai.chat(
            ctx,
            SYSTEM,
            buildPrompt(word, ctxText, options),
            maxTokens = 700,
            temperature = 0.2,
            readTimeout = 60000
        )
        return parse(raw, word)
    }
}
