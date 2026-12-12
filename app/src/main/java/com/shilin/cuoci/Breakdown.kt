package com.shilin.cuoci

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 句子拆骨：把一句英文拆成「主干 / 断句 / 修饰 / 逐段直译」四段。
 * 缓存按句子内容算 key，同一句第二次点不再花 token。
 */
object Breakdown {

    private const val SYSTEM =
        "你是一位英语长难句精读老师，专门帮中国大学生拆句子。" +
            "你只输出纯文本，不用任何 markdown 符号（不要 **、#、`），不加寒暄，不加总结句。"

    private var ctx: Context? = null
    private val data = HashMap<String, String>()
    private var loaded = false

    fun init(c: Context) {
        ctx = c.applicationContext
        CloudStore.init(c)
        if (loaded) return
        loaded = true
        // 先把远端合并器注册好，再读本地文件：
        // 本地文件不存在时也要能注册，否则云端有内容也拉不回来（v3.3 初版这里踩过）。
        CloudStore.register(CloudStore.F_BREAKDOWN) { bytes ->
            var added = 0
            try {
                val o = JSONObject(String(bytes, Charsets.UTF_8))
                val it = o.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = o.optString(k, "")
                    if (v.isNotEmpty() && !data.containsKey(k)) {
                        data[k] = v
                        added++
                    }
                }
                if (added > 0) persist()
            } catch (e: Exception) {
            }
            added
        }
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

    fun cached(c: Context, sentence: String): String {
        init(c)
        return data[key(sentence)] ?: ""
    }

    fun generate(c: Context, sentence: String, force: Boolean = false): String {
        init(c)
        if (!force) {
            val hit = data[key(sentence)] ?: ""
            if (hit.isNotEmpty()) return hit
        }
        if (!Ai.available(c)) {
            throw RuntimeException("还没配置 AI。设置里选 DeepSeek 或 腾讯混元，填上 Key 再来。")
        }
        val raw = Ai.chat(c, SYSTEM, prompt(sentence), 1100, 0.4, 180000)
        val clean = clean(raw)
        if (clean.length < 30) throw RuntimeException("模型这次没拆出有效内容，重试一次试试。")
        data[key(sentence)] = clean
        persist()
        return clean
    }

    private fun prompt(sentence: String): String {
        return "请拆解下面这句英文，严格按四段输出，每段以「▍」开头的标题起始，" +
            "不要编号、不要 markdown 符号、不要重复原句：\n\n" +
            "原句：\n" + sentence.trim() + "\n\n" +
            "▍主干\n" +
            "（找出这句话真正的骨架：主语是谁、谓语是什么、宾语/表语是什么。" +
            "写成一到两行，如「主：Only when … can they mitigate → 真正的主句是 they can mitigate」。" +
            "如果主句被倒装或从句隔开，要明确指出来）\n\n" +
            "▍断句\n" +
            "（把句子按意群切成 2-5 段，每段一行，格式「① 片段 —— 这一段是什么成分（状语/定语从句/插入语…）」）\n\n" +
            "▍修饰\n" +
            "（逐条说明每个从句、分词、不定式、插入语修饰的是哪个词、起什么作用，" +
            "格式「· which citizens perceive… → 定语从句，修饰 clarity」。没有修饰成分就写「无」）\n\n" +
            "▍逐段直译\n" +
            "（按上面的断句顺序，一段一行翻译成中文，直译优先、不要润色成文，让人能一段段对回英文）\n\n" +
            "总字数 320 字以内。术语用中文，被引用的英文片段保持原样。"
    }

    private fun clean(s: String): String {
        return s.replace("**", "")
            .replace("##", "")
            .replace("# ", "")
            .replace("`", "")
            .replace("\r\n", "\n")
            .trim()
    }

    /** key 用句子内容的哈希，避免把整句话当文件名或 JSON 键太长。 */
    private fun key(s: String): String {
        val norm = s.trim().replace(Regex("\\s+"), " ").lowercase()
        return Integer.toHexString(norm.hashCode()) + "-" + norm.length
    }

    private fun file(): File? = ctx?.let { File(it.filesDir, "breakdown.json") }

    /** 临时数据清理（v3.7）：清内存 + 删本地文件，云端保留。 */
    fun clearAll() {
        val n = data.size
        data.clear()
        try {
            file()?.delete()
        } catch (e: Exception) {
        }
        ctx?.let { CloudStore.markCleared(it, CloudStore.F_BREAKDOWN) }
        LogStore.add("STORE", "清理临时数据：拆句 " + n + " 条")
    }

    fun size(): Int = data.size

    private fun persist() {
        try {
            val f = file() ?: return
            val o = JSONObject()
            for ((k, v) in data) o.put(k, v)
            f.writeText(o.toString())
            ctx?.let { CloudStore.onLocalChange(it, CloudStore.F_BREAKDOWN) }
        } catch (e: Exception) {
        }
    }
}
