package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * 单词本导入解析（v3.4）。
 *
 * 目标：把外部单词本（txt / csv / json）解析成「单词 + 音标 + 释义」三元组，
 * 交给 [WordStore.addBatch] 一次性写进单词本，之后照常参与例句、短文、拆句、套题、统计。
 *
 * 只做解析，不碰存储和界面：解析结果可以先生成预览给用户看，用户确认了再落盘。
 */
object WordBookImport {

    data class Item(val word: String, val phonetic: String, val meaning: String)

    /** 解析结果。items 是可以真正新增的词；dupItems 是本机已有、默认跳过的词。 */
    data class Preview(
        val items: List<Item>,
        val dup: Int,         // 本机单词本/错词本里已经有，跳过
        val repeatInFile: Int, // 文件内部重复
        val invalid: Int,     // 认不出单词的行
        val lines: Int,       // 参与解析的有效行数
        val format: String,   // 识别到的格式，给用户看
        val sample: List<Item>,
        val dupItems: List<Item> = emptyList()
    ) {
        val ok: Boolean get() = items.isNotEmpty()
    }

    private val latin = Regex("[A-Za-z]")
    private val cjk = Regex("[\\u4e00-\\u9fa5]")
    private val numberPrefix = Regex("^\\s*(?:[-•*·●○◆]|\\d{1,3}\\s*[.)、．])\\s*")
    private val phoneticRe = Regex("[\\[/]([^\\]/\\n]{1,40})[\\]/]")
    private val posOnly = Regex(
        "^(n|v|vt|vi|adj|adv|prep|conj|pron|num|art|int|pl|abbr|aux)\\.?$",
        RegexOption.IGNORE_CASE
    )
    private val posTail = Regex(
        "\\s+(n|v|vt|vi|adj|adv|prep|conj|pron|num|art|int|pl|abbr|aux)\\.?$",
        RegexOption.IGNORE_CASE
    )
    private val multiSpace = Regex("[ \\t\\u00a0]{2,}")

    /** 入口：自动判断 JSON 还是逐行文本。 */
    fun parse(raw: String, existing: Set<String>): Preview {
        val text = raw.removePrefix("\uFEFF")
        val t = text.trim()
        if (t.startsWith("[") || t.startsWith("{")) {
            val items = tryJson(t)
            if (items != null && items.isNotEmpty()) {
                return finish(items, 0, items.size, existing, "JSON")
            }
        }
        return parseLines(text, existing)
    }

    /** 供抓词书用：把界面上一行文字按同一套规则解析成一条记录，认不出返回 null。 */
    fun fromLine(line: String): Item? = parseLine(line)

    /** 把已经拿到的条目（比如从「不背单词」抓来的）套上同样的去重规则，做成预览。 */
    fun previewOf(items: List<Item>, existing: Set<String>, format: String): Preview =
        finish(items, 0, items.size, existing, format)

    // ---------------- 逐行文本 ----------------

    private fun parseLines(text: String, existing: Set<String>): Preview {
        val rows = text.split('\n')
        val items = ArrayList<Item>()
        var invalid = 0
        var lines = 0
        var firstContent = true
        var format = "逐行文本"

        for (row in rows) {
            val line = row.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#") || line.startsWith("//") || line.startsWith(";;")) continue

            if (firstContent) {
                firstContent = false
                if (looksHeader(line)) {
                    format = "CSV（有表头）"
                    continue
                }
            }

            lines++
            val item = parseLine(line)
            if (item == null) invalid++ else items.add(item)
        }
        return finish(items, invalid, lines, existing, format)
    }

    /** 表头判定：同一行里既有「单词」类列名，又有「释义」类列名。 */
    private fun looksHeader(line: String): Boolean {
        if (cjk.containsMatchIn(line) && line.length > 40) return false
        val hasWord = Regex("(单词|词汇|英文|word|term|spelling)", RegexOption.IGNORE_CASE).containsMatchIn(line)
        val hasMean = Regex("(释义|中文|翻译|意思|meaning|definition|translation|def)", RegexOption.IGNORE_CASE)
            .containsMatchIn(line)
        return hasWord && hasMean
    }

