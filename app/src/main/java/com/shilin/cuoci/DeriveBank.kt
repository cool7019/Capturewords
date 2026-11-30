package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * 派生词词库，分两层：
 *   1) 内置：APK 里自带的 assets/derives_builtin.txt，安装即可离线用，不花 token；
 *   2) 用户导入：设置里导入的 txt / csv，存 App 私有目录，同一个词优先用用户导入的。
 * 查派生词的顺序是「用户导入 → 内置 → 以前的 AI 缓存 → 才问 AI」。
 */
object DeriveBank {

    private const val FILE = "derives_local.json"
    private const val ASSET = "derives_builtin.txt"
    private const val MAX_PER_WORD = 8

    /** 词的合法形态：字母开头，允许 - 和 ' */
    private val WORD = Regex("^[a-zA-Z][a-zA-Z'\\-]{1,31}$")
    /** 行首编号 / 项目符号 */
    private val NUM = Regex("^[0-9]+[.、)）]\\s*")
    private val BULLET = Regex("^[-·•*+]\\s*")

    private var appCtx: Context? = null
    private var builtin: MutableMap<String, List<String>>? = null
    private var user: MutableMap<String, List<String>>? = null

    fun init(c: Context) {
        appCtx = c.applicationContext
        if (user == null) user = loadUser()
        if (builtin == null) builtin = loadBuiltin()
    }

    private fun norm(w: String) = w.trim().lowercase(Locale.getDefault())

    // ---------- 加载 ----------

    private fun loadBuiltin(): MutableMap<String, List<String>> {
        val ctx = appCtx ?: return HashMap()
        val text = try {
            ctx.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            return HashMap()
        }
        return HashMap(parse(text).map)
    }

    private fun loadUser(): MutableMap<String, List<String>> {
        val out = HashMap<String, List<String>>()
        val ctx = appCtx ?: return out
        val f = File(ctx.filesDir, FILE)
        if (!f.exists()) return out
        try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            for (k in root.keys()) {
                val arr = root.optJSONArray(k) ?: continue
                val list = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "")
                    if (s.isNotBlank()) list.add(s)
                }
                if (list.isNotEmpty()) out[k] = list
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun persistUser() {
        val ctx = appCtx ?: return
        val m = user ?: return
        try {
            val root = JSONObject()
            for ((k, v) in m) root.put(k, JSONArray(v))
            File(ctx.filesDir, FILE).writeText(root.toString(), Charsets.UTF_8)
        } catch (e: Exception) {
        }
    }

    // ---------- 查询 ----------

    fun lookup(ctx: Context, word: String): List<String> {
        init(ctx)
        val w = norm(word)
        val u = user?.get(w)
        if (u != null && u.isNotEmpty()) return u
        return builtin?.get(w) ?: emptyList()
    }

    /** 本地一共能查多少个词（内置 + 导入，去重） */
    fun count(ctx: Context): Int {
        init(ctx)
        val set = HashSet<String>()
        builtin?.keys?.let { set.addAll(it) }
        user?.keys?.let { set.addAll(it) }
        return set.size
    }

    fun builtinCount(ctx: Context): Int {
        init(ctx)
        return builtin?.size ?: 0
    }

    fun importCount(ctx: Context): Int {
        init(ctx)
        return user?.size ?: 0
    }

    /** 只清用户导入的部分，内置词表保留 */
    fun clear(ctx: Context) {
        init(ctx)
        user = HashMap()
        persistUser()
    }

    // ---------- 导入 ----------

    class ImportResult(val words: Int, val lines: Int, val skipped: Int)

    /**
     * 支持三种写法，混着写也行：
     *
     * 1) 一行一个词：   aggravate|aggravation n. 加重, aggravating adj. 令人恼火的
     * 2) 逗号当分隔：   aggravate, aggravation n. 加重, aggravating adj. 令人恼火的
     * 3) 分段写法：     aggravate
     *                    aggravation n. 加重
     *                    aggravating adj. 令人恼火的
     *
     * 派生词之间用 , 、 ; | 或 / 分隔都行；行首的 1. 2) - • 会被自动去掉。
     */
    fun importText(ctx: Context, text: String): ImportResult {
        init(ctx)
        val parsed = parse(text)
        val map = HashMap<String, MutableList<String>>()
        for ((k, v) in user ?: emptyMap<String, List<String>>()) map[k] = v.toMutableList()

        var addedLines = 0
        for ((w, items) in parsed.map) {
            val bucket = map.getOrPut(w) { ArrayList() }
            for (it in items) if (put(bucket, it)) addedLines++
        }

        val clean = HashMap<String, List<String>>()
        for ((k, v) in map) if (v.isNotEmpty()) clean[k] = v
        user = clean
        persistUser()

        return ImportResult(clean.size, addedLines, parsed.skipped)
    }

