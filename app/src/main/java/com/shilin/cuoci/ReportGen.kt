package com.shilin.cuoci

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 学习周报：把本地已有的错词、复习、时长数据算成一份「事实清单」，
 * 交给 AI 分析成三段（总评 / 最该盯的词 / 下周动作），结果按「天数|生成日」存进 reports.json。
 *
 * 关键点：AI 只负责分析和建议，数字全部由本地算好，避免模型瞎编统计。
 */
object ReportGen {

    private const val SYSTEM =
        "你是一位英语学习教练，擅长根据学生的错词记录给出可执行的复习建议。" +
            "你说话直接、具体，不写鸡汤，不说「加油」「相信你」这类空话。" +
            "只输出纯文本，不用 markdown 符号（不要 **、#、`、表格），不加开场白。"

    private var ctx: Context? = null
    private val data = java.util.LinkedHashMap<String, String>()
    private var loaded = false

    fun init(c: Context) {
        ctx = c.applicationContext
        if (loaded) return
        loaded = true
        WordStore.init(c)
        ReviewStore.init(c)
        UsageStore.init(c)
        try {
            val f = file() ?: return
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                data[k] = o.optString(k, "")
            }
        } catch (e: Exception) {
        }
    }

    /** 已存过的报告：key 是「天数|生成日」，按时间倒序 */
    fun list(c: Context): List<Triple<Int, String, String>> {
        init(c)
        val keys = data.keys.sortedDescending()
        val out = ArrayList<Triple<Int, String, String>>()
        for (k in keys) {
            val parts = k.split("|")
            if (parts.size != 2) continue
            val days = parts[0].toIntOrNull() ?: continue
            out.add(Triple(days, parts[1], data[k] ?: ""))
        }
        return out
    }

    fun cached(c: Context, days: Int): String {
        init(c)
        return data[days.toString() + "|" + WordStore.todayKey()] ?: ""
    }

    /**
     * 生成一份报告。days = 7 或 30。
     * @param level 额外学习目标描述，比如「准备 12 月的四级」
     */
    fun generate(c: Context, days: Int, level: String): String {
        init(c)
        if (!Ai.available(c)) {
            throw RuntimeException("还没配置 AI。设置里选 DeepSeek 或 腾讯混元，填上 Key 再来。")
        }
        val fact = snapshot(days)
        val raw = Ai.chat(c, SYSTEM, prompt(days, fact, level), 1200, 0.6, 150000)
        val clean = raw.replace("**", "").replace("##", "").replace("# ", "").replace("`", "")
            .replace("\r\n", "\n").trim()
        if (clean.length < 30) throw RuntimeException("模型这次没给出有效内容，重试一次试试。")
        data[days.toString() + "|" + WordStore.todayKey()] = clean
        persist()
        return clean
    }

    /** 把本地数据算成一段事实清单，AI 只能基于这些数字说话 */
    fun snapshot(days: Int): String {
        val keys = ArrayList<String>()
        for (i in 0 until days) keys.add(DayUtil.keyOffset(i))

        val rangeStart = keys.last()
        val rangeEnd = keys.first()
        val allStats = WordStore.allStats()
        val inRange = allStats.filter { s -> s.days.any { keys.contains(it) } }
        val records = keys.sumOf { WordStore.countOf(it) }

        val sb = StringBuilder()
        sb.append("统计区间：").append(rangeStart).append(" 至 ").append(rangeEnd)
            .append("，共 ").append(days).append(" 天\n")
        sb.append("错词记录总数：").append(records).append(" 条，涉及 ").append(inRange.size)
            .append(" 个不同单词")
        if (days > 0) sb.append("，日均 ").append(String.format("%.1f", records.toDouble() / days)).append(" 条")
        sb.append("\n")

        // 每天分布：找出最忙的一天和最闲的一天
        val daily = ArrayList<Pair<String, Int>>()
        for (i in days - 1 downTo 0) {
            val k = DayUtil.keyOffset(i)
            daily.add(Pair(DayUtil.shortLabel(k), WordStore.countOf(k)))
        }
        val busy = daily.maxByOrNull { it.second }
        val zero = daily.count { it.second == 0 }
        sb.append("每天记录数：").append(daily.joinToString("、") { it.first + " " + it.second + " 个" }).append("\n")
        if (busy != null && busy.second > 0) {
            sb.append("最集中的一天：").append(busy.first).append("（").append(busy.second).append(" 个）；")
        }
        sb.append("没有记录的天数：").append(zero).append(" 天\n")

        // 反复错的词，这是复盘的重点
        val repeat = inRange.filter { it.count >= 2 }.sortedByDescending { it.count }.take(8)
        if (repeat.isEmpty()) {
            sb.append("反复错的词：没有（每个词都只出现一次，说明问题比较分散）\n")
        } else {
            sb.append("反复错的词（出现 ≥2 次）：")
            sb.append(repeat.joinToString("、") { it.word + " " + it.count + " 次" }).append("\n")
        }

        // 最近 7 天新出现的词，说明在往哪些方向扩展
        val fresh = inRange.filter { s -> s.days.size == 1 }.map { it.word }.take(12)
        if (fresh.isNotEmpty()) {
            sb.append("只出现过一次的词（不牢）：").append(fresh.joinToString("、")).append("\n")
        }

        // 复习侧
        val mastered = ReviewStore.masteredCount()
        val due = ReviewStore.dueCount(allStats)
        val learned = allStats.size
        sb.append("复习状态：累计 ").append(learned).append(" 个词进库，已掌握 ").append(mastered)
            .append(" 个，还剩 ").append(learned - mastered).append(" 个在复习中；今天到期该复习的有 ")
            .append(due).append(" 个\n")

        // 时长
        var ms = 0L
        for (k in keys) ms += UsageStore.dayMs(k)
        sb.append("投入时间：").append(UsageStore.format(ms)).append("，日均 ")
            .append(UsageStore.format(ms / days)).append("\n")

        // 释义完整度
        val missing = WordStore.missingMeaning().size
        sb.append("释义缺失：").append(missing).append(" 条")
        return sb.toString()
    }

    private fun prompt(days: Int, fact: String, level: String): String {
        val span = if (days <= 7) "这一周" else "这一个月"
        val extra = if (level.isNotBlank()) "学生的目标：" + level + "。" else ""
        return extra + "下面是学生" + span + "的错词统计，数据由 App 本地算出，请只基于这些数字分析，不要编造数字。\n\n" +
            fact + "\n\n" +
            "请写出" + span + "的学习复盘，分三段，每段以「▍」开头：\n\n" +
            "▍总评\n" +
            "（2-3 句：这" + span + "的记忆负担怎么样、节奏是稳还是忽高忽低、最大的问题是什么。要引用上面的具体数字）\n\n" +
            "▍最该盯的词\n" +
            "（挑 3-5 个词，优先挑反复错的。每个词一行，格式：单词 —— 为什么该盯它（结合它错了几次）；" +
            "如果反复错的词不足 3 个，就从「只出现过一次的词」里补，并说明它们为什么容易忘）\n\n" +
            "▍下周怎么做\n" +
            "（3 条具体动作，要能当天执行：今天先复习哪几个词、每天新词上限定多少条、哪天做一次集中回顾。不要写「多背单词」这种空话）\n\n" +
            "总字数 450 字以内。"
    }

    private fun file(): File? = ctx?.let { File(it.filesDir, "reports.json") }

    /** 临时数据清理（v3.7）：清内存 + 删本地文件。 */
    fun clearAll() {
        val n = data.size
        data.clear()
        try {
            file()?.delete()
        } catch (e: Exception) {
        }
        LogStore.add("STORE", "清理临时数据：学习周报 " + n + " 份")
    }

    fun size(): Int = data.size

    private fun persist() {
        try {
            val f = file() ?: return
            val o = JSONObject()
            for ((k, v) in data) o.put(k, v)
            f.writeText(o.toString())
        } catch (e: Exception) {
        }
    }
}
