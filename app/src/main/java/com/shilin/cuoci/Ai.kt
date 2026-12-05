package com.shilin.cuoci

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * 统一的 AI 调用层：DeepSeek 和 腾讯混元（Hy4 / TokenHub）都走 OpenAI 兼容的
 * /chat/completions，差别只在 base_url、model 名和 Key。所有生成器（例句/短文/近义词/
 * 派生词/易混词/补释义/写作干货/宠物聊天）都从这里走，换服务只要改设置，不用改代码。
 */
object Ai {

    const val PROVIDER_DEEPSEEK = 0
    const val PROVIDER_HUNYUAN = 1

    /** 第三方 / 自建 OpenAI 兼容接口：地址、模型名都自己填 */
    const val PROVIDER_CUSTOM = 2

    private const val DS_URL = "https://api.deepseek.com/chat/completions"

    /** 新版混元（hy4 / hy4-flash 等平台模型）走 TokenHub，广州站 */
    private const val TOKENHUB_URL = "https://tokenhub.tencentmaas.com/v1/chat/completions"

    /** 老版混元（hunyuan-lite / hunyuan-turbos-latest 这类自带 hunyuan- 前缀的模型）走老入口 */
    private const val HY_URL = "https://api.hunyuan.cloud.tencent.com/v1/chat/completions"

    const val DS_MODEL = "deepseek-chat"

    /** 默认用 hy4-flash：Hy4 系列最轻的一档，日常批量生成足够，便宜且快 */
    const val HY_MODEL_DEFAULT = "hy4-flash"

    /** 第三方接口没填模型名时的兜底提示名（多数中转站都有 gpt-4o-mini 这类别名） */
    const val CUSTOM_MODEL_DEFAULT = "gpt-4o-mini"

    /** 混元的模型名决定走哪个域名：hunyuan-* 走老入口，其余（hy4/hy3/平台模型）走 TokenHub */
    fun endpointName(ctx: Context): String {
        if (provider(ctx) == PROVIDER_CUSTOM) return host(ctx)
        if (provider(ctx) != PROVIDER_HUNYUAN) return "api.deepseek.com"
        return if (model(ctx).startsWith("hunyuan-")) "api.hunyuan.cloud.tencent.com" else "tokenhub.tencentmaas.com"
    }

    fun provider(ctx: Context): Int = Prefs.provider(ctx)

    fun providerName(ctx: Context): String = when (provider(ctx)) {
        PROVIDER_HUNYUAN -> "腾讯混元"
        PROVIDER_CUSTOM -> "自定义接口"
        else -> "DeepSeek"
    }

    fun model(ctx: Context): String = when (provider(ctx)) {
        PROVIDER_HUNYUAN -> Prefs.hunyuanModel(ctx)
        PROVIDER_CUSTOM -> Prefs.customModel(ctx)
        else -> DS_MODEL
    }

    fun key(ctx: Context): String = when (provider(ctx)) {
        PROVIDER_HUNYUAN -> Prefs.hunyuanKey(ctx)
        PROVIDER_CUSTOM -> Prefs.customKey(ctx)
        else -> Prefs.apiKey(ctx)
    }

    /** 自定义接口的 base：用户可能填 https://x.com、https://x.com/v1、https://x.com/v1/chat/completions 三种，统一成 /chat/completions */
    fun customUrl(ctx: Context): String {
        var b = Prefs.customBase(ctx).trim()
        if (b.isEmpty()) return ""
        if (!b.startsWith("http://") && !b.startsWith("https://")) b = "https://" + b
        b = b.trimEnd('/')
        if (b.endsWith("/chat/completions")) return b
        if (Regex(".*/v\\d+[a-z]?$").matches(b)) return b + "/chat/completions"
        return b + "/v1/chat/completions"
    }

    /** 设置页显示用：只留域名 */
    private fun host(ctx: Context): String {
        val u = customUrl(ctx)
        if (u.isEmpty()) return "还没填接口地址"
        return try {
            URL(u).host + "/v1"
        } catch (e: Exception) {
            u.removePrefix("https://").removePrefix("http://").substringBefore("/")
        }
    }

    fun available(ctx: Context): Boolean = key(ctx).isNotBlank()

    fun chat(
        ctx: Context,
        system: String?,
        user: String,
        maxTokens: Int = 600,
        temperature: Double = 0.7,
        readTimeout: Int = 120000
    ): String {
        val msgs = ArrayList<Pair<String, String>>()
        if (!system.isNullOrBlank()) msgs.add("system" to system)
        msgs.add("user" to user)
        return chatMessages(ctx, msgs, maxTokens, temperature, readTimeout)
    }

