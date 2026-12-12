package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 按「天 + 难度档」缓存生成好的短文，避免每次点生成都重新调用 API。
 * 同一天可以同时存在普通 / 四级 / 六级三份短文，互不覆盖。
 * v3.3 起：本地 essays.json 为第一落点，异步同步到自建云存储。
 */
object EssayStore {

    class Entry(
        val words: List<String>,
        val parts: List<EssayGenerator.Part>,
        val level: Int = EssayGenerator.LEVEL_NORMAL
    )

    private var ctx: Context? = null
    private var loaded = false
    private val data = LinkedHashMap<String, Entry>()

    @Synchronized
    fun init(c: Context) {
        ctx = c.applicationContext
        CloudStore.init(c)
        if (!loaded) {
            load()
            loaded = true
        }
        CloudStore.register(CloudStore.F_ESSAYS) { bytes ->
            try {
                mergeData(JSONObject(String(bytes, Charsets.UTF_8)))
            } catch (e: Exception) {
                0
            }
        }
    }

    @Synchronized
    fun get(day: String, level: Int): Entry? = data[key(day, level)]

    @Synchronized
    fun has(day: String, level: Int): Boolean = data.containsKey(key(day, level))

    /** 这一天已经生成过哪些档位的短文（按普通/四级/六级顺序）。 */
    @Synchronized
    fun levelsOf(day: String): List<Int> {
        val out = ArrayList<Int>()
        for (lv in EssayGenerator.LEVELS) {
            if (data.containsKey(key(day, lv))) out.add(lv)
        }
        return out
    }

    @Synchronized
    fun save(day: String, level: Int, words: List<String>, parts: List<EssayGenerator.Part>) {
        data[key(day, level)] = Entry(words, parts, level)
        persist()
    }

    /** 删掉这一天的全部档位短文。 */
    @Synchronized
    fun removeDay(day: String) {
        var changed = false
        for (lv in EssayGenerator.LEVELS) {
            if (data.remove(key(day, lv)) != null) changed = true
        }
        if (changed) persist()
    }

    /** 临时数据清理（v3.7）：清内存 + 删本地文件，云端保留。 */
    @Synchronized
    fun clearAll() {
        val n = data.size
        data.clear()
        try {
            file()?.delete()
        } catch (e: Exception) {
        }
        ctx?.let { CloudStore.markCleared(it, CloudStore.F_ESSAYS) }
        LogStore.add("STORE", "清理临时数据：短文 " + n + " 篇")
    }

    @Synchronized
    fun size(): Int = data.size

    private fun key(day: String, level: Int): String = day + "|" + level

    private fun file(): File? = ctx?.let { File(it.filesDir, "essays.json") }

    // ===== 备份 / 合并 =====

    @Synchronized
    fun exportData(): JSONObject {
        val root = JSONObject()
        for ((k, e) in data) {
            val o = JSONObject()
            o.put("words", JSONArray(e.words))
            o.put("lv", e.level)
            o.put("day", k.substringBefore("|"))
            val arr = JSONArray()
            for (p in e.parts) {
                val po = JSONObject()
                po.put("w", JSONArray(p.words))
                po.put("en", p.english)
                po.put("zh", p.chinese)
                po.put("m", JSONArray(p.missing))
                arr.put(po)
            }
            o.put("parts", arr)
            root.put(k, o)
        }
        return root
    }

    /** 只补本机没有的「天+档」，不覆盖已有短文。返回新增条数。 */
    @Synchronized
    fun mergeData(other: JSONObject): Int {
        var added = 0
        for (k in other.keys()) {
            if (data.containsKey(k)) continue
            val o = other.optJSONObject(k) ?: continue
            val day = o.optString("day", k.substringBefore("|"))
            val level = o.optInt("lv", if (k.contains("|")) k.substringAfter("|").toIntOrNull() ?: 0 else 0)
            val words = ArrayList<String>()
            val wArr = o.optJSONArray("words")
            if (wArr != null) for (i in 0 until wArr.length()) words.add(wArr.getString(i))

            val parts = ArrayList<EssayGenerator.Part>()
            val arr = o.optJSONArray("parts")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    parts.add(
                        EssayGenerator.Part(
                            jsonList(p.getJSONArray("w")),
                            p.optString("en", ""),
                            p.optString("zh", ""),
                            jsonList(p.optJSONArray("m") ?: JSONArray()),
                            level
                        )
                    )
                }
            }
            if (parts.isEmpty()) continue
            data[key(day, level)] = Entry(words, parts, level)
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
            for (k in root.keys()) {
                val o = root.getJSONObject(k)
                // 旧格式（v1.4 及以前）：key 只有日期，一律归到「普通」档
                val level = o.optInt("lv", if (k.contains("|")) k.substringAfter("|").toIntOrNull() ?: 0 else 0)
                val day = o.optString("day", k.substringBefore("|"))
                val words = jsonList(o.getJSONArray("words"))
                val parts = ArrayList<EssayGenerator.Part>()
                val arr = o.getJSONArray("parts")
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    parts.add(
                        EssayGenerator.Part(
                            jsonList(p.getJSONArray("w")),
                            p.optString("en", ""),
                            p.optString("zh", ""),
                            jsonList(p.optJSONArray("m") ?: JSONArray()),
                            level
                        )
                    )
                }
                data[key(day, level)] = Entry(words, parts, level)
            }
        } catch (e: Exception) {
            LogStore.add("STORE", "短文缓存读取失败：" + e.message)
        }
    }

    private fun persist() {
        val f = file() ?: return
        try {
            val root = JSONObject()
            for ((k, e) in data) {
                val o = JSONObject()
                o.put("words", JSONArray(e.words))
                o.put("lv", e.level)
                o.put("day", k.substringBefore("|"))
                val arr = JSONArray()
                for (p in e.parts) {
                    val po = JSONObject()
                    po.put("w", JSONArray(p.words))
                    po.put("en", p.english)
                    po.put("zh", p.chinese)
                    po.put("m", JSONArray(p.missing))
                    arr.put(po)
                }
                o.put("parts", arr)
                root.put(k, o)
            }
            f.writeText(root.toString(), Charsets.UTF_8)
            ctx?.let { CloudStore.onLocalChange(it, CloudStore.F_ESSAYS) }
        } catch (e: Exception) {
            LogStore.add("STORE", "短文缓存保存失败：" + e.message)
        }
    }

    private fun jsonList(a: JSONArray): List<String> {
        val out = ArrayList<String>(a.length())
        for (i in 0 until a.length()) out.add(a.getString(i))
        return out
    }
}
