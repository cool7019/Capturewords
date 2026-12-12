package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 语境辨义的答题记录（v3.8）。
 *
 * 和 v3.7 的「题目不落盘」不冲突：题目本身还是一次性的，这里只存**结果**——
 * 练了哪个词、对没对、当时选了什么、正确答案是什么、哪个日期。
 * 两个用处：
 *   1) 做过的词不再重复出题（doneWords）；
 *   2) 记录能翻回去看，错了的词、当时的语境都在。
 *
 * 记录会越攒越多，所以有硬上限 MAX 条（超了丢最旧的），历史页默认只展开最近几天，
 * 也可以按「只留最近 7 / 30 天」清一次，防止列表长到没法看。
 */
object SenseRecord {

    class Rec(
        val word: String,
        val ok: Boolean,
        val picked: String,
        val right: String,
        val ctx: String,
        val time: Long,
        val pool: String
    )

    private const val MAX = 2000
    private const val FILE = "sense_records.json"

    private var ctx: Context? = null
    private val list = ArrayList<Rec>()      // 新的在前

    @Synchronized
    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        load()
    }

    private fun file(): File? = ctx?.let { File(it.filesDir, FILE) }

    private fun load() {
        list.clear()
        val f = file() ?: return
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    Rec(
                        word = o.optString("w"),
                        ok = o.optInt("ok", 0) == 1,
                        picked = o.optString("p"),
                        right = o.optString("r"),
                        ctx = o.optString("c"),
                        time = o.optLong("t"),
                        pool = o.optString("pool", "单词本")
                    )
                )
            }
            trim()
        } catch (e: Exception) {
            LogStore.add("STORE", "答题记录读取失败：" + e.message)
        }
    }

    private fun persist() {
        val f = file() ?: return
        try {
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
                arr.put(o)
            }
            f.writeText(arr.toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            LogStore.add("STORE", "答题记录保存失败：" + e.message)
        }
    }

    private fun trim() {
        while (list.size > MAX) list.removeAt(list.size - 1)
    }

    @Synchronized
    fun add(word: String, ok: Boolean, picked: String, right: String, ctx: String, pool: String) {
        if (word.isBlank()) return
        list.add(0, Rec(word, ok, picked, right, ctx, System.currentTimeMillis(), pool))
        trim()
        persist()
    }

    @Synchronized
    fun all(): List<Rec> = ArrayList(list)

    @Synchronized
    fun size(): Int = list.size

    /** 已经练过的词（小写），出题时用来跳过 */
    @Synchronized
    fun doneWords(): Set<String> {
        val s = HashSet<String>()
        for (r in list) s.add(r.word.lowercase(Locale.getDefault()))
        return s
    }

    @Synchronized
    fun wrongCount(): Int = list.count { !it.ok }

    /** 按天分组（key = yyyy-MM-dd），新的在前 */
    @Synchronized
    fun byDay(): List<Pair<String, List<Rec>>> {
        val map = LinkedHashMap<String, MutableList<Rec>>()
        for (r in list) {
            val k = DayUtil.keyOf(r.time)
            map.getOrPut(k) { ArrayList() }.add(r)
        }
        return map.map { Pair(it.key, it.value.toList()) }
    }

    /** 清掉某天之前的记录，返回删了几条 */
    @Synchronized
    fun clearBefore(timeMs: Long): Int {
        val before = list.size
        list.removeAll { it.time < timeMs }
        trim()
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

    /** 只清某个池（单词本 / 错词本）的练习记录，用于「这批词都练过了，重新来一遍」 */
    @Synchronized
    fun clearPool(pool: String): Int {
        val before = list.size
        list.removeAll { it.pool == pool }
        persist()
        return before - list.size
    }
}