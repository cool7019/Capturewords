package com.shilin.cuoci

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 精讲卡：一次请求把「词根拆解 / 记忆钩子 / 高频搭配 / 易错点 / 同义辨析」五件套生成出来，
 * 结果落在 cards.json 里，同一个词只花一次 token，之后再点直接读本地。
 */
object DeepCard {

    private const val SYSTEM =
        "你是一位给大学生做英语词汇辅导的老师。你回答的特点是：具体、不空话、只说这个单词本身的事。" +
            "你只输出纯文本，不使用任何 markdown 符号（不要 **、#、`），不加寒暄，不加总结句。"

    private var ctx: Context? = null
    private val data = java.util.LinkedHashMap<String, String>()
    private var loaded = false

    fun init(c: Context) {
        ctx = c.applicationContext
        if (loaded) return
        loaded = true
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

    fun cached(c: Context, word: String): String {
        init(c)
        return data[key(word)] ?: ""
    }

    /** 生成一张卡；已有缓存时直接返回缓存内容，force=true 时强制重新生成。 */
    fun generate(c: Context, word: String, meaning: String, force: Boolean = false): String {
        init(c)
        if (!force) {
            val hit = data[key(word)] ?: ""
            if (hit.isNotEmpty()) return hit
        }
        if (!Ai.available(c)) {
            throw RuntimeException("还没配置 AI。设置里选 DeepSeek 或 腾讯混元，填上 Key 再来。")
        }
        val raw = Ai.chat(c, SYSTEM, prompt(word, meaning), 900, 0.6, 120000)
        val clean = clean(raw)
        if (clean.length < 20) throw RuntimeException("模型这次没给出有效内容，重试一次试试。")
        data[key(word)] = clean
        persist()
        return clean
    }

    private fun prompt(word: String, meaning: String): String {
        val extra = if (meaning.isNotBlank()) "（释义：" + meaning.take(50) + "）" else ""
        return "请为单词「" + word + "」" + extra + "生成一张精讲卡，严格按下面五段输出，" +
            "每段以「▍」开头的段落标题开头，不要编号、不要 markdown 符号：\n\n" +
            "▍拆解\n" +
            "（用词根词缀拆开，写成 ag-（加强）+ grav（重）+ -ate（动词）→ 使变重 → 加重；" +
            "这个词如果没有公认的词根，就写一句「联想记忆：……」代替，别硬编造词根）\n\n" +
            "▍记忆钩子\n" +
            "（一句话，把词义和一个具体画面或已知单词挂上钩，要能让人看一眼就记住）\n\n" +
            "▍高频搭配\n" +
            "（3 条，每条一行，格式：英文搭配 —— 中文；必须是四六级、考研阅读里真会出现的搭配）\n\n" +
            "▍易错点\n" +
            "（一句话，讲中国学生最容易错的地方：接哪个介词、及物与否、可数不可数，或最容易和哪个词混）\n\n" +
            "▍同义辨析\n" +
            "（把它和 1-2 个近义词对比，用「A 更……；B 更……」的写法讲清差别）\n\n" +
            "总字数 260 字以内。解释用中文，单词和搭配用英文。"
    }

    /** 去掉模型偶尔漏出来的 markdown 痕迹，统一成纯文本 */
    private fun clean(s: String): String {
        return s.replace("**", "")
            .replace("##", "")
            .replace("# ", "")
            .replace("`", "")
            .replace("\r\n", "\n")
            .trim()
    }

    private fun key(w: String): String = w.trim().lowercase()

    private fun file(): File? = ctx?.let { File(it.filesDir, "cards.json") }

    /** 临时数据清理（v3.7）：清内存 + 删本地文件。 */
    fun clearAll() {
        val n = data.size
        data.clear()
        try {
            file()?.delete()
        } catch (e: Exception) {
        }
        LogStore.add("STORE", "清理临时数据：精讲卡 " + n + " 张")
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
