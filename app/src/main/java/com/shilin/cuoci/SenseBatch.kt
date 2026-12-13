package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 语境辨义「在途批次」持久化（v3.20）。
 *
 * v3.17 只把【已作答】的题目快照写进 SenseRecord；一批题里还没答的部分只活在
 * Activity 内存里。退出 App / 页面被回收后再进来，未答的词没有记录，调度逻辑会
 * 重新挑词、重新调 AI 出题——这就是「每次点进语境辨析都重新生成」的根因。
 *
 * 这里把【已经生成、但还没答完】的整批题落一份快照到 filesDir/sense_batch.json：
 *   - 重进页面时优先恢复这批，接着上次没答的那题往下走，不再调模型；
 *   - 每题作答后更新批次进度（已答标记、答对数、错题列表）；
 *   - 整批答完、清空记录、按池重练时删掉批次；
 *   - 批次按池（单词本 / 错词本）和轮次（首轮 / 错题重练）隔离，切池不会串。
 *
 * 与备份兼容：这是独立文件，不改 WordStore / SenseRecord 的数据结构。
 */
object SenseBatch {

    /** 一批在途题目。answered 与 items 一一对应；wrong 存答错的词（小写）。 */
    class Batch(
        val pool: String,
        val round: Int,
        val items: List<SenseGen.Item>,
        val answered: BooleanArray,
        val correct: Int,
        val wrong: List<String>
    )

    private const val FILE = "sense_batch.json"

    private var ctx: Context? = null
    private var mem: Batch? = null

    @Synchronized
    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        readFromDisk()
    }

    private fun file(): File? = ctx?.let { File(it.filesDir, FILE) }

    @Synchronized
    fun save(b: Batch) {
        mem = b
        persist()
    }

    @Synchronized
    fun load(): Batch? = mem

    @Synchronized
    fun clear() {
        mem = null
        file()?.let { if (it.exists()) it.delete() }
    }

    private fun readFromDisk() {
        val f = file() ?: return
        if (!f.exists()) return
        try {
            mem = decode(JSONObject(f.readText(Charsets.UTF_8)))
        } catch (e: Exception) {
            mem = null
            LogStore.add("STORE", "辨义批次读取失败：" + e.message)
        }
    }

    private fun persist() {
        val f = file() ?: return
        val b = mem ?: return
        try {
            f.writeText(encode(b).toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            LogStore.add("STORE", "辨义批次保存失败：" + e.message)
        }
    }

    private fun encode(b: Batch): JSONObject {
        val o = JSONObject()
        o.put("pool", b.pool)
        o.put("round", b.round)
        o.put("items", SenseGen.toJson(b.items))
        val ans = JSONArray()
        b.answered.forEach { ans.put(if (it) 1 else 0) }
        o.put("answered", ans)
        o.put("correct", b.correct)
        val wrong = JSONArray()
        b.wrong.forEach { wrong.put(it) }
        o.put("wrong", wrong)
        return o
    }

    private fun decode(o: JSONObject): Batch? {
        val items = SenseGen.fromJson(o.optString("items"))
        if (items.isEmpty()) return null
        val ansArr = o.optJSONArray("answered") ?: JSONArray()
        val answered = BooleanArray(items.size) { i -> ansArr.optInt(i, 0) == 1 }
        val wrongArr = o.optJSONArray("wrong") ?: JSONArray()
        val wrong = (0 until wrongArr.length()).map { wrongArr.optString(it).lowercase(Locale.getDefault()) }
        return Batch(
            pool = o.optString("pool", "单词本"),
            round = o.optInt("round", 1),
            items = items,
            answered = answered,
            correct = o.optInt("correct", 0),
            wrong = wrong
        )
    }

    /** 测试专用：清内存态（不落盘）。 */
    @Synchronized
    fun resetForTest() {
        mem = null
    }
}
