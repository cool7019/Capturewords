package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 四六级阅读套题生成。
 *
 * 拆成两次调用：长篇阅读一次、仔细阅读一次。
 * 原因很实际：一套完整阅读题（15 段长文 + 10 条 statement + 2 篇短文 + 10 道选择题 + 解析）
 * 中文算下来 2500+ token，塞进一次请求既容易顶满 max_tokens 被截断，出错也没法只重做一半；
 * 拆开后每半边 2000 上下，超时就只重跑那一半。
 */
object ExamGen {

    const val LV4 = 0
    const val LV6 = 1

    const val TYPE_LONG = 0
    const val TYPE_CARE = 1
    const val TYPE_BOTH = 2

    /** 一道题：题干 + 选项（仔细阅读 4 个）+ 答案 + 中文解析。 */
    class Q(val stem: String, val opts: List<String>, val answer: String, val why: String)

    /** 长篇阅读：15 段带字母的文章 + 10 条段落信息匹配 statement。 */
    class LongPaper(val title: String, val paras: List<String>, val stmts: List<Q>)

    /** 仔细阅读的一篇：短文正文（可能多段，用 \n 分隔）+ 5 道选择题。 */
    class Care(val title: String, val body: String, val qs: List<Q>)

    fun levelName(lv: Int): String = if (lv == LV6) "六级" else "四级"

    fun typeName(t: Int): String = when (t) {
        TYPE_LONG -> "长篇阅读"
        TYPE_CARE -> "仔细阅读"
        else -> "长篇 + 仔细"
    }

    /**
     * 词汇池：从用户记过的错词里挑一批带进命题。
     * 排序按「被记错的天数」降序、再按最近时间——错得最多的词，最该在阅读里再撞一次。
     * 上限 120：一篇文章塞不下更多，提示词太长模型反而顾不上。
     */
    fun wordPool(limit: Int = 120): List<String> {
        val st = WordStore.allStats()
        if (st.isEmpty()) return emptyList()
        return st.sortedWith(compareByDescending<WordStore.Stat> { it.count }.thenByDescending { it.lastTime })
            .take(limit)
            .map { it.word.trim() }
            .filter { it.isNotBlank() && it.length <= 20 }
    }

    private fun poolBlock(words: List<String>, six: Boolean): String {
        if (words.isEmpty()) return ""
        val target = if (six)
            "长篇争取自然用上 30 个以上、仔细阅读每篇 10–12 个"
        else
            "长篇争取自然用上 25 个以上、仔细阅读每篇 8–10 个"
        return "【词汇池】下面这些词是用户在背单词时真正答错的词（按错误次数排序）：\n" +
            words.joinToString(", ") + "\n" +
            "命题要求：把这些词尽量自然地嵌进文章正文、statement / 题干和正确选项的改写里（可用 -s/-ed/-ing 等变形）。" +
            "原则是宁缺勿滥：语义不合适的词就跳过，绝不能为塞词写出别扭句子，也不能让上下文露馅；读者不应看出这些词是刻意安排的。" +
            target + "。\n"
    }

    /** 生成结果里到底用上了哪些错词（按词边界匹配，允许常见词形变化）。 */
    fun usedWords(words: List<String>, texts: List<String>): List<String> {
        if (words.isEmpty() || texts.isEmpty()) return emptyList()
        val sb = StringBuilder()
        for (t in texts) sb.append(' ').append(t)
        val low = sb.toString().lowercase()
        val out = ArrayList<String>()
        for (w in words) {
            val base = w.lowercase()
            if (base.isEmpty()) continue
            val re = Regex("(?<![a-z])" + Regex.escape(base) + "[a-z]{0,4}(?![a-z])")
            if (re.containsMatchIn(low)) out.add(w)
        }
        return out
    }
    // ================= 长篇阅读 =================

