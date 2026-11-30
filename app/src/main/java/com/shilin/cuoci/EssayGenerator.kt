package com.shilin.cuoci

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * 调用 AI（DeepSeek / 腾讯混元）：把错词按每组 8 个分组，每组生成一篇短文 + 中文译文。
 * 短文分「普通 / 四级 / 六级」三档，篇幅和句式复杂度依次递增。
 */
object EssayGenerator {

    const val GROUP_SIZE = 8

    private const val SYSTEM_PROMPT =
        "你是一位英语写作老师，擅长把学生记错的单词自然融入短小精悍的英语短文。"

    class Part(
        val words: List<String>,
        val english: String,
        val chinese: String,
        val missing: List<String>,
        val level: Int = LEVEL_NORMAL
    )

    /** 短文难度档：0 普通 / 1 四级 / 2 六级 / 3 长难句。 */
    const val LEVEL_NORMAL = SentenceGenerator.LEVEL_NORMAL
    const val LEVEL_CET4 = SentenceGenerator.LEVEL_CET4
    const val LEVEL_CET6 = SentenceGenerator.LEVEL_CET6
    const val LEVEL_LONG = 3

    /** 全部档位，存/读/列档位时统一用这一份，别再各处手写 0/1/2 */
    val LEVELS = intArrayOf(LEVEL_NORMAL, LEVEL_CET4, LEVEL_CET6, LEVEL_LONG)

    fun levelName(level: Int): String =
        if (level == LEVEL_LONG) "长难句" else SentenceGenerator.levelName(level)

    fun generateAll(
        ctx: android.content.Context,
        words: List<String>,
        level: Int,
        onProgress: (done: Int, total: Int) -> Unit
    ): List<Part> {
        val groups = words.chunked(GROUP_SIZE)
        val out = arrayOfNulls<Part>(groups.size)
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

        val ok = out.filterNotNull()
        if (ok.isEmpty()) {
            val firstErr = errs.firstOrNull { it != null } ?: "未知错误"
            throw RuntimeException(firstErr)
        }
        // 按原顺序返回，并保留失败组的信息
        return groups.indices.mapNotNull { out[it] }
    }

    private fun generateOne(ctx: android.content.Context, words: List<String>, level: Int): Part {
        val content = Ai.chat(
            ctx,
            SYSTEM_PROMPT,
            buildPrompt(words, level),
            maxTokens = maxTokens(level),
            temperature = if (level == LEVEL_LONG) 0.9 else 1.1
        )
        val pair = split(content)
        val missing = words.filter { !appears(it, pair.first) }
        return Part(words, pair.first, pair.second, missing, level)
    }

    private fun maxTokens(level: Int): Int = when (level) {
        LEVEL_LONG -> 1100
        LEVEL_CET6 -> 620
        LEVEL_CET4 -> 480
        else -> 360
    }

