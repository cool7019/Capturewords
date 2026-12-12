package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 高频错词例句库：按「难度档 + 单词」各存一条（普通 / 四级 / 六级互相独立），
 * 生成过的永远复用，避免每次点生成都重新花钱。
 * v3.3 起：本地 sentences.json 仍是第一落点（离线可用），同时异步同步到自建云存储。
 */
object SentenceStore {

    class Entry(
        val word: String,
        val english: String,
        val chinese: String,
        val level: Int,
        /** 生成时间（毫秒）；旧数据没有就记 0。 */
        val time: Long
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
        // 让云端下载回来的内容并进内存（只补新条目，不覆盖本地）
        CloudStore.register(CloudStore.F_SENTENCES) { bytes ->
            try {
                mergeData(JSONArray(String(bytes, Charsets.UTF_8)))
            } catch (e: Exception) {
                0
            }
        }
    }

    @Synchronized
    fun get(word: String, level: Int): Entry? = data[key(word, level)]

    @Synchronized
    fun has(word: String, level: Int): Boolean = data.containsKey(key(word, level))

    @Synchronized
    fun put(word: String, level: Int, english: String, chinese: String) {
        if (word.isBlank() || english.isBlank()) return
        data[key(word, level)] = Entry(word.trim(), english, chinese, level, System.currentTimeMillis())
        persist()
    }

    @Synchronized
    fun putAll(items: List<SentenceGenerator.Item>) {
        if (items.isEmpty()) return
        val now = System.currentTimeMillis()
        for (it in items) {
            if (it.word.isBlank() || it.english.isBlank()) continue
            data[key(it.word, it.level)] = Entry(it.word.trim(), it.english, it.chinese, it.level, now)
        }
        persist()
    }

    @Synchronized
    fun remove(word: String, level: Int) {
        if (data.remove(key(word, level)) != null) persist()
    }

    /** 某个难度档已生成多少条。 */
    @Synchronized
    fun count(level: Int): Int {
        var n = 0
        for (e in data.values) if (e.level == level) n++
        return n
    }

    /** 所有已生成的句子（导出三档合集时用）。 */
    @Synchronized
    fun allEntries(): List<Entry> = data.values.toList()

    /** 生成记录：按生成时间从新到旧。 */
    @Synchronized
    fun history(): List<Entry> = data.values.sortedByDescending { it.time }

    @Synchronized
    fun size(): Int = data.size

    /**
     * 临时数据清理（v3.7）：清内存 + 删本地文件。
     * 云端那份**不动**——以后需要时还能在「清理临时数据」页点「从云端拉回」取回来，
     * 所以这里同时把脏标记清掉，避免下次启动把空的 sentences.json 推上去覆盖云端的完整数据。
     */
    @Synchronized
    fun clearAll() {
        val n = data.size
        data.clear()
        try {
            file()?.delete()
        } catch (e: Exception) {
        }
        ctx?.let { CloudStore.markCleared(it, CloudStore.F_SENTENCES) }
        LogStore.add("STORE", "清理临时数据：例句库 " + n + " 条")
    }

    private fun key(word: String, level: Int): String =
        level.toString() + "|" + word.trim().lowercase()

    private fun file(): File? = ctx?.let { File(it.filesDir, "sentences.json") }

    // ===== 备份 / 合并 =====

    @Synchronized
    fun exportData(): JSONArray {
        val arr = JSONArray()
        for ((_, e) in data) {
            arr.put(
                JSONObject()
                    .put("w", e.word)
                    .put("lv", e.level)
                    .put("en", e.english)
                    .put("zh", e.chinese)
                    .put("t", e.time)
            )
        }
        return arr
    }

    /** 补齐本机没有的条目，不覆盖已有句子。 */
    @Synchronized
    fun mergeData(other: JSONArray): Int {
        var added = 0
        for (i in 0 until other.length()) {
            val o = other.optJSONObject(i) ?: continue
            val w = o.optString("w", "")
            val lv = o.optInt("lv", SentenceGenerator.LEVEL_NORMAL)
            val en = o.optString("en", "")
            if (w.isEmpty() || en.isEmpty()) continue
            val k = key(w, lv)
            if (data.containsKey(k)) continue
            data[k] = Entry(w.trim(), en, o.optString("zh", ""), lv, o.optLong("t", 0L))
            added++
        }
        if (added > 0) persist()
        return added
    }

    private fun load() {
        val f = file() ?: return
        if (!f.exists()) return
        try {
            val text = f.readText(Charsets.UTF_8).trim()
            if (text.startsWith("[")) {
                // 新格式：数组
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val w = o.optString("w", "")
                    val en = o.optString("en", "")
                    if (w.isEmpty() || en.isEmpty()) continue
                    val lv = o.optInt("lv", SentenceGenerator.LEVEL_NORMAL)
                    data[key(w, lv)] = Entry(w.trim(), en, o.optString("zh", ""), lv, o.optLong("t", 0L))
                }
            } else if (text.startsWith("{")) {
                // 旧格式（v1.1）：单词 → 句子，统一算「普通」档
                val root = JSONObject(text)
                for (w in root.keys()) {
                    val o = root.optJSONObject(w) ?: continue
                    val en = o.optString("en", "")
                    if (en.isEmpty()) continue
                    data[key(w, SentenceGenerator.LEVEL_NORMAL)] =
                        Entry(w.trim(), en, o.optString("zh", ""), SentenceGenerator.LEVEL_NORMAL, 0L)
                }
            }
        } catch (e: Exception) {
            LogStore.add("STORE", "例句库读取失败：" + e.message)
        }
    }

    private fun persist() {
        val f = file() ?: return
        try {
            val arr = JSONArray()
            for ((_, e) in data) {
                arr.put(
                    JSONObject()
                        .put("w", e.word)
                        .put("lv", e.level)
                        .put("en", e.english)
                        .put("zh", e.chinese)
                        .put("t", e.time)
                )
            }
            f.writeText(arr.toString(), Charsets.UTF_8)
            // 本地已落地，再异步往云端推一份；失败只留脏标记，下次启动重试
            ctx?.let { CloudStore.onLocalChange(it, CloudStore.F_SENTENCES) }
        } catch (e: Exception) {
            LogStore.add("STORE", "例句库保存失败：" + e.message)
        }
    }
}
