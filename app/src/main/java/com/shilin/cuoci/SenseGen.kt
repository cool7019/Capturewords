package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * 语境辨义（v3.6）：给一个多义词造一段真实英文语境，让用户判断它【在这段话里】是哪个意思。
 *
 * 思路：一个词有好几个义项，背单词表只会记住第一个；真正考的是「读句子时能不能挑对那个义项」。
 * 所以每题 = 一段 2~3 句的英文 + 4 个该词的义项（1 个正确 + 3 个同词的其他义项），
 * 答完再给整段译文和「凭什么这么判断」的一句解析。
 *
 * 和例句生成（SentenceGenerator）一样：走统一 Ai 通道，文本块格式输出，
 * 正确答案由代码把「正确义项 + 干扰项」打乱后定位，不依赖模型自己给答案字母。
 */
object SenseGen {

    const val GROUP_SIZE = 4

    private const val SYSTEM_PROMPT =
        "你是一位英语精读老师，擅长把一个多义词放进真实语境，考学生「这里到底是哪个意思」。"

    class Item(
        val word: String,
        val ctx: String,       // 英文语境（2~3 句）
        val zh: String,        // 整段中文翻译
        val sense: String,     // 这段语境里的正确义项
        val others: List<String>, // 同一个词的其他义项（干扰项）
        val why: String        // 判断依据（中文一句）
    ) {
        /** 打乱后的 4 个选项；用词做种子，同一个词每次进来顺序一致，不会闪。 */
        fun options(): List<String> {
            val all = ArrayList<String>()
            all.add(sense)
            all.addAll(others)
            val rnd = java.util.Random(word.lowercase().hashCode().toLong())
            for (i in all.indices.reversed()) {
                val j = rnd.nextInt(i + 1)
                val t = all[i]; all[i] = all[j]; all[j] = t
            }
            return all
        }

        fun answerIndex(): Int = options().indexOf(sense)
    }

