package com.shilin.cuoci

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 错词存储：按天分组，存成 JSON 文件（应用私有目录），不依赖数据库。
 */
object WordStore {

    /** 新增错词时发出的广播 action */
    const val ACTION_WORD_ADDED = "com.shilin.cuoci.WORD_ADDED"

    data class Rec(
        val word: String,
        val reason: String,
        val time: Long,
        val phonetic: String = "",
        val meaning: String = ""
    )

    private var ctx: Context? = null
    private var loaded = false
    private val data = LinkedHashMap<String, MutableList<Rec>>()
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    @Synchronized
    fun init(c: Context) {
        ctx = c.applicationContext
        if (!loaded) {
            load()
            loaded = true
        }
    }

    @Synchronized
    fun add(word: String, reason: String, phonetic: String = "", meaning: String = "") {
        val w = word.trim()
        if (w.isEmpty()) return
        val day = todayKey()
        val list = data.getOrPut(day) { ArrayList() }
        // 同一天同一个词只记一次；若之前没存到音标/释义，这里补上
        for (i in list.indices) {
            val r = list[i]
            if (r.word.equals(w, ignoreCase = true)) {
                if ((r.phonetic.isEmpty() && phonetic.isNotEmpty()) ||
                    (r.meaning.isEmpty() && meaning.isNotEmpty())
                ) {
                    list[i] = Rec(
                        r.word, r.reason, r.time,
                        if (r.phonetic.isEmpty()) phonetic else r.phonetic,
                        if (r.meaning.isEmpty()) meaning else r.meaning
                    )
                    save()
                }
                return
            }
        }
        list.add(Rec(w, reason, System.currentTimeMillis(), phonetic, meaning))
        save()
        LogStore.add("REC", "记录错词 " + w + "（" + reason + "）")
        sendWordBroadcast(w, reason, phonetic, meaning)
    }

    /** 发出广播，供 Tasker / MacroDroid 等自动化工具或其他 App 监听。 */
    private fun sendWordBroadcast(word: String, reason: String, phonetic: String, meaning: String) {
        val c = ctx ?: return
        try {
            val i = Intent(ACTION_WORD_ADDED)
            i.putExtra("word", word)
            i.putExtra("reason", reason)
            i.putExtra("phonetic", phonetic)
            i.putExtra("meaning", meaning)
            i.putExtra("day", todayKey())
            i.putExtra("message", "错词" + word + "加入错词库")
            i.setPackage(null)
            c.sendBroadcast(i)
        } catch (e: Exception) {
            LogStore.add("REC", "广播发送失败：" + e.message)
        }
    }

    /**
     * 原地补全音标 / 释义（v3.23，单词本页用）。
     * 只填空着的字段，不新增记录、不改加入时间与来源，所以按天分组的口径和备份结构都不变。
     * 返回是否真的改到了东西。
     */
    @Synchronized
    fun updateMeta(word: String, phonetic: String, meaning: String): Boolean {
        val w = word.trim()
        if (w.isEmpty()) return false
        var changed = false
        for ((_, list) in data) {
            for (i in list.indices) {
                val r = list[i]
                if (!r.word.equals(w, ignoreCase = true)) continue
                val newPh = if (r.phonetic.isBlank()) phonetic.trim() else r.phonetic
                val newMe = if (r.meaning.isBlank()) meaning.trim() else r.meaning
                if (newPh != r.phonetic || newMe != r.meaning) {
                    list[i] = Rec(r.word, r.reason, r.time, newPh, newMe)
                    changed = true
                }
            }
        }
        if (changed) {
            save()
            statCache = null
        }
        return changed
    }

    @Synchronized
    fun today(): List<Rec> = data[todayKey()]?.toList() ?: emptyList()

    @Synchronized
    fun days(): List<String> = data.keys.sortedDescending()

    @Synchronized
    fun of(day: String): List<Rec> = data[day]?.toList() ?: emptyList()

    // ===== 统计 =====

    /** 一个词的聚合统计：被记错的天数、最近一次、音标释义。 */
    data class Stat(
        val word: String,
        val count: Int,
        val days: List<String>,
        val lastTime: Long,
        val phonetic: String,
        val meaning: String
    )

