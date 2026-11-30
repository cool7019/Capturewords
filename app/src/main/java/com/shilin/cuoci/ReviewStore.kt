package com.shilin.cuoci

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 复习进度：Leitner 盒子（按答对次数拉长间隔）+ 手动「已掌握」标记。
 *
 * 单独存成 review.json，不去碰 records.json，
 * 这样升级覆盖安装时，老错词记录完全不受影响。
 */
object ReviewStore {

    /** 盒子 0..5 对应的间隔（天）。0 号盒 = 当天就要再来。 */
    private val INTERVALS = longArrayOf(0, 1, 3, 7, 15, 30)
    const val MASTER_STAGE = 5

    const val Q_FAIL = 0    // 不认识
    const val Q_FUZZY = 1   // 模糊
    const val Q_KNOW = 2    // 认识

    private const val DAY_MS = 24L * 60 * 60 * 1000

    class State(
        val word: String,
        val stage: Int = 0,
        val due: Long = 0,
        val mastered: Boolean = false,
        val masteredDay: String = "",
        val passes: Int = 0,
        val fails: Int = 0,
        val last: Long = 0
    )

    private var ctx: Context? = null
    private var loaded = false
    private val data = LinkedHashMap<String, State>()

    @Synchronized
    fun init(c: Context) {
        ctx = c.applicationContext
        if (!loaded) {
            load()
            loaded = true
        }
    }

    private fun k(w: String): String = w.trim().lowercase(Locale.getDefault())

    @Synchronized
    fun state(word: String): State = data[k(word)] ?: State(word)

    @Synchronized
    fun isMastered(word: String): Boolean = data[k(word)]?.mastered == true

    @Synchronized
    fun masteredCount(): Int = data.values.count { it.mastered }

    /**
     * 记一次复习结果。
     * 答错 → 掉回 0 号盒（而且原先的「已掌握」会被撤销）；
     * 模糊 → 至少停在 1 号盒；
     * 认识 → 进一盒，到 5 号盒自动标为已掌握。
     */
    @Synchronized
    fun record(word: String, q: Int) {
        if (word.isBlank()) return
        val key = k(word)
        val old = data[key] ?: State(word.trim())
        val now = System.currentTimeMillis()

        var stage = old.stage
        var mastered = old.mastered
        var masteredDay = old.masteredDay
        val passes = old.passes + if (q == Q_KNOW) 1 else 0
        val fails = old.fails + if (q == Q_FAIL) 1 else 0

        when (q) {
            Q_FAIL -> {
                stage = 0
                mastered = false
                masteredDay = ""
            }
            Q_FUZZY -> if (stage < 1) stage = 1
            else -> {
                stage = (stage + 1).coerceAtMost(MASTER_STAGE)
                if (!mastered && stage >= MASTER_STAGE) {
                    mastered = true
                    masteredDay = WordStore.todayKey()
                }
            }
        }

        val days = if (q == Q_FAIL) 0L else INTERVALS[stage]
        data[key] = State(
            old.word,
            stage,
            now + days * DAY_MS,
            mastered,
            masteredDay,
            passes,
            fails,
            now
        )
        persist()
    }

    /** 手动标「已掌握」/ 取消。 */
    @Synchronized
    fun setMastered(word: String, on: Boolean) {
        val key = k(word)
        val old = data[key] ?: State(word.trim())
        data[key] = if (on) {
            State(old.word, MASTER_STAGE, System.currentTimeMillis() + 30 * DAY_MS, true,
                WordStore.todayKey(), old.passes, old.fails, System.currentTimeMillis())
        } else {
            State(old.word, 0, System.currentTimeMillis(), false, "", old.passes, old.fails,
                System.currentTimeMillis())
        }
        persist()
    }

    /**
     * 该复习的词：没标已掌握、且到期（从没复习过的也算到期，所以新错词一进来就在队列里）。
     * 按到期时间排序（越早到期越靠前）。
     */
    @Synchronized
    fun dueWords(stats: List<WordStore.Stat>): List<WordStore.Stat> {
        val now = System.currentTimeMillis()
        val out = stats.filter {
            val s = data[k(it.word)]
            s == null || (!s.mastered && s.due <= now)
        }
        return out.sortedBy { data[k(it.word)]?.due ?: 0L }
    }

    @Synchronized
    fun dueCount(stats: List<WordStore.Stat>): Int = dueWords(stats).size

    /**
     * 掌握度曲线：近 n 天「累计已掌握 ÷ 累计去重词数」的百分比。
     * 只有标过「已掌握」的词才会让曲线抬起来，所以刚用是 0%，会随复习慢慢往上走。
     */
    @Synchronized
    fun masteryCurve(n: Int): List<Pair<String, Long>> {
        val uniq = WordStore.cumulativeUnique(n)
        val out = ArrayList<Pair<String, Long>>(n)
        for (i in 0 until n) {
            val key = DayUtil.keyOffset(n - 1 - i)
            val m = data.values.count {
                it.mastered && it.masteredDay.isNotEmpty() && it.masteredDay <= key
            }
            val total = uniq.getOrNull(i)?.second ?: 0L
            val pct = if (total <= 0L) 0L else (m * 100L / total).coerceIn(0L, 100L)
            out.add(Pair(uniq.getOrNull(i)?.first ?: "", pct))
        }
        return out
    }

    // ===== 持久化 / 备份 =====

    private fun file(): File? = ctx?.let { File(it.filesDir, "review.json") }

    @Synchronized
    fun exportData(): JSONObject {
        val root = JSONObject()
        for ((key, s) in data) {
            val o = JSONObject()
            o.put("st", s.stage)
            o.put("due", s.due)
            o.put("ms", s.mastered)
            o.put("md", s.masteredDay)
            o.put("p", s.passes)
            o.put("f", s.fails)
            o.put("l", s.last)
            root.put(key, o)
        }
        return root
    }

    /** 只补本机没有的词，不覆盖已有进度。 */
    @Synchronized
    fun mergeData(other: JSONObject): Int {
        var added = 0
        for (key in other.keys()) {
            if (data.containsKey(key)) continue
            val o = other.optJSONObject(key) ?: continue
            data[key] = State(
                key, o.optInt("st", 0), o.optLong("due", 0),
                o.optBoolean("ms", false), o.optString("md", ""),
                o.optInt("p", 0), o.optInt("f", 0), o.optLong("l", 0)
            )
            added++
        }
        if (added > 0) persist()
        return added
    }

    private fun load() {
        val f = file() ?: return
        if (!f.exists()) return
        try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            for (key in root.keys()) {
                val o = root.getJSONObject(key)
                data[key] = State(
                    key, o.optInt("st", 0), o.optLong("due", 0),
                    o.optBoolean("ms", false), o.optString("md", ""),
                    o.optInt("p", 0), o.optInt("f", 0), o.optLong("l", 0)
                )
            }
        } catch (e: Exception) {
            LogStore.add("STORE", "复习进度读取失败：" + e.message)
        }
    }

    private fun persist() {
        val f = file() ?: return
        try {
            f.writeText(exportData().toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            LogStore.add("STORE", "复习进度保存失败：" + e.message)
        }
    }
}