    /** 单行解析：拆 word / [音标] / 释义，三种分隔写法都认。 */
    private fun parseLine(rawLine: String): Item? {
        var line = numberPrefix.replace(rawLine.trim(), "").trim()
        if (line.isEmpty()) return null

        var word = ""
        var rest = ""

        // ① 明确分隔符：| tab ; ， , 、 —— 但要求左边确实像个单词
        for (sep in arrayOf("|", "\t", ";", "，", ",", "、")) {
            val i = line.indexOf(sep)
            if (i <= 0 || i >= line.length - 1) continue
            val left = line.substring(0, i).trim()
            if (isWordish(left)) {
                word = left
                rest = line.substring(i + sep.length).trim()
                break
            }
        }

        // ② 没分隔符但有连续空格：多半是「单词 + 释义」被空格对开
        if (word.isEmpty() && line.contains("  ")) {
            val i = line.indexOf("  ")
            val left = line.substring(0, i).trim()
            if (isWordish(left)) {
                word = left
                rest = line.substring(i).trim()
            }
        }

        // ③ 还是没拆开：按中文起点切，「abandon 放弃」这种最常见
        if (word.isEmpty()) {
            val c = line.indexOfFirst { it.code in 0x4E00..0x9FFF }
            if (c > 0) {
                word = line.substring(0, c).trim()
                rest = line.substring(c).trim()
            } else {
                word = line.trim()
                rest = ""
            }
        }

        // ④ 词性标签从单词尾巴挪到释义（abandon vt. → abandon + vt.）
        val tail = posTail.find(word)
        if (tail != null) {
            val tag = tail.value.trim()
            word = word.substring(0, tail.range.first).trim()
            if (!posOnly.matches(rest)) rest = (tag + " " + rest).trim()
        }

        word = cleanWord(word)
        if (!isWord(word)) return null

        var meaning = rest
        var phonetic = ""
        val p = phoneticRe.find(meaning)
        if (p != null) {
            phonetic = p.groupValues[1].trim()
            meaning = meaning.removeRange(p.range).trim()
        }
        meaning = cleanMeaning(meaning)
        if (posOnly.matches(meaning)) meaning = ""

        // 三列 CSV（词,释义,音标）里，音标会被当成释义的一部分：末段像音标就拆出来
        if (phonetic.isEmpty() && meaning.contains(',')) {
            val parts = meaning.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 2) {
                val last = parts[parts.size - 1]
                if (last.length <= 28 && looksPhonetic(last)) {
                    phonetic = last
                    meaning = parts.dropLast(1).joinToString(", ")
                }
            }
        }