    private var version = 0
    private var statCache: List<Stat>? = null
    private var statCacheVersion = -1

    /**
     * 全部去重单词及其被记错的次数，次数多的排前面。
     * 「次数」按天数算：同一天同一个词只记一次，所以 = 有几天把它答错了。
     * 结果带缓存，数据没变时不会重复计算（首页每秒刷新也不会卡）。
     */
    @Synchronized
    fun allStats(): List<Stat> {
        val cached = statCache
        if (cached != null && statCacheVersion == version) return cached

        val map = HashMap<String, MutableList<Pair<String, Rec>>>()
        for ((day, list) in data) {
            for (r in list) {
                map.getOrPut(r.word.lowercase(Locale.getDefault())) { ArrayList() }.add(Pair(day, r))
            }
        }

        val out = ArrayList<Stat>(map.size)
        for ((_, list) in map) {
            val last = list.maxByOrNull { it.second.time }?.second ?: continue
            val days = list.map { it.first }.distinct().sorted()
            out.add(
                Stat(
                    word = last.word,
                    count = days.size,
                    days = days,
                    lastTime = last.time,
                    phonetic = list.firstOrNull { it.second.phonetic.isNotEmpty() }?.second?.phonetic ?: "",
                    meaning = list.firstOrNull { it.second.meaning.isNotEmpty() }?.second?.meaning ?: ""
                )
            )
        }

        out.sortWith(compareByDescending<Stat> { it.count }.thenByDescending { it.lastTime })
        statCache = out
        statCacheVersion = version
        return out
    }

    /** 累计记录条数（同一个词在不同天各算一条）。 */
    @Synchronized
    fun totalRecords(): Int {
        var n = 0
        for (list in data.values) n += list.size
        return n
    }

    /** 去重后的单词数。 */
    @Synchronized
    fun uniqueCount(): Int = allStats().size

    // ===== 两个池：单词本 / 错词（v3.7）=====
    //
    // v3.4 起，「导入 / 抓词书」进来的词和「答错 / 收藏」的词都写在同一个 records.json 里，
    // 只是 reason 不同。到 v3.7 用户要求把两者分开看：导入的是他想背的词书，答错的是他真错了的词，
    // 语境辨义主要该拿单词本出题，而不是拿当天错的那几个。
    // 数据格式不动（还是一条 Rec），只按 reason 归类，历史数据自动就分好了。
    const val REASON_IMPORT = "导入"

    fun isDict(r: Rec): Boolean = r.reason.startsWith(REASON_IMPORT)

    /** 单词本池：导入 / 抓词书进来的词，去重、按最近一次时间倒序。 */
    @Synchronized
    fun dictWords(): List<String> = wordsOfPool(true)

    /** 错词池：答错、收藏、手动添加、语境辨义补录等。 */
    @Synchronized
    fun wrongWords(): List<String> = wordsOfPool(false)

    private fun wordsOfPool(dict: Boolean): List<String> {
        val last = HashMap<String, Long>()
        val keep = LinkedHashMap<String, String>()
        for ((_, list) in data) {
            for (r in list) {
                if (isDict(r) != dict) continue
                val k = r.word.lowercase(Locale.getDefault())
                val t = r.time
                val old = last[k]
                if (old == null || t >= old) {
                    last[k] = t
                    keep[k] = r.word.trim()
                }
            }
        }
        return keep.values.toList()
    }

    @Synchronized
    fun dictCount(): Int = wordsOfPool(true).size

    @Synchronized
    fun wrongCount(): Int = wordsOfPool(false).size

    /** 某一天记了几个错词。 */
    @Synchronized
    fun countOf(day: String): Int = data[day]?.size ?: 0