    /** 多轮对话（宠物聊天要用），msgs 为 role to content */
    fun chatMessages(
        ctx: Context,
        msgs: List<Pair<String, String>>,
        maxTokens: Int = 600,
        temperature: Double = 0.7,
        readTimeout: Int = 120000
    ): String {
        val chain = fallbackChain(ctx)
        if (chain.isEmpty()) {
            throw RuntimeException("还没填 API Key。设置里选好服务商（DeepSeek / 腾讯混元 / 自定义接口）再填对应的 Key。")
        }
        val errs = StringBuilder()
        for ((i, p) in chain.withIndex()) {
            try {
                val out = sendOnce(ctx, p, msgs, maxTokens, temperature, readTimeout)
                lastUsed = p
                return out
            } catch (e: Exception) {
                // 换下一家之前先记下这一家为什么失败，全部失败时一起报出来
                if (errs.isNotEmpty()) errs.append("\n")
                errs.append(label(p)).append("：").append(e.message ?: "请求失败")
                if (i == chain.size - 1) break
            }
        }
        throw RuntimeException(errs.toString())
    }

    /** 上一次实际成功的服务商，给界面做提示用 */
    var lastUsed: Int = -1
        private set

    fun label(p: Int): String = when (p) {
        PROVIDER_HUNYUAN -> "腾讯混元"
        PROVIDER_CUSTOM -> "自定义接口"
        else -> "DeepSeek"
    }

    /**
     * 实际要试的服务商顺序。
     * 默认策略：选了「自定义接口」就先烧它（免费额度），用完了/挂了自动降级到混元、再降到 DeepSeek。
     * 其他情况就只用当前选中的那一家；想关掉降级去设置里关「用完自动换下一家」。
     */
    fun fallbackChain(ctx: Context): List<Int> {
        val primary = provider(ctx)
        if (primary != PROVIDER_CUSTOM || !Prefs.autoFallback(ctx)) {
            return if (keyOf(ctx, primary).isNotBlank()) listOf(primary) else emptyList()
        }
        val out = ArrayList<Int>()
        for (p in intArrayOf(PROVIDER_CUSTOM, PROVIDER_HUNYUAN, PROVIDER_DEEPSEEK)) {
            if (keyOf(ctx, p).isNotBlank()) out.add(p)
        }
        return out
    }

    private fun keyOf(ctx: Context, p: Int): String = when (p) {
        PROVIDER_HUNYUAN -> Prefs.hunyuanKey(ctx)
        PROVIDER_CUSTOM -> Prefs.customKey(ctx)
        else -> Prefs.apiKey(ctx)
    }

    private fun modelOf(ctx: Context, p: Int): String = when (p) {
        PROVIDER_HUNYUAN -> Prefs.hunyuanModel(ctx)
        PROVIDER_CUSTOM -> Prefs.customModel(ctx)
        else -> DS_MODEL
    }

    private fun urlOf(ctx: Context, p: Int, model: String): String = when (p) {
        PROVIDER_CUSTOM -> customUrl(ctx).ifBlank { "" }
        PROVIDER_HUNYUAN -> if (model.startsWith("hunyuan-")) HY_URL else TOKENHUB_URL
        else -> DS_URL
    }

    /** 真正发一次请求 */
    private fun sendOnce(
        ctx: Context,
        p: Int,
        msgs: List<Pair<String, String>>,
        maxTokens: Int,
        temperature: Double,
        readTimeout: Int,
        modelOverride: String? = null
    ): String {
        val k = keyOf(ctx, p)
        val model = modelOverride ?: modelOf(ctx, p)
        val isHy = p == PROVIDER_HUNYUAN
        val url = urlOf(ctx, p, model)
        if (p == PROVIDER_CUSTOM && url.isBlank()) {
            throw RuntimeException("还没填接口地址（设置里「自定义接口」那一栏，填到 /v1 这一级）")
        }
        val text: String
        val code: Int
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 20000
            conn.readTimeout = readTimeout
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer " + k)

            val body = JSONObject()
            body.put("model", model)
            body.put("stream", false)
            body.put("temperature", temperature)
            body.put("max_tokens", maxTokens)

            // hy4 / hy3 这类 TokenHub 自家模型默认开着「深度思考」，推理内容会吃光 max_tokens，
            // 导致 content 为空。我们的任务都是结构化生成，直接关掉思考，省 token 也更快。
            // 注意只对 hy 系发这个字段：glm / minimax / step / kimi 收到它直接 400。
            if (isHy && needsThinkingOff(model)) {
                body.put("thinking", JSONObject().put("type", "disabled"))
            }

            val arr = JSONArray()
            for ((role, content) in msgs) {
                arr.put(JSONObject().put("role", role).put("content", content))
            }
            body.put("messages", arr)

            val writer = OutputStreamWriter(conn.outputStream, Charsets.UTF_8)
            writer.write(body.toString())
            writer.flush()
            writer.close()

            code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        } catch (e: IOException) {
            // 断网、DNS 解析不到、超时都会走到这里
            throw RuntimeException("网络连不上：" + (e.message ?: "请求失败") + "\n检查手机网络（或把 Wi-Fi 的 DNS 换成 223.5.5.5）后重试。")
        }
        if (code !in 200..299) {
            throw RuntimeException(describeError(code, text, isHy))
        }