        return Item(word, phonetic, meaning)
    }

    private fun cleanWord(w0: String): String {
        var w = w0.trim()
        w = w.trim(',', '.', ';', ':', '，', '。', '；', '：', '|', '-', '\t', ' ')
        w = w.replace(multiSpace, " ")
        // 去掉包裹的括号引号
        w = w.trim('[', ']', '(', ')', '"', '\'', '“', '”')
        return w.trim()
    }

    private fun cleanMeaning(m0: String): String {
        var m = m0
        m = m.replace(multiSpace, " ").trim()
        m = m.trimStart('|', ',', ';', ':', '-', '—', '，', '：', '；', '.', ' ')
        m = m.trimEnd(',', '，', ';', '；', '、', ':', '：', ' ')
        m = m.trim()
        if (m.length > 200) m = m.substring(0, 200) + "…"
        return m
    }

    /** 像不像音标：带 IPA 专用字符，或者是一条没有中文、没有空格的拉丁串。 */
    private fun looksPhonetic(s: String): Boolean {
        if (s.any { "ˈˌəɪʊæɑɔɜθðʃʒŋːɚɝʌɒɛ".contains(it) }) return true
        if (s.startsWith("[") || s.startsWith("/")) return true
        if (cjk.containsMatchIn(s)) return false
        if (s.contains(' ')) return false
        // 纯英文但不像单词（没有元音）的，多半是音标
        return s.length <= 20 && !Regex("[aeiouAEIOU]").containsMatchIn(s)
    }

    /** 左边这一段是不是「一个单词」（允许短语，不允许整句/中文）。 */
    private fun isWordish(s: String): Boolean {
        val w = s.trim()
        if (w.isEmpty() || w.length > 40) return false
        if (!latin.containsMatchIn(w)) return false
        if (cjk.containsMatchIn(w)) return false
        return w.split(Regex("\\s+")).size <= 5
    }

    private fun isWord(w: String): Boolean {
        if (w.isEmpty() || w.length > 40) return false
        if (!latin.containsMatchIn(w)) return false
        if (cjk.containsMatchIn(w)) return false
        if (w.any { it.isDigit() }) return false
        val parts = w.split(Regex("\\s+"))
        if (parts.size > 5) return false
        // 至少要像个词：不能全是标点
        return w.count { it.isLetter() } >= 1
    }

    // ---------------- JSON ----------------

    private fun tryJson(t: String): List<Item>? {
        return try {
            val out = ArrayList<Item>()
            if (t.startsWith("[")) {
                collectArray(JSONArray(t), out)
            } else {
                val o = JSONObject(t)
                var done = false
                for (k in arrayOf("words", "list", "data", "items", "vocabulary", "wordList")) {
                    val a = o.optJSONArray(k)
                    if (a != null) {
                        collectArray(a, out)
                        done = true
                        break
                    }
                }
                if (!done) {
                    // 也认 {"abandon":"放弃"} 这种「词 → 释义」的字典
                    val keys = o.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = o.opt(k)
                        if (v is String && v.isNotBlank() && latin.containsMatchIn(k)) {
                            val w = cleanWord(k)
                            if (isWord(w)) out.add(Item(w, "", cleanMeaning(v)))
                        }
                    }
                }
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    private fun collectArray(arr: JSONArray, out: MutableList<Item>) {
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            if (v is String) {
                val one = parseLine(v)
                if (one != null) out.add(one)
            } else if (v is JSONObject) {
                val w = firstString(v, "word", "w", "单词", "name", "text", "term", "head", "spelling")
                if (w.isNullOrBlank()) continue
                val word = cleanWord(w)
                if (!isWord(word)) continue
                val ph = firstString(v, "phonetic", "ph", "音标", "usphone", "ukphone", "pron", "pronunciation")
                    ?: ""
                val m = firstString(
                    v, "meaning", "m", "释义", "中文", "translation", "def", "definition", "trans", "解释"
                ) ?: ""
                out.add(Item(word, ph.trim(), cleanMeaning(m)))
            }
        }
    }

    private fun firstString(o: JSONObject, vararg keys: String): String? {
        for (k in keys) {
            val s = o.optString(k, "")
            if (s.isNotBlank()) return s
        }
        return null
    }

    // ---------------- 汇总 ----------------

    private fun finish(
        raw: List<Item>,
        invalid: Int,
        lines: Int,
        existing: Set<String>,
        format: String
    ): Preview {
        val seen = HashMap<String, Int>()
        val kept = ArrayList<Item>()
        var repeat = 0
        for (item in raw) {
            val k = item.word.lowercase(Locale.getDefault())
            val idx = seen[k]
            if (idx != null) {
                repeat++
                val old = kept[idx]
                var merged = old
                if (merged.phonetic.isEmpty() && item.phonetic.isNotEmpty()) merged = merged.copy(phonetic = item.phonetic)
                if (merged.meaning.isEmpty() && item.meaning.isNotEmpty()) merged = merged.copy(meaning = item.meaning)
                kept[idx] = merged
                continue
            }
            seen[k] = kept.size
            kept.add(item)
        }

        val fresh = ArrayList<Item>(kept.size)
        val dupItems = ArrayList<Item>()
        for (item in kept) {
            if (existing.contains(item.word.lowercase(Locale.getDefault()))) dupItems.add(item) else fresh.add(item)
        }

        return Preview(
            items = fresh,
            dup = dupItems.size,
            repeatInFile = repeat,
            invalid = invalid,
            lines = lines,
            format = format,
            sample = fresh.take(6) + dupItems.take(4),
            dupItems = dupItems
        )
    }
}