    /** 最近 n 天每天的错词数（老的在前，用于柱状图）。 */
    @Synchronized
    fun lastDays(n: Int): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>(n)
        for (i in n - 1 downTo 0) {
            val key = DayUtil.keyOffset(i)
            out.add(Pair(DayUtil.dayLabel(i), countOf(key).toLong()))
        }
        return out
    }

    /**
     * 近 n 天「到那天为止累计去重词数」（老的在前）。
     * 掌握度曲线要用它当分母：一共见过多少词，其中掌握了多少。
     */
    @Synchronized
    fun cumulativeUnique(n: Int): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>(n)
        val seen = HashSet<String>()
        val sortedDays = data.keys.sorted()
        for (i in n - 1 downTo 0) {
            val key = DayUtil.keyOffset(i)
            for (d in sortedDays) {
                if (d > key) break
                for (r in data[d] ?: emptyList()) seen.add(r.word.lowercase(Locale.getDefault()))
            }
            out.add(Pair(DayUtil.dayLabel(i), seen.size.toLong()))
        }
        return out
    }

    /** 近 n 天一共记了多少条（含重复的日子）。 */
    @Synchronized
    fun countInLastDays(n: Int): Int {        var sum = 0
        for (i in 0 until n) sum += countOf(DayUtil.keyOffset(i))
        return sum
    }

    /** 高频错词：同一个词被记错的天数 ≥ minCount。 */
    @Synchronized
    fun highFrequency(minCount: Int = 2): List<Stat> = allStats().filter { it.count >= minCount }

    /**
     * 某一天的错词，做成 Stat 列表。
     * 用于「还没有高频词时先拿今天的错词练手」，次数取该词的总次数（没出现过就记 1）。
     */
    @Synchronized
    fun statsOf(day: String): List<Stat> {
        val recs = data[day] ?: return emptyList()
        val all = HashMap<String, Stat>()
        for (s in allStats()) all[s.word.lowercase(Locale.getDefault())] = s
        val out = ArrayList<Stat>(recs.size)
        for (r in recs) {
            val s = all[r.word.lowercase(Locale.getDefault())]
            out.add(
                if (s != null) s
                else Stat(r.word, 1, listOf(day), r.time, r.phonetic, r.meaning)
            )
        }
        return out
    }

    @Synchronized
    fun clearToday() {
        data.remove(todayKey())
        save()
    }

    /** 删除某天的某个词。 */
    @Synchronized
    fun remove(day: String, word: String) {
        val list = data[day] ?: return
        val ok = list.removeAll { it.word.equals(word, ignoreCase = true) }
        if (ok) {
            if (list.isEmpty()) data.remove(day)
            save()
        }
    }

    /** 补全某天某个词的音标和释义。 */
    @Synchronized
    fun updateMeaning(day: String, word: String, phonetic: String, meaning: String) {
        val list = data[day] ?: return
        for (i in list.indices) {
            val r = list[i]
            if (r.word.equals(word, ignoreCase = true)) {
                list[i] = Rec(
                    r.word, r.reason, r.time,
                    if (phonetic.isEmpty()) r.phonetic else phonetic,
                    if (meaning.isEmpty()) r.meaning else meaning
                )
            }
        }
        save()
    }

    /** 所有还没释义的词（日期 + 记录）。 */
    @Synchronized
    fun missingMeaning(): List<Pair<String, Rec>> {
        val out = ArrayList<Pair<String, Rec>>()
        for ((day, list) in data) {
            for (r in list) {
                if (r.meaning.isEmpty()) out.add(Pair(day, r))
            }
        }
        return out
    }

    fun todayKey(): String = DayUtil.todayKey()

    fun timeText(t: Long): String = timeFmt.format(Date(t))

    private fun file(): File? = ctx?.let { File(it.filesDir, "records.json") }
    private fun bakFile(): File? = ctx?.let { File(it.filesDir, "records.json.bak") }

    /** 数据自检（v3.34）：给统计页一行字，一眼看出是不是存储坏了 / 从备份恢复过。 */
    data class Health(
        val records: Int,
        val unique: Int,
        val today: Int,
        val recoveredFromBak: Boolean,
        val corruptBackedUp: Boolean,
        val fileBytes: Long
    )

    @Volatile private var recoveredFromBak = false
    @Volatile private var corruptBackedUp = false

    @Synchronized
    fun health(): Health = Health(
        records = totalRecords(),
        unique = uniqueCount(),
        today = countOf(todayKey()),
        recoveredFromBak = recoveredFromBak,
        corruptBackedUp = corruptBackedUp,
        fileBytes = file()?.length() ?: 0L
    )

    // ===== 备份 / 合并 =====

    @Synchronized
    fun exportData(): JSONObject {
        val root = JSONObject()
        for ((day, list) in data) {
            val arr = JSONArray()
            for (r in list) {
                val o = JSONObject()
                o.put("w", r.word)
                o.put("r", r.reason)
                o.put("t", r.time)
                o.put("ph", r.phonetic)
                o.put("m", r.meaning)
                arr.put(o)
            }
            root.put(day, arr)
        }
        return root
    }

    /** 合并另一份数据，按「日期+单词」去重，返回新增的词数。 */
    @Synchronized
    fun mergeData(other: JSONObject): Int {
        var added = 0
        for (day in other.keys()) {
            val arr = other.optJSONArray(day) ?: continue
            val list = data.getOrPut(day) { ArrayList() }
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val w = o.optString("w", "").trim()
                if (w.isEmpty()) continue
                if (list.any { it.word.equals(w, ignoreCase = true) }) {
                    // 已存在：把缺的释义补上
                    for (j in list.indices) {
                        val r = list[j]
                        if (r.word.equals(w, ignoreCase = true)) {
                            if (r.phonetic.isEmpty() && o.optString("ph").isNotEmpty()) {
                                list[j] = Rec(r.word, r.reason, r.time, o.optString("ph"), r.meaning)
                            }
                            if (r.meaning.isEmpty() && o.optString("m").isNotEmpty()) {
                                list[j] = Rec(list[j].word, r.reason, r.time, list[j].phonetic, o.optString("m"))
                            }
                        }
                    }
                } else {
                    list.add(
                        Rec(w, o.optString("r"), o.optLong("t"), o.optString("ph"), o.optString("m"))
                    )
                    added++
                }
            }
        }
        if (added > 0) save()
        return added
    }

    // ===== 单词本导入（v3.4）=====

    /** 单词本 / 错词本里已经出现过的所有词（小写），导入前用来去重。 */
    @Synchronized
    fun existingWords(): Set<String> {
        val set = HashSet<String>()
        for (list in data.values) for (r in list) set.add(r.word.lowercase(Locale.getDefault()))
        return set
    }

    /** 批量写入结果：added 新增数，skippedExisting 命中已有跳过数，updatedExisting 补全了音标/释义的已有词数。 */
    data class BatchResult(
        val added: Int,
        val skippedExisting: Int,
        val updatedExisting: Int,
        val addedWords: List<String>,
        val failure: String = ""
    )

    /**
     * 批量写入（导入单词本专用）：整批只落盘一次，不逐词发广播。
     * 同一个词在任意一天已经存在，就不重复新增；updateExisting=true 时，
     * 顺带把已有词缺的音标/释义补上（跨天记录也补）。
     */
    @Synchronized
    fun addBatchWithResult(
        items: List<Rec>,
        day: String,
        reason: String,
        updateExisting: Boolean
    ): BatchResult {
        if (items.isEmpty()) {
            // 空批次不算写入失败：上游负责区分「没解析出词」和「全是已存在」。
            // 这里留空 failure，避免把去重跳过误报成「解析出 0 条」（v3.29）。
            return BatchResult(0, 0, 0, emptyList(), "")
        }
        val list = data.getOrPut(day) { ArrayList() }
        // 当天的词 → 下标；其他天的词 → (天, 下标)，便于跨天补全
        val inDay = HashMap<String, Int>()
        for (i in list.indices) inDay[list[i].word.lowercase(Locale.getDefault())] = i
        val elsewhere = HashMap<String, Pair<String, Int>>()
        for ((d, l) in data) {
            if (d == day) continue
            for (i in l.indices) elsewhere[l[i].word.lowercase(Locale.getDefault())] = Pair(d, i)
        }

        var added = 0
        var skippedExisting = 0
        var updatedExisting = 0
        val addedWords = ArrayList<String>()

        fun backfill(old: Rec, ph: String, m: String): Pair<String, String> {
            val newPh = if (old.phonetic.isEmpty()) ph else old.phonetic
            val newM = if (old.meaning.isEmpty()) m else old.meaning
            return Pair(newPh, newM)
        }

        for (rec in items) {
            val w = rec.word.trim()
            if (w.isEmpty()) continue
            val k = w.lowercase(Locale.getDefault())
            val idx = inDay[k]
            if (idx != null) {
                val old = list[idx]
                val (ph, m) = backfill(old, rec.phonetic, rec.meaning)
                if (ph != old.phonetic || m != old.meaning) {
                    if (updateExisting) {
                        list[idx] = Rec(old.word, old.reason, old.time, ph, m)
                        updatedExisting++
                    } else {
                        skippedExisting++
                    }
                } else {
                    skippedExisting++
                }
                continue
            }
            val elsewhereHit = elsewhere[k]
            if (elsewhereHit != null) {
                val (ed, ei) = elsewhereHit
                val old = data[ed]!![ei]
                val (ph, m) = backfill(old, rec.phonetic, rec.meaning)
                if (ph != old.phonetic || m != old.meaning) {
                    if (updateExisting) {
                        data[ed]!![ei] = Rec(old.word, old.reason, old.time, ph, m)
                        updatedExisting++
                    } else {
                        skippedExisting++
                    }
                } else {
                    skippedExisting++
                }
                continue
            }
            list.add(Rec(w, reason, System.currentTimeMillis(), rec.phonetic, rec.meaning))
            inDay[k] = list.size - 1
            added++
            addedWords.add(w)
        }

        var failure = ""
        if (added > 0 || updatedExisting > 0) {
            try {
                save()
                LogStore.add(
                    "REC",
                    "导入单词本：新增 " + added + " 个词，补全已有词 " + updatedExisting +
                        " 个（" + day + "，来源 " + reason + "）"
                )
            } catch (e: Exception) {
                failure = "写入存储失败：" + e.message
                LogStore.add("REC", "导入写入失败：" + e.message)
            }
        } else {
            failure = "全部已在单词本里，0 个新词"
        }
        return BatchResult(added, skippedExisting, updatedExisting, addedWords, failure)
    }

    /** 兼容旧调用：只返回新增条数，不补全已有词。 */
    @Synchronized
    fun addBatch(items: List<Rec>, day: String, reason: String): Int =
        addBatchWithResult(items, day, reason, false).added

    /** 撤销一次导入：只删该天里 reason 匹配、且在这次名单里的词。 */
    @Synchronized
    fun rollback(day: String, words: Collection<String>, reason: String): Int {
        val list = data[day] ?: return 0
        if (list.isEmpty()) return 0
        val keys = HashSet<String>()
        for (w in words) keys.add(w.lowercase(Locale.getDefault()))
        val before = list.size
        list.removeAll { r ->
            r.reason == reason && keys.contains(r.word.lowercase(Locale.getDefault()))
        }
        val removed = before - list.size
        if (removed > 0) {
            if (list.isEmpty()) data.remove(day)
            save()
            LogStore.add("REC", "撤销导入：删除 " + removed + " 个词（" + day + "）")
        }
        return removed
    }

    private fun load() {
        val f = file() ?: return
        if (!f.exists()) return
        if (readInto(f)) return
        // 主文件读不出来（多半是上次写到一半被系统杀掉 / 闪退，JSON 截断）：
        // 先试备份，再退化为「把坏文件留档 + 内存空表」，绝不能静默变成 0 条还不吭声。
        val bak = bakFile()
        if (bak != null && bak.exists() && readInto(bak)) {
            recoveredFromBak = true
            LogStore.add("STORE", "主数据文件损坏，已从备份恢复 " + totalRecords() + " 条")
            save()   // 用恢复出来的数据重建主文件
            return
        }
        corruptBackedUp = true
        try {
            val bad = File(ctx!!.filesDir, "records.bad.json")
            f.copyTo(bad, overwrite = true)
            LogStore.add("STORE", "数据文件损坏且无可用备份，已留档 records.bad.json（" + f.length() + " 字节）")
        } catch (e: Exception) {
            LogStore.add("STORE", "损坏文件留档失败：" + e.message)
        }
    }

    /** 把 [f] 读进内存；成功返回 true，失败返回 false（调用方决定是否走备份）。 */
    private fun readInto(f: File): Boolean {
        return try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val parsed = LinkedHashMap<String, MutableList<Rec>>()
            for (day in root.keys()) {
                val arr = root.optJSONArray(day) ?: continue
                val list = ArrayList<Rec>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val w = o.optString("w", "").trim()
                    if (w.isEmpty()) continue
                    list.add(
                        Rec(
                            w,
                            o.optString("r"),
                            o.optLong("t"),
                            o.optString("ph"),
                            o.optString("m")
                        )
                    )
                }
                parsed[day] = list
            }
            data.clear()
            data.putAll(parsed)
            migrateNightRecords()
            true
        } catch (e: Exception) {
            LogStore.add("STORE", "读取失败（" + f.name + "）：" + e.message)
            false
        }
    }

    /**
     * 把旧的“凌晨 0-6 点被算到当天”的记录，挪到前一天。
     * 新数据写入时已经是正确日期，不会重复迁移（幂等）。
     */
    private fun migrateNightRecords() {
        var changed = false
        val dayKeys = data.keys.toList()

        for (day in dayKeys) {
            val list = data[day] ?: continue
            val move = ArrayList<Rec>()
            val iter = list.iterator()
            while (iter.hasNext()) {
                val r = iter.next()
                val cal = Calendar.getInstance()
                cal.timeInMillis = r.time
                val natural = dayFmt.format(cal.time)
                // 当时按自然日存的，且落在凌晨 0-6 点 → 该算前一天
                if (natural == day && cal.get(Calendar.HOUR_OF_DAY) < DayUtil.OFFSET_HOUR) {
                    move.add(r)
                    iter.remove()
                    changed = true
                }
            }
            if (move.isNotEmpty()) {
                val prev = DayUtil.prevKey(day)
                val prevList = data.getOrPut(prev) { ArrayList() }
                for (r in move) {
                    if (prevList.none { it.word.equals(r.word, ignoreCase = true) }) {
                        prevList.add(r)
                    }
                }
                if (list.isEmpty()) data.remove(day)
            }
        }

        if (changed) {
            save()
            LogStore.add("STORE", "已把凌晨的记录归到前一天")
        }
    }

    /**
     * 原子写（v3.34）：先写 records.json.tmp，校验能被解析后再把旧文件另存 .bak，最后 rename 覆盖。
     * 旧版直接 writeText 覆盖，写到一半被系统杀进程（闪退 / 清理内存）就把 records.json 截断成非法 JSON，
     * 下次启动读失败 → 内存表为空 → 统计全归零、单词本也空，看着就像「数据丢了」。
     */
    private fun save() {
        version++
        val f = file()
        if (f == null) {
            // v3.35：以前这里直接 return，写入只落在内存、重启即丢，界面还看不出问题。
            // 现在把它显式记进日志，配合统计页自检一眼定位是「没初始化」还是「文件坏了」。
            LogStore.add("STORE", "保存被跳过：WordStore 尚未 init，本次改动只在内存里，重启后丢失")
            return
        }
        try {
            val root = JSONObject()
            for ((day, list) in data) {
                val arr = JSONArray()
                for (r in list) {
                    val o = JSONObject()
                    o.put("w", r.word)
                    o.put("r", r.reason)
                    o.put("t", r.time)
                    o.put("ph", r.phonetic)
                    o.put("m", r.meaning)
                    arr.put(o)
                }
                root.put(day, arr)
            }
            val text = root.toString()
            JSONObject(text)   // 自校验：序列化结果必须能被解析，否则不落盘

            val dir = f.parentFile
            val tmp = File(dir, "records.json.tmp")
            tmp.writeText(text, Charsets.UTF_8)

            if (f.exists() && f.length() > 2) {
                try {
                    f.copyTo(bakFile()!!, overwrite = true)
                } catch (e: Exception) {
                    LogStore.add("STORE", "备份副本写入失败：" + e.message)
                }
            }
            if (!tmp.renameTo(f)) {
                // 某些机型 rename 跨目录 / 已存在会失败：退化为直接覆盖，但至少内容已自校验过
                f.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            LogStore.add("STORE", "保存失败：" + e.message)
        }
    }
}