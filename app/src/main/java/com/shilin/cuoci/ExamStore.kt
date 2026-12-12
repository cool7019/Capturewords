package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 阅读套题的本地记录。
 *
 * 为什么整套题都存下来而不是只存 id：试卷正文是 AI 一次性生成的，没有「重新取」的可能，
 * 不存正文就等于用户关掉页面这套题再也找不回来。一套题 15 段 + 2 篇大约 4–6 KB 文本，存 30 套也只有 200 KB。
 */
object ExamStore {

    /** 最多留多少套，超出从最老的删。 */
    private const val MAX = 30

    class Item(
        val id: Long,
        val day: String,
        val level: Int,
        val type: Int,
        val title: String,
        val longTitle: String,
        val longParas: List<String>,
        val longStmts: List<ExamGen.Q>,
        val care: List<ExamGen.Care>,
        /** 本次喂给模型多少错词、结果实际用上多少（0 表示当时库里没有错词）。 */
        val poolSize: Int = 0,
        val usedCount: Int = 0
    ) {
        fun stamp(): String = if (title.isBlank()) "" else title
    }

    private var ctx: Context? = null
    private var loaded = false
    private val data = ArrayList<Item>()

    @Synchronized
    fun init(c: Context) {
        ctx = c.applicationContext
        if (!loaded) {
            load()
            loaded = true
        }
    }

    @Synchronized
    fun all(): List<Item> = ArrayList(data)

    @Synchronized
    fun get(id: Long): Item? = data.firstOrNull { it.id == id }

    @Synchronized
    fun add(item: Item) {
        data.add(0, item)
        while (data.size > MAX) data.removeAt(data.size - 1)
        persist()
    }

    @Synchronized
    fun remove(id: Long) {
        val it = data.firstOrNull { it.id == id } ?: return
        data.remove(it)
        persist()
    }

    @Synchronized
    fun clear() {
        data.clear()
        persist()
    }

    /** 临时数据清理（v3.7）：连本地文件一起删掉（套题不进云存储，删了就是删了）。 */
    @Synchronized
    fun clearAll() {
        val n = data.size
        data.clear()
        try {
            file()?.delete()
        } catch (e: Exception) {
        }
        LogStore.add("STORE", "清理临时数据：套题 " + n + " 套")
    }

    @Synchronized
    fun size(): Int = data.size

    private fun file(): File? = ctx?.let { File(it.filesDir, "exams.json") }

    private fun persist() {
        val f = file() ?: return
        val arr = JSONArray()
        for (it in data) arr.put(toJson(it))
        runCatching { f.writeText(arr.toString()) }
    }

    private fun load() {
        val f = file() ?: return
        if (!f.exists()) return
        runCatching {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                data.add(fromJson(o))
            }
        }
    }

    private fun toJson(it: Item): JSONObject {
        val o = JSONObject()
        o.put("id", it.id)
        o.put("day", it.day)
        o.put("lv", it.level)
        o.put("tp", it.type)
        o.put("t", it.title)
        o.put("lt", it.longTitle)
        val pa = JSONArray()
        for (p in it.longParas) pa.put(p)
        o.put("lp", pa)
        val sa = JSONArray()
        for (s in it.longStmts) sa.put(qJson(s))
        o.put("ls", sa)
        val ca = JSONArray()
        for (c in it.care) {
            val co = JSONObject()
            co.put("t", c.title)
            co.put("b", c.body)
            val qa = JSONArray()
            for (q in c.qs) qa.put(qJson(q))
            co.put("q", qa)
            ca.put(co)
        }
        o.put("cp", ca)
        o.put("pn", it.poolSize)
        o.put("un", it.usedCount)
        return o
    }

    private fun qJson(q: ExamGen.Q): JSONObject {
        val o = JSONObject()
        o.put("q", q.stem)
        val os = JSONArray()
        for (x in q.opts) os.put(x)
        o.put("o", os)
        o.put("a", q.answer)
        o.put("w", q.why)
        return o
    }

    private fun qOf(o: JSONObject): ExamGen.Q {
        val opts = ArrayList<String>()
        val oa = o.optJSONArray("o")
        if (oa != null) for (k in 0 until oa.length()) opts.add(oa.optString(k))
        return ExamGen.Q(o.optString("q"), opts, o.optString("a"), o.optString("w"))
    }

    private fun fromJson(o: JSONObject): Item {
        val lp = ArrayList<String>()
        val lpa = o.optJSONArray("lp")
        if (lpa != null) for (k in 0 until lpa.length()) lp.add(lpa.optString(k))
        val ls = ArrayList<ExamGen.Q>()
        val lsa = o.optJSONArray("ls")
        if (lsa != null) for (k in 0 until lsa.length()) {
            val q = lsa.optJSONObject(k) ?: continue
            ls.add(qOf(q))
        }
        val cp = ArrayList<ExamGen.Care>()
        val cpa = o.optJSONArray("cp")
        if (cpa != null) for (k in 0 until cpa.length()) {
            val c = cpa.optJSONObject(k) ?: continue
            val qs = ArrayList<ExamGen.Q>()
            val qsa = c.optJSONArray("q")
            if (qsa != null) for (j in 0 until qsa.length()) {
                val q = qsa.optJSONObject(j) ?: continue
                qs.add(qOf(q))
            }
            cp.add(ExamGen.Care(c.optString("t"), c.optString("b"), qs))
        }
        return Item(
            o.optLong("id"), o.optString("day"), o.optInt("lv", ExamGen.LV4),
            o.optInt("tp", ExamGen.TYPE_BOTH), o.optString("t"), o.optString("lt"), lp, ls, cp,
            o.optInt("pn", 0), o.optInt("un", 0)
        )
    }
}