    private class Parsed(val map: Map<String, List<String>>, val skipped: Int)

    private fun parse(text: String): Parsed {
        val map = HashMap<String, MutableList<String>>()
        var current: String? = null
        var skipped = 0

        for (raw in text.removePrefix("\uFEFF").lines()) {
            var line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#") || line.startsWith("//") || line.startsWith("```")) continue
            line = line.replace(NUM, "").replace(BULLET, "").trim()
            if (line.isEmpty()) continue
            line = line.trim('"', '\'', '[', ']', ' ', '\t')
            if (line.isEmpty()) continue

            var head: String? = null
            var rest: String? = null
            for (sep in listOf("|", "\t", "→", "->", "=>", "：", ":")) {
                val i = line.indexOf(sep)
                if (i > 0) {
                    head = line.substring(0, i).trim()
                    rest = line.substring(i + sep.length).trim()
                    break
                }
            }
            if (head == null) {
                // 逗号当第一列分隔符（CSV 常见：word,der1,der2）
                val comma = Regex("^([A-Za-z'\\-]+)\\s*,\\s*(.+)$").find(line)
                if (comma != null) {
                    head = comma.groupValues[1]
                    rest = comma.groupValues[2]
                }
            }

            if (head != null && rest != null) {
                val w = norm(head.substringBefore(' ').trim())
                if (!WORD.matches(w)) {
                    skipped++
                    continue
                }
                current = w
                val items = splitDerivatives(rest!!)
                if (items.isEmpty()) {
                    skipped++
                    continue
                }
                val bucket = map.getOrPut(w) { ArrayList() }
                for (it in items) put(bucket, it)
            } else {
                // 没有分隔符：单个词当「分段标题」，多词的行接到上一个标题下
                val tokens = line.split(Regex("\\s+"))
                if (tokens.size == 1 && WORD.matches(tokens[0])) {
                    current = norm(tokens[0])
                    continue
                }
                val cur = current
                if (cur != null && line.any { it.isLetter() }) {
                    val bucket = map.getOrPut(cur) { ArrayList() }
                    put(bucket, normalizeItem(line))
                } else {
                    skipped++
                }
            }
        }

        val clean = HashMap<String, List<String>>()
        for ((k, v) in map) if (v.isNotEmpty()) clean[k] = v
        return Parsed(clean, skipped)
    }

    private fun put(bucket: MutableList<String>, item: String): Boolean {
        if (item.isBlank()) return false
        val key = item.substringBefore(' ').lowercase(Locale.getDefault())
        if (key.length < 2) return false
        if (bucket.any { it.substringBefore(' ').lowercase(Locale.getDefault()) == key }) return false
        if (bucket.size >= MAX_PER_WORD) return false
        bucket.add(item)
        return true
    }

    private fun normalizeItem(s: String): String =
        s.trim().replace(Regex("\\s+"), " ").trim('"', '\'', ',', '。', '.')

    /** 把一串派生词拆成一项一项 */
    private fun splitDerivatives(rest: String): List<String> {
        val out = ArrayList<String>()
        for (piece in rest.split(Regex("[,，;；、/]+"))) {
            val v = normalizeItem(piece)
            if (v.isEmpty()) continue
            if (!v.any { it.isLetter() }) continue
            out.add(v)
        }
        if (out.size == 1) {
            val parts = out[0].split(Regex("\\s+"))
            val words = parts.filter { WORD.matches(it) }
            if (words.size >= 2 && parts.size == words.size) {
                return words.map { it.lowercase(Locale.getDefault()) }
            }
        }
        return out
    }
}
