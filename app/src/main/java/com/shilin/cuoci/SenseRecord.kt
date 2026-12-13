package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 语境辨义的答题记录（v3.17 重构）。
 *
 * 和 v3.8 的区别：
 *   1) 题目快照随结果一起落盘：语境、中文、正确释义、干扰项、为什么选它都存，
 *      退出 App 再进来也不丢，历史页能翻回当时完整的题目；
 *   2) 分两轮：round=1 首轮把池里每个词过一遍；首轮全答完后，round=2 只把首轮
 *      答错的词捞出来，由 AI 重新出一套不一样的题；
 *   3) 不再自动淘汰（去掉 v3.8 的 2000 条硬上限），题目记录只由用户在历史页手动清；
 *      词级对错次数单独存一份（stats），清题目记录时保留，不跟着一起丢。
 *
 * 文件格式：新版是对象 {"records":[...], "stats":{word:{r,w}}}；
 * 旧版裸 JSONArray 也能读出来，stats 从空开始。
 */
object SenseRecord {

    /** 一条练习记录 = 当时完整题目快照 + 作答结果。 */
    class Rec(
        val word: String,
        val ok: Boolean,
        val picked: String,
        val right: String,
        val ctx: String,
        val time: Long,
        val pool: String,
        val round: Int = 1,
        val sense: String = "",
        val others: List<String> = emptyList(),
        val zh: String = "",
        val why: String = ""
    )

    /** 词级累计战绩（独立于题目记录，手动清理不删）。 */
    class Stat(var right: Int, var wrong: Int)

    private const val FILE = "sense_records.json"

    private var ctx: Context? = null
    private val list = ArrayList<Rec>()      // 新的在前
    private val stats = HashMap<String, Stat>()