    fun genLong(ctx: Context, lv: Int, words: List<String> = emptyList()): LongPaper {
        val six = lv == LV6
        val sys = "你是中国大学英语四六级考试的命题专家。只输出严格 JSON，不要 markdown 代码块，不要任何解释文字。"
        val user = StringBuilder()
        user.append("请原创一套大学英语").append(levelName(lv)).append("考试「长篇阅读 / 段落信息匹配」题（Section B 题型）。\n")
        user.append("硬性要求：\n")
        if (six) {
            user.append("1. 一篇 1300–1500 词的说明文或议论文，话题选六级常见领域（科技伦理、城市治理、教育公平、气候政策、职场变迁、媒体素养等），不要写鸡汤。\n")
            user.append("2. 正文分 15 段，每段开头写大写字母加一个空格（A B C … O），段落长短不齐，每段 2–5 句；至少 6 段含长难句（定语从句、名词性从句、非谓语、插入语、倒装）。\n")
            user.append("3. 词汇以六级大纲词为主，允许 8–12 个超纲词，但必须能从上下文推断。\n")
        } else {
            user.append("1. 一篇 1000–1200 词的说明文，话题选四级常见领域（校园生活、健康习惯、消费观念、职业选择、城市交通、环境与能源等），语言平实不炫技。\n")
            user.append("2. 正文分 15 段，每段开头写大写字母加一个空格（A B C … O），段落长短不齐，每段 2–4 句；句式以四级水平为主，长句不超过 35 词。\n")
            user.append("3. 词汇控制在四级大纲内，不要堆生僻词。\n")
        }
        user.append("4. 再出 10 条 statement（题号 36–45），每条 12–25 词，必须是对原文某一段的改写（同义替换、主被动转换、概括），不能照抄原句。\n")
        user.append("5. 每条只对应唯一一段，但允许不同 statement 落在同一段（真实考试就是这样）。\n")
        user.append("6. 干扰要真：至少 3 条看上去像另一段（有相同的名词或主题），只有读到细节才能判断归属。\n")
        user.append(poolBlock(words, six))
        user.append("7. JSON 结构严格如下，字段名不得改：\n")
        user.append("{\"title\":\"英文标题\",\"paras\":[\"A 第一段正文…\",\"B …\"],\"statements\":[{\"q\":\"statement 英文\",\"a\":\"C\",\"why\":\"中文一句话，点明该段哪句信息对应它\"}]}\n")
        user.append("paras 必须正好 15 项，statements 必须正好 10 项，a 只能是单个大写字母。\n")
        user.append("why 只写解析正文，不要以「解析：」或「中文解析：」开头。")

        val raw = Ai.chat(ctx, sys, user.toString(), if (six) 4000 else 3600, 0.7, 180000)
        val o = try {
            JSONObject(trimJson(raw))
        } catch (e: Exception) {
            throw RuntimeException("长篇阅读内容被截断或格式不完整，重试一次；题量大时建议只生成长篇阅读。原始错误：" + e.message)
        }
        val paras = ArrayList<String>()
        val pa = o.optJSONArray("paras")
        if (pa != null) for (i in 0 until pa.length()) paras.add(pa.optString(i))
        val stmts = ArrayList<Q>()
        val sa = o.optJSONArray("statements")
        if (sa != null) for (i in 0 until sa.length()) {
            val s = sa.optJSONObject(i) ?: continue
            stmts.add(Q(cleanStem(s.optString("q")), emptyList(), s.optString("a").trim().uppercase(), s.optString("why")))
        }
        return LongPaper(o.optString("title"), paras, stmts)
    }

    // ================= 仔细阅读 =================

    /**
     * 仔细阅读拆成两篇分别调用（v3.0.3）：一篇正文 + 5 题 + 选项 + 中文解析，
     * 单篇输出约 1500 token，比两篇塞一次更不容易被长度截断；某一篇失败也只重跑那一篇。
     */
    fun genCare(ctx: Context, lv: Int, words: List<String> = emptyList()): List<Care> {
        val out = ArrayList<Care>()
        out.add(genCareOne(ctx, lv, words, 1, "Passage One"))
        out.add(genCareOne(ctx, lv, words, 2, "Passage Two"))
        return out
    }