    /**
     * 分批并发生成，返回成功解析出来的题（解析失败的词直接跳过）。
     * 全部失败时抛异常，交给上层提示。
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
            val firstErr = errs.firstOrNull { it != null } ?: "模型没有按格式返回"
            throw RuntimeException(firstErr)
        }
        return ok
    }

    private fun generateOne(ctx: android.content.Context, words: List<String>, level: Int): List<Item> {
        val content = Ai.chat(
            ctx,
            SYSTEM_PROMPT,
            buildPrompt(words, level),
            maxTokens = 1600,
            temperature = 0.85
        )
        val items = parse(content)
        if (items.isEmpty()) throw RuntimeException("模型没有按格式返回")
        // 只保留请求里的词，避免模型自己加词
        return words.mapNotNull { w ->
            items.firstOrNull { it.word.equals(w, ignoreCase = true) }
        }
    }

    private fun levelRule(level: Int): String = when (level) {
        SentenceGenerator.LEVEL_CET6 ->
            "语境难度按六级/考研阅读：2~3 句，共 70~100 词，可用抽象话题（社会、心理、科技伦理），句子结构要有从句或插入语。"
        SentenceGenerator.LEVEL_NORMAL ->
            "语境难度按高中/日常：2~3 句，共 45~70 词，用常见词，讲生活里的事（点外卖、赶车、室友、手机、天气）。"
        else ->
            "语境难度按四级阅读：2~3 句，共 60~85 词，话题偏校园、科技、环境、健康、消费。"
    }

    private fun buildPrompt(words: List<String>, level: Int): String {
        val sb = StringBuilder()
        sb.append("请给下面每个单词各出一道「语境辨义」题：把词放进一段真实语境，考它在这里究竟是什么意思。\n")
        sb.append("要求：\n")
        sb.append("1. ").append(levelRule(level)).append("\n")
        sb.append("2. 目标词在整段里只出现 1 次（可用时态、单复数、词性变化），整段必须明显指向它的【一个非最基础的常见义项】；")
        sb.append("语境里要有足够线索（搭配、上下文事实），让懂这个词的人能判断出来，而不是靠猜。\n")
        sb.append("3. SENSE 写它在这段里的中文义项，要具体到词性和对象，例如「v. 放弃（计划、权利）」，不要只写「放弃」。\n")
        sb.append("4. D1/D2/D3 写同一个词【另外三个】常见义项的中文，同样要具体，且彼此不能近义、不能和 SENSE 近义。\n")
        sb.append("5. ZH 给整段的中文翻译，忠实通顺，不要漏句。\n")
        sb.append("6. WHY 用一句中文说明「是哪个搭配或哪处上下文决定了这里取这个义项」，20~45 字。\n")
        sb.append("7. 严格按下面格式输出，用英文冒号，除了这些内容不要输出任何多余的字、不要 markdown、不要编号以外的解释：\n\n")
        sb.append("[1] 单词\n")
        sb.append("CTX: 英文语境\n")
        sb.append("ZH: 中文翻译\n")
        sb.append("SENSE: 正确义项\n")
        sb.append("D1: 干扰义项\n")
        sb.append("D2: 干扰义项\n")
        sb.append("D3: 干扰义项\n")
        sb.append("WHY: 判断依据\n")
        sb.append("[2] 单词\n")
        sb.append("CTX: ...\n\n")
        sb.append("单词列表：")
        sb.append(words.joinToString(", "))
        return sb.toString()
    }

    private val HEAD = Regex("^\\[(\\d+)\\]\\s*(.+)$")
    // 键允许带数字（D1/D2/D3），否则 "D1" 会因为 1 不是字母而匹配不上
    private val FIELD = Regex("^([A-Za-z][A-Za-z0-9]{0,5})\\s*[:：]\\s*(.*)$")

    /**
     * 解析文本块。容忍：中英文冒号、字段换行续写、模型多说一句废话、编号跳号。
     * 只有 word / ctx / sense 齐全、且凑得出 3 个不重复干扰义项时才算一条有效题。
     */
    fun parse(content: String): List<Item> {
        val out = ArrayList<Item>()
        var word: String? = null
        val f = HashMap<String, StringBuilder>()
        var cur = ""

        fun flush() {
            val w = word?.trim() ?: return
            val ctx = get(f, "CTX")
            val sense = get(f, "SENSE")
            if (w.isEmpty() || ctx.isEmpty() || sense.isEmpty()) return
            val others = ArrayList<String>()
            for (k in listOf("D1", "D2", "D3")) {
                val d = get(f, k)
                if (d.isEmpty()) continue
                if (d == sense) continue
                if (others.any { it == d }) continue
                others.add(d)
            }
            if (others.size < 3) return
            out.add(Item(w, ctx, get(f, "ZH"), sense, others.take(3), get(f, "WHY")))
        }

        for (raw in content.lines()) {
            val line = raw.trim().trim('*').trim()
            if (line.isEmpty()) continue
            val h = HEAD.find(line)
            if (h != null) {
                flush()
                word = h.groupValues[2].trim().trim('*', '"', '\'', '.', '：', ':')
                f.clear()
                cur = ""
                continue
            }
            val m = FIELD.find(line)
            if (m != null) {
                val key = m.groupValues[1].uppercase()
                if (key in setOf("CTX", "ZH", "SENSE", "D1", "D2", "D3", "WHY")) {
                    cur = key
                    f.putIfAbsent(key, StringBuilder())
                    val b = f[key]!!
                    if (b.isNotEmpty()) b.append(' ')
                    b.append(m.groupValues[2].trim())
                    continue
                }
            }
            // 续行：接到当前字段后面
            if (cur.isNotEmpty()) {
                f[cur]?.append(' ')?.append(line)
            }
        }
        flush()
        return out
    }

    private fun get(f: Map<String, StringBuilder>, k: String): String =
        f[k]?.toString()?.trim()?.replace(Regex("\\s+"), " ") ?: ""

    // ---------- 缓存（当天）----------

    fun toJson(items: List<Item>): String {
        val arr = JSONArray()
        for (it in items) {
            val o = JSONObject()
            o.put("w", it.word)
            o.put("c", it.ctx)
            o.put("z", it.zh)
            o.put("s", it.sense)
            o.put("d", JSONArray(it.others))
            o.put("y", it.why)
            arr.put(o)
        }
        return arr.toString()
    }

    fun fromJson(s: String): List<Item> {
        if (s.isBlank()) return emptyList()
        val out = ArrayList<Item>()
        try {
            val arr = JSONArray(s)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ds = ArrayList<String>()
                val da = o.optJSONArray("d")
                if (da != null) for (j in 0 until da.length()) ds.add(da.optString(j))
                if (ds.size < 3) continue
                out.add(
                    Item(
                        o.optString("w"), o.optString("c"), o.optString("z"),
                        o.optString("s"), ds.take(3), o.optString("y")
                    )
                )
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return out
    }
}