        val root = JSONObject(text)
        val choices = root.optJSONArray("choices")
            ?: throw RuntimeException("返回里没有 choices，可能是该模型不支持这个接口")
        if (choices.length() == 0) throw RuntimeException("返回里没有内容")
        val content = stripThink(choices.getJSONObject(0).optJSONObject("message")?.optString("content", "") ?: "")
        val finish = choices.getJSONObject(0).optString("finish_reason", "")
        if (finish == "length") {
            throw RuntimeException(
                "输出被长度截断：模型写到一半就停了。套题题量大，建议分开只生成「长篇阅读」或「仔细阅读」，或重试一次。"
            )
        }
        if (content.isBlank()) {
            val reasoning = choices.getJSONObject(0).optJSONObject("message")?.optString("reasoning_content", "") ?: ""
            if (reasoning.isNotBlank()) {
                throw RuntimeException(
                    "模型把 token 全用在思考上了，没给出正文。\n" +
                        "如果是 hy4 系模型，确认请求里带了 \"thinking\":{\"type\":\"disabled\"}；" +
                        "或者把 max_tokens 调大（≥2000）再试。"
                )
            }
            throw RuntimeException("模型返回了空内容")
        }
        return content.trim()
    }

    /**
     * 有些模型（minimax-m3 这类）把思考过程直接写进 content，形如 <think>…</think>可用。
     * 不剥掉的话，短文、例句、JSON 里都会混进一段英文推理，很脏。
     */
    private fun stripThink(s: String): String =
        s.replace(Regex("(?is)<think>.*?</think>"), "").replace(Regex("(?is)^\\s*</think>"), "").trim()

    /** 把各家的错误 JSON 翻成一句人话 */
    private fun describeError(code: Int, body: String, isHy: Boolean): String {
        var msg = body.take(160)
        try {
            val o = JSONObject(body)
            val e = o.optJSONObject("error")
            val m = e?.optString("message", "") ?: ""
            if (m.isNotBlank()) msg = m
            else if (o.optString("message", "").isNotBlank()) msg = o.optString("message")
        } catch (e: Exception) {
        }
        val hint = when {
            code == 401 || code == 403 ->
                if (isHy) "（混元：Key 要在控制台创建，且 Key 与站点地域要一致——广州站和新加坡站的 Key 不通用）"
                else "（Key 无效、额度用完，或这个 Key 不能用当前模型分组）"
            code == 402 ->
                if (isHy) "（TokenHub：这个模型服务没开通或额度不足，先去控制台开通 hy4-flash）" else "（余额不足）"
            code == 404 ->
                if (isHy) "（混元：模型名不对。TokenHub 用 hy4-flash / hy4 / hy3；老混元用 hunyuan-turbos-latest）"
                else "（接口地址或模型名不对：地址填到 https://域名/v1，模型名去站点「模型列表」里抄）"
            code == 429 -> "（请求太频繁，等几秒再试）"
            else -> ""
        }
        return "HTTP " + code + "：" + msg + hint
    }

    /**
     * 拉取当前服务商支持的模型名（GET {base}/v1/models），用于设置页「拉取模型名」按钮。
     * v3.1：混元/TokenHub 也能拉（它一个 Key 下面挂了 159 个模型，聊天类只是其中一部分），
     * 并且把画图、视频、3D、语音、向量这些非聊天模型滤掉——它们在 App 里选不了，混进列表只会干扰。
     */
    fun listModels(ctx: Context): List<String> {
        val k = key(ctx)
        if (k.isBlank()) throw RuntimeException("先填 Key 再拉取")
        val base = when (provider(ctx)) {
            PROVIDER_HUNYUAN -> "https://tokenhub.tencentmaas.com/v1"
            PROVIDER_CUSTOM -> customUrl(ctx).removeSuffix("/chat/completions")
            else -> "https://api.deepseek.com/v1"
        }
        if (base.isBlank()) throw RuntimeException("先填接口地址")
        val text: String
        val code: Int
        try {
            val conn = URL(base + "/models").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Authorization", "Bearer " + k)
            code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        } catch (e: IOException) {
            throw RuntimeException("网络连不上：" + (e.message ?: "请求失败"))
        }
        if (code !in 200..299) throw RuntimeException("HTTP " + code + "：" + text.take(200))
        val root = JSONObject(text)
        val arr = root.optJSONArray("data") ?: throw RuntimeException("返回里没有 data 数组：" + text.take(160))
        val all = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val id = arr.optJSONObject(i)?.optString("id", "") ?: ""
            if (id.isNotBlank()) all.add(id)
        }
        // 自定义接口可能本来就是只做聊天的中转站，滤太狠会把人家的模型名滤没，所以只对混元过滤
        if (provider(ctx) != PROVIDER_HUNYUAN) return all
        val chat = all.filter { isChatModel(it) }
        val rec = chat.filter { isRecommended(it) }
        return (rec + chat.filterNot { isRecommended(it) }).distinct()
    }

    /** TokenHub 上哪些是能对话的模型：按名字里的非聊天关键词排除（画图/视频/3D/语音/向量） */
    fun isChatModel(id: String): Boolean {
        val s = id.lowercase()
        val bad = listOf(
            "video", "image", "asr", "tts", "speech", "music", "voice", "dubbing", "simulmt",
            "embedding", "3d", "polygen", "retopo", "rigging", "texture", "-uv", "motion",
            "format", "component", "panorama", "scene", "previs", "vega", "nomas", "role",
            "hidream", "seedream", "kling", "vidu", "pixverse", "tripo", "miora", "hi3d",
            "mureka", "indextts", "tenlai", "wand", "hy-mt", "mt2", "smartsegment", "speech"
        )
        return bad.none { s.contains(it) }
    }

    /** 推荐优先：这几个在四六级生成任务上实测可用、性价比合适 */
    fun isRecommended(id: String): Boolean {
        val s = id.lowercase()
        return s == "hy4" || s == "hy4-flash" || s == "hy3" || s == "hy4-preview" ||
            s.startsWith("glm-5") || s.startsWith("deepseek/") || s.startsWith("deepseek-v4") ||
            s.startsWith("minimax-m") || s.startsWith("step-") || s.startsWith("kimi-k")
    }

    /**
     * 只有混元自家的 hy 系模型需要显式关「深度思考」。
     * 别的模型（glm / minimax / step / kimi / deepseek）带上这个字段会被服务端直接 400。
     */
    private fun needsThinkingOff(model: String): Boolean {
        val s = model.lowercase()
        return s.startsWith("hy4") || s.startsWith("hy3")
    }

    /** 设置页「测试连接」用：只发一个极短请求。思考型模型会先思考，token 给少了会空返回，所以给 400 */
    fun test(ctx: Context): String =
        chat(ctx, null, "只回复两个字：可用", maxTokens = 400, temperature = 0.1, readTimeout = 60000)
            .replace("\n", " ")
            .take(40)

    /** 拉不到模型列表时，测这几个常用的（v3.2 连通性检测的兜底清单） */
    val FALLBACK_MODELS = listOf(
        "hy4", "hy4-flash", "hy3", "glm-5.4", "deepseek/deepseek-flash",
        "minimax-m4", "step-5", "kimi-k3.1-pro"
    )

    /** 一个模型的探活结果：能不能用、多久、不能用的原因 */
    class Probe(val model: String, val ok: Boolean, val ms: Long, val note: String)

    /**
     * 给指定模型发一个极小请求，看它到底能不能用。
     * max_tokens 给 500：glm-5.x / minimax 这类会先思考几百字，给少了正文就空了，会误判成“不能用”。
     */
    fun probeOne(ctx: Context, p: Int, model: String): Probe {
        val t0 = System.currentTimeMillis()
        return try {
            val out = sendOnce(
                ctx, p,
                listOf("user" to "只回复两个字：可用"),
                maxTokens = 500, temperature = 0.1, readTimeout = 90000,
                modelOverride = model
            )
            val ms = System.currentTimeMillis() - t0
            if (out.isBlank()) Probe(model, false, ms, "返回空内容") else Probe(model, true, ms, out.take(12))
        } catch (e: Exception) {
            val ms = System.currentTimeMillis() - t0
            Probe(model, false, ms, shortErr(e.message ?: "请求失败"))
        }
    }

    /** 错误信息压成一行，列表里放得下 */
    private fun shortErr(s: String): String {
        val one = s.replace("\n", " ").trim()
        return if (one.length > 42) one.take(42) + "…" else one
    }

    /** 把测出来的模型设成当前服务商正在用的那个 */
    fun applyModel(ctx: Context, p: Int, model: String) {
        when (p) {
            PROVIDER_HUNYUAN -> Prefs.setHunyuanModel(ctx, model)
            PROVIDER_CUSTOM -> Prefs.setCustomModel(ctx, model)
        }
    }
}