    private fun genCareOne(ctx: Context, lv: Int, words: List<String>, nth: Int, label: String): Care {
        val six = lv == LV6
        val sys = "你是中国大学英语四六级考试的命题专家。只输出严格 JSON，不要 markdown 代码块，不要任何解释文字。"
        val user = StringBuilder()
        user.append("请原创一套大学英语").append(levelName(lv)).append("考试「仔细阅读」题（Section C 题型）中的第 ").append(nth).append(" 篇短文。\n")
        user.append("硬性要求：\n")
        user.append("1. 一篇说明文或议论文，题材不能是鸡汤或故事，要像真题：有数据、有观点、有转折。\n")
        if (six) {
            user.append("2. 400–450 词，3–4 段；至少 3 个长难句，词汇以六级大纲为主。\n")
        } else {
            user.append("2. 300–360 词，3 段；句子控制在中长句，词汇以四级大纲为主。\n")
        }
        user.append("4. 配 5 道单项选择题（题号在 46–55 范围内）。题干要问主旨、细节、推断、词义、作者态度中的不同维度，不能全是细节题。\n")
        user.append("5. 每个选项 A–D 长度接近；错误项要设三种迷惑：原文有词但意思相反、偷换范围、无关但合理。正确项必须是原文的同义改写，不能照抄。\n")
        user.append(poolBlock(words, six))
        user.append("6. JSON 结构严格如下，字段名不得改：\n")
        user.append("{\"title\":\"").append(label).append("\",\"body\":\"第一段…\\n\\n第二段…\",\"questions\":[{\"q\":\"题干英文\",\"opts\":[\"A. …\",\"B. …\",\"C. …\",\"D. …\"],\"a\":\"B\",\"why\":\"正确项对应原文哪句，错误项错在哪\"}]}\n")
        user.append("questions 必须正好 5 项，a 只能是 A/B/C/D。body 用 \\n\\n 分段。\n")
        user.append("why 只写解析正文，不要以「解析：」或「中文解析：」开头。")

        val raw = Ai.chat(ctx, sys, user.toString(), if (six) 1900 else 1700, 0.7, 120000)
        val o = try {
            JSONObject(trimJson(raw))
        } catch (e: Exception) {
            throw RuntimeException("第 $nth 篇题目内容被截断或格式不完整，重试一次；题量大时建议分开生成。原始错误：" + e.message)
        }
        val qs = ArrayList<Q>()
        val qa = o.optJSONArray("questions")
        if (qa != null) for (j in 0 until qa.length()) {
            val q = qa.optJSONObject(j) ?: continue
            val opts = ArrayList<String>()
            val oa = q.optJSONArray("opts")
            if (oa != null) for (k in 0 until oa.length()) opts.add(oa.optString(k))
            qs.add(Q(cleanStem(q.optString("q")), opts, q.optString("a").trim().uppercase(), q.optString("why")))
        }
        return Care(o.optString("title").ifBlank { label }, o.optString("body"), qs)
    }

    /** 模型常把题号写进题干（"43. Spending…"），导出时又会再补一次题号，所以先在解析阶段去掉。 */
    fun cleanStem(s: String): String = s.trim().replaceFirst(Regex("^\\d{1,3}[.．、]\\s*"), "")

    /** 模型偶尔会包一层 ```json 或者前后垫一句废话，只取最外层大括号。 */
    private fun trimJson(raw: String): String {
        val s = raw.trim()
        val a = s.indexOf('{')
        val b = s.lastIndexOf('}')
        return if (a >= 0 && b > a) s.substring(a, b + 1) else s
    }
}