    @Synchronized
    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        load()
    }

    private fun file(): File? = ctx?.let { File(it.filesDir, FILE) }

    private fun key(word: String): String = word.trim().lowercase(Locale.getDefault())

    private fun load() {
        list.clear()
        stats.clear()
        val f = file() ?: return
        if (!f.exists()) return
        try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            // 新版对象结构
            val arr = root.optJSONArray("records") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(decode(o))
            }
            val st = root.optJSONObject("stats")
            if (st != null) {
                val it = st.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val so = st.optJSONObject(k) ?: continue
                    stats[k] = Stat(so.optInt("r", 0), so.optInt("w", 0))
                }
            }
        } catch (e: Exception) {
            // 旧版裸 JSONArray，或者文件损坏：容错重读一次数组
            try {
                val arr = JSONArray(f.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    list.add(decode(o))
                }
            } catch (e2: Exception) {
                LogStore.add("STORE", "答题记录读取失败：" + e2.message)
            }
        }
    }

    private fun decode(o: JSONObject): Rec {
        val others = JSONArray()
        o.optJSONArray("others")?.let {
            for (i in 0 until it.length()) others.put(it.optString(i))
        }
        return Rec(
            word = o.optString("w"),
            ok = o.optInt("ok", 0) == 1,
            picked = o.optString("p"),
            right = o.optString("r"),
            ctx = o.optString("c"),
            time = o.optLong("t"),
            pool = o.optString("pool", "单词本"),
            round = o.optInt("round", 1),
            sense = o.optString("sense"),
            others = (0 until others.length()).map { others.optString(it) },
            zh = o.optString("zh"),
            why = o.optString("why")
        )
    }

    private fun persist() {
        val f = file() ?: return
        try {
            val root = JSONObject()
            val arr = JSONArray()
            for (r in list) {
                val o = JSONObject()
                o.put("w", r.word)
                o.put("ok", if (r.ok) 1 else 0)
                o.put("p", r.picked)
                o.put("r", r.right)
                o.put("c", r.ctx)
                o.put("t", r.time)
                o.put("pool", r.pool)
                o.put("round", r.round)
                o.put("sense", r.sense)
                val others = JSONArray()
                r.others.forEach { others.put(it) }
                o.put("others", others)
                o.put("zh", r.zh)
                o.put("why", r.why)
                arr.put(o)
            }
            root.put("records", arr)
            val st = JSONObject()
            for ((k, s) in stats) {
                val so = JSONObject()
                so.put("r", s.right)
                so.put("w", s.wrong)
                st.put(k, so)
            }
            root.put("stats", st)
            f.writeText(root.toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            LogStore.add("STORE", "答题记录保存失败：" + e.message)
        }
    }

    /**
     * 写入一条作答记录。同词同池同轮只保留最新一条（重复答同一轮时覆盖旧记录）。
     * 同时累计词级对错次数。
     */
    @Synchronized
    fun add(
        word: String,
        ok: Boolean,
        picked: String,
        right: String,
        ctx: String,
        pool: String,
        round: Int,
        sense: String,
        others: List<String>,
        zh: String,
        why: String
    ) {
        if (word.isBlank()) return
        val k = key(word)
        list.removeAll { it.word.lowercase(Locale.getDefault()) == k && it.pool == pool && it.round == round }
        list.add(
            0, Rec(
                word = word.trim(),
                ok = ok,
                picked = picked,
                right = right,
                ctx = ctx,
                time = System.currentTimeMillis(),
                pool = pool,
                round = round,
                sense = sense,
                others = others,
                zh = zh,
                why = why
            )
        )
        val s = stats.getOrPut(k) { Stat(0, 0) }
        if (ok) s.right++ else s.wrong++
        persist()
    }

    @Synchronized
    fun all(): List<Rec> = ArrayList(list)

    @Synchronized
    fun size(): Int = list.size

    // ---------- 两轮出题调度 ----------

    /** 首轮已答过的词（小写），出题时跳过。 */
    @Synchronized
    fun round1Done(): Set<String> {
        val s = HashSet<String>()
        for (r in list) if (r.round == 1) s.add(key(r.word))
        return s
    }

    /** 兼容旧调用：任意轮次练过的词。 */
    @Synchronized
    fun doneWords(): Set<String> {
        val s = HashSet<String>()
        for (r in list) s.add(key(r.word))
        return s
    }

    /**
     * 指定池、指定轮次里【已作答】的词 → 对错结果（小写 key）。
     * 用于恢复在途批次时对账：批次标记还没答、但记录里已经写过的，补标为已答。
     */
    @Synchronized
    fun answeredWords(pool: String, round: Int): Map<String, Boolean> {
        val m = HashMap<String, Boolean>()
        for (r in list) if (r.pool == pool && r.round == round) m[key(r.word)] = r.ok
        return m
    }

    /** 该词是否已有第二轮记录。 */
    @Synchronized
    fun hasRound2(word: String): Boolean {
        val k = key(word)
        return list.any { it.round == 2 && key(it.word) == k }
    }

    /**
     * 第二轮待练：首轮在指定池答错、且还没做过第二轮的词。
     * 只在传入的源词表里挑，并且按池过滤（避免把别的池的错题捞进来）。
     */
    @Synchronized
    fun round2Pending(source: List<String>, pool: String): List<String> {
        val wrong1 = HashSet<String>()
        for (r in list) if (r.round == 1 && !r.ok && r.pool == pool) wrong1.add(key(r.word))
        val out = ArrayList<String>()
        for (w in source) {
            val k = key(w)
            if (wrong1.contains(k) && !hasRound2(w)) out.add(w)
        }
        return out
    }

    /** 该词最近一次练到第几轮。 */
    @Synchronized
    fun lastRound(word: String): Int {
        val k = key(word)
        var r = 0
        for (x in list) if (key(x.word) == k) r = maxOf(r, x.round)
        return r
    }

    // ---------- 词级累计战绩（清理题目记录后保留） ----------

    @Synchronized
    fun lifetimeRight(): Int = stats.values.sumOf { it.right }

    @Synchronized
    fun lifetimeWrong(): Int = stats.values.sumOf { it.wrong }

    @Synchronized
    fun statOf(word: String): Stat = stats[key(word)] ?: Stat(0, 0)

    @Synchronized
    fun wrongCount(): Int = list.count { !it.ok }

    // ---------- 按天分组（key = yyyy-MM-dd），新的在前 ----------

    @Synchronized
    fun byDay(): List<Pair<String, List<Rec>>> {
        val map = LinkedHashMap<String, MutableList<Rec>>()
        for (r in list) {
            val k = DayUtil.keyOf(r.time)
            map.getOrPut(k) { ArrayList() }.add(r)
        }
        return map.map { Pair(it.key, it.value.toList()) }
    }

    // ---------- 手动清理（stats 一律保留） ----------

    /** 清掉某天之前的题目记录，返回删了几条；词级对错次数不动。 */
    @Synchronized
    fun clearBefore(timeMs: Long): Int {
        val before = list.size
        list.removeAll { it.time < timeMs }
        persist()
        return before - list.size
    }

    @Synchronized
    fun clearAll(): Int {
        val n = list.size
        list.clear()
        persist()
        return n
    }

    /** 只清某个池（单词本 / 错词本）的练习记录，用于「这批词都练过了，重新来一遍」。 */
    @Synchronized
    fun clearPool(pool: String): Int {
        val before = list.size
        list.removeAll { it.pool == pool }
        persist()
        return before - list.size
    }

    /** 测试专用：清空内存态（不落盘），保证用例之间互不污染。 */
    @Synchronized
    fun resetForTest() {
        list.clear()
        stats.clear()
    }
}