    private fun buildPrompt(words: List<String>, level: Int): String {
        val sb = StringBuilder()
        sb.append("任务：把下面这组学生记不住的单词，写成一篇连贯的英语短文（不是造句，也不是词义解释）。\n")
        sb.append("目标档位：").append(levelName(level)).append("。\n\n")

        when (level) {
            LEVEL_LONG -> {
                sb.append("长度 180–260 词，一篇完整的议论文式短文（3 段足够）。\n")
                sb.append("核心要求：几乎每一句都要是长难句，单句 35–55 词；全文最多允许 2 个短句用来调节节奏。\n")
                sb.append("每个长难句至少同时用到下面两种结构，并在句子里真实起作用（不是为了堆砌）：\n")
                sb.append("  · 定语从句（which/whose/where 引导，可含介词前置）\n")
                sb.append("  · 名词性从句（that/what/whether 作主语、宾语或同位语）\n")
                sb.append("  · 非谓语（分词作状语/后置定语、不定式作目的或结果）\n")
                sb.append("  · 插入语或同位语（用破折号、逗号对隔开）\n")
                sb.append("  · 倒装或强调结构（Not until… / Only when… / It is … that…）\n")
                sb.append("  · 平行结构（not only… but also… / 三项并列）\n")
                sb.append("主题限定为抽象议论文：教育公平、科技与人、环境责任、城市化、信息过载任选其一。\n")
                sb.append("词汇要求：以六级及以上表达为主，允许 1–2 个学术词，但不要生僻到读不懂；不要出现口语化缩写（don't、isn't）。\n")
                sb.append("译文要求：中文逐句对应翻译，每句一行，句数与英文严格一致，方便对照学语法；译文必须整句中文化，不要夹原文英文单词（专有名词除外）。\n")
            }
            LEVEL_CET6 -> {
                sb.append("长度 130–180 词，达到大学英语六级阅读难度。\n")
                sb.append("句式：至少两处复杂结构（非谓语动词、名词性从句、倒装、插入语或平行结构），并保证长短句交错，不要全是一个长度。\n")
                sb.append("词汇：用抽象、偏学术的表达，做 2–3 处高级同义替换（如用 pose a threat to 替代 be bad for），避免口语化。\n")
                sb.append("逻辑：要有明确的论点 → 例证/原因 → 结论的推进，用 consequently / nevertheless / in this regard 这类连接词串起来。\n")
                sb.append("主题建议：社会现象、科技发展、教育公平、环境与健康等议论文话题。\n")
            }
            LEVEL_CET4 -> {
                sb.append("长度 90–130 词，达到大学英语四级写作难度。\n")
                sb.append("句式：至少包含 1–2 个从句（定语从句、状语从句或宾语从句），其余用简单句和并列句，全篇不要出现超长句。\n")
                sb.append("词汇：四六级常见搭配，避免生僻词；同一实词不要靠反复出现撑篇幅，用代词和同义替换衔接。\n")
                sb.append("结构：开头点题一句，中间两三句展开，最后一句收束或给建议。\n")
                sb.append("主题建议：校园生活、社会热点、科技、环境或健康。\n")
            }
            else -> {
                sb.append("长度 60–90 词，用简单句和常见连词（and / but / so / because / when），词汇不超过四级大纲常用词。\n")
                sb.append("讲一件具体的小事或日常场景（比如一次迟到、一次购物、一节实验课），有开头、经过、结尾，读起来轻松。\n")
            }
        }

        sb.append("\n通用要求：\n")
        sb.append("1. 必须自然地用到每一个单词，可以用它们的词形变化（复数、过去式、名词化、分词），每个至少出现一次；\n")
        sb.append("2. 内容要连贯，围绕一个主题展开，绝不能写成一句一个词的造句罗列；\n")
        sb.append("3. 不要在单词上加任何标记（不要星号、下划线、加粗、括号注释）；\n")
        sb.append("4. 严格按下面的格式输出，不要输出标题、字数说明或其他任何内容：\n")
        sb.append("[ENGLISH]\n英文短文\n[CHINESE]\n中文译文\n\n")
        sb.append("单词列表：")
        sb.append(words.joinToString(", "))
        return sb.toString()
    }

    /** 拆出英文和中文。 */
    private fun split(content: String): Pair<String, String> {
        val marker = "[CHINESE]"
        val i = content.indexOf(marker, ignoreCase = true)
        if (i < 0) {
            return Pair(content.replace("[ENGLISH]", "").trim(), "")
        }
        val en = content.substring(0, i).replace("[ENGLISH]", "").trim()
        val zh = content.substring(i + marker.length).trim()
        return Pair(en, zh)
    }

    /** 取词根，用于宽松匹配（magnetic -> magnet）。 */
    fun stem(word: String): String {
        val w = word.lowercase().replace("·", "").replace("-", "").replace(" ", "").trim()
        if (w.isEmpty()) return w
        return if (w.length <= 5) w else w.substring(0, w.length - 2)
    }

    fun appears(word: String, text: String): Boolean {
        val root = stem(word)
        if (root.isEmpty()) return true
        return text.lowercase().contains(root)
    }
}