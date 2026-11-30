package com.shilin.cuoci

import org.json.JSONArray
import org.json.JSONObject

/**
 * 现场生成写作干货（DeepSeek / 腾讯混元 都行，走统一 Ai）。
 */
object StudyGen {

    data class Essay(val topic: String, val structure: String, val essay: String, val highlights: String)

    fun genReplacements(ctx: android.content.Context): List<StudyContent.Rep> {
        val prompt = "请给出 10 组英语四六级/考研写作的高分替换词，要实用、不要重复常见套路。\n" +
            "只输出一个 JSON 数组，不要任何解释，格式：\n" +
            "[{\"k\":\"普通表达（英文）\",\"kc\":\"中文意思\",\"v\":[\"高级替换1\",\"高级替换2\"],\"vc\":\"替换词的中文意思\"}]\n" +
            "注意 v 是字符串数组，2-3 个即可。"
        val arr = askJson(ctx, prompt)
        val out = ArrayList<StudyContent.Rep>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val k = o.optString("k", "")
            if (k.isEmpty()) continue
            val vArr = o.optJSONArray("v")
            val vals = if (vArr != null) {
                val t = ArrayList<String>()
                for (j in 0 until vArr.length()) t.add(vArr.getString(j))
                t.joinToString(" / ")
            } else {
                o.optString("v", "")
            }
            out.add(
                StudyContent.Rep(
                    k,
                    o.optString("kc", "").replace("*", ""),
                    vals.replace("*", ""),
                    o.optString("vc", "").replace("*", "")
                )
            )
        }
        return out
    }

    fun genPatterns(ctx: android.content.Context): List<StudyContent.Pat> {
        val prompt = "请给出 8 个英语四六级/考研写作的万能句型，覆盖开头、主体、结尾。\n" +
            "只输出一个 JSON 数组，不要任何解释，格式：\n" +
            "[{\"tag\":\"开头/主体/结尾之一\",\"e\":\"英文句子（用 ... 占位）\",\"c\":\"中文翻译\"}]"
        val arr = askJson(ctx, prompt)
        val out = ArrayList<StudyContent.Pat>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val e = o.optString("e", "").replace("*", "")
            if (e.isEmpty()) continue
            out.add(StudyContent.Pat(o.optString("tag", "句型"), e, o.optString("c", "").replace("*", "")))
        }
        return out
    }

    /**
     * 范文要融入的错词：先取反复错的（count ≥ 2），不足补今天的，
     * 再不足就从最近 7 天的记录里按时间倒序补，最多 10 个。
     * 十个以上塞进 150-180 词会显得刻意，反而读起来不像范文。
     */
    fun seedWords(limit: Int = 10): List<String> {
        val out = LinkedHashSet<String>()
        val high = WordStore.highFrequency().sortedByDescending { it.count }
        for (s in high) {
            if (out.size >= limit) break
            out.add(s.word)
        }
        for (r in WordStore.today()) {
            if (out.size >= limit) break
            out.add(r.word)
        }
        for (day in WordStore.days().take(7)) {
            for (r in WordStore.of(day)) {
                if (out.size >= limit) break
                out.add(r.word)
            }
        }
        return out.toList()
    }

    fun genEssay(ctx: android.content.Context, topic: String): Essay {
        val seed = seedWords()
        val extra = if (seed.isEmpty()) "" else
            "\n另外，请把下面这些「这个学生自己记不住的词」自然地融进范文——每个至少出现一次，可以用词形变化，" +
                "必须服务于行文，不能为了塞词而写成生硬句子；实在和题材冲突的词可以不用，但要尽量覆盖：\n" +
                seed.joinToString(", ") + "\n"
        val prompt = "请围绕「$topic」这个题材，写一篇英语四六级水平的考场范文。\n" +
            "要求：150-180 词，结构清晰（现象/观点 → 分析原因或论证 → 结论建议）。\n" +
            extra +
            "只输出一个 JSON 对象，不要任何解释，格式：\n" +
            "{\"structure\":\"用三行概括三段各写什么\",\"essay\":\"英文范文正文\",\"highlights\":\"2-3 句可直接背的高分句型，每个后面用括号注明中文\"}"
        val obj = askObject(ctx, prompt, 1100)
        return Essay(
            topic,
            obj.optString("structure", "").replace("*", ""),
            obj.optString("essay", "").replace("*", ""),
            obj.optString("highlights", "").replace("*", "")
        )
    }

    // ---------- 通用请求 ----------

    private fun askJson(ctx: android.content.Context, prompt: String, maxTokens: Int = 650): JSONArray {
        val content = Ai.chat(ctx, null, prompt, maxTokens = maxTokens, temperature = 1.0, readTimeout = 90000)
        val s = content.indexOf('[')
        val e = content.lastIndexOf(']')
        if (s < 0 || e <= s) throw RuntimeException("返回格式不对")
        return JSONArray(content.substring(s, e + 1))
    }

    private fun askObject(ctx: android.content.Context, prompt: String, maxTokens: Int = 850): JSONObject {
        val content = Ai.chat(ctx, null, prompt, maxTokens = maxTokens, temperature = 1.0, readTimeout = 90000)
        val s = content.indexOf('{')
        val e = content.lastIndexOf('}')
        if (s < 0 || e <= s) throw RuntimeException("返回格式不对")
        return JSONObject(content.substring(s, e + 1))
    }
}
