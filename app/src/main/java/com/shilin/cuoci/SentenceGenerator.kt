package com.shilin.cuoci

import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * 高频错词例句生成：给每个词单独写一句地道英文例句 + 中文翻译。
 * 只负责调用 API 和解析，缓存交给 SentenceStore。
 * 接口走统一的 Ai（DeepSeek / 腾讯混元 可切换）。
 */
object SentenceGenerator {

    const val GROUP_SIZE = 5

    /** 例句难度档：普通 / 四级 / 六级。 */
    const val LEVEL_NORMAL = 0
    const val LEVEL_CET4 = 1
    const val LEVEL_CET6 = 2

    fun levelName(level: Int): String = when (level) {
        LEVEL_CET4 -> "四级"
        LEVEL_CET6 -> "六级"
        else -> "普通"
    }

    /** 三档各自的写作要求，直接拼进 prompt。 */
    private fun levelRule(level: Int): String = when (level) {
        LEVEL_CET4 ->
            "难度按大学英语四级（CET-4）阅读来：每句 12-20 词；句式以主句 + 一个定语/状语/宾语从句为主；" +
                "必须体现该词的常见搭配或固定搭配；语境围绕校园、社会、科技、环境、健康等四级常考话题；" +
                "用词以四六级高频词为主，不要刻意堆砌生僻词。"
        LEVEL_CET6 ->
            "难度按大学英语六级（CET-6）/考研阅读来：每句 15-25 词；句式要有变化，至少用到非谓语、名词性从句、" +
                "倒装、插入语或平行结构中的一种；表达偏抽象、评论或学术，可适度使用同义替换的高级词；" +
                "体现该词的正式用法和常见搭配，不要写成口语流水句。"
        else ->
            "难度按高中/日常英语来：每句 8-14 词；以简单句为主，最多带一个简单从句；" +
                "只用常见词，语境贴近日常生活（吃饭、上学、出行、天气、朋友、手机等），保证一眼能读懂。"
    }

    private const val SYSTEM_PROMPT =
        "你是一位英语老师，擅长为学生的易错词写出地道、难度可控的例句，并给出准确的中文翻译。"

    class Item(val word: String, val english: String, val chinese: String, val level: Int)

    /**
     * 按每组 [GROUP_SIZE] 个词并发请求，返回成功生成的句子（失败的词会被跳过）。
     * 全部失败时抛出异常，方便上层提示。
     */
    fun generateAll(
        ctx: android.content.Context,
        words: List<String>,
        level: Int,
        onProgress: (done: Int, total: Int) -> Unit
    ): List<Item> {
        if (words.isEmpty()) return emptyList()
        val groups = words.chunked(GROUP_SIZE)
        val out = arrayOfNulls<List<Item>>(groups.size)
        val errs = arrayOfNulls<String>(groups.size)
        val latch = CountDownLatch(groups.size)
        val done = AtomicInteger(0)

        for ((i, g) in groups.withIndex()) {
            Thread {
                try {
                    out[i] = generateOne(ctx, g, level)
                } catch (e: Exception) {
                    errs[i] = e.message
                } finally {
                    onProgress(done.incrementAndGet(), groups.size)
                    latch.countDown()
                }
            }.start()
        }
        latch.await()

        val ok = out.filterNotNull().flatten()
        if (ok.isEmpty()) {
            val firstErr = errs.firstOrNull { it != null } ?: "未知错误"
            throw RuntimeException(firstErr)
        }
        return ok
    }

    private fun generateOne(ctx: android.content.Context, words: List<String>, level: Int): List<Item> {
        val content = Ai.chat(
            ctx,
            SYSTEM_PROMPT,
            buildPrompt(words, level),
            maxTokens = 800,
            temperature = 0.8
        )
        val items = splitBlocks(content)
        if (items.isEmpty()) throw RuntimeException("模型没有按格式返回")
        // 只保留请求里的词，避免模型自行加词
        return words.mapNotNull { w ->
            items.firstOrNull { it.first.equals(w, ignoreCase = true) }?.let {
                Item(w, it.second, it.third, level)
            }
        }
    }

    private fun buildPrompt(words: List<String>, level: Int): String {
        val sb = StringBuilder()
        sb.append("请给下面每个单词各写 1 个英语例句，要求：\n")
        sb.append("1. ").append(levelRule(level)).append("\n")
        sb.append("2. 必须真正用上该单词（可用复数、时态、词性变化），并体现它最常见的搭配；\n")
        sb.append("3. 句子要有真实语境和一定信息量，不要写成「I like ...」这种干巴巴的句子；\n")
        sb.append("4. 严格按下面格式输出，编号与单词一一对应，不要输出解释、不要加粗或用星号：\n")
        sb.append("[1] 单词\n")
        sb.append("EN: 英文例句\n")
        sb.append("ZH: 中文翻译\n")
        sb.append("[2] 单词\n")
        sb.append("EN: ...\n")
        sb.append("ZH: ...\n\n")
        sb.append("单词列表：")
        sb.append(words.joinToString(", "))
        return sb.toString()
    }

    /** 解析成 (单词, 英文例句, 中文翻译) 三元组，容忍换行和多余空行。 */
    private fun splitBlocks(content: String): List<Triple<String, String, String>> {
        val out = ArrayList<Triple<String, String, String>>()
        val headRe = Regex("^\\[(\\d+)\\]\\s*(.+)$")

        var word: String? = null
        var en = StringBuilder()
        var zh = StringBuilder()
        var mode = 0 // 1 = 正在读 EN，2 = 正在读 ZH

        fun flush() {
            val w = word?.trim() ?: return
            val e = en.toString().trim()
            val z = zh.toString().trim()
            if (w.isNotEmpty() && e.isNotEmpty()) out.add(Triple(w, e, z))
        }

        for (raw in content.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val m = headRe.find(line)
            if (m != null) {
                flush()
                word = m.groupValues[2].trim()
                en = StringBuilder()
                zh = StringBuilder()
                mode = 0
                continue
            }
            when {
                line.startsWith("EN:", ignoreCase = true) -> {
                    mode = 1
                    en.append(line.substring(3).trim())
                }
                line.startsWith("ZH:", ignoreCase = true) -> {
                    mode = 2
                    zh.append(line.substring(3).trim())
                }
                mode == 1 -> en.append(" ").append(line)
                mode == 2 -> zh.append(" ").append(line)
            }
        }
        flush()
        return out
    }
}
