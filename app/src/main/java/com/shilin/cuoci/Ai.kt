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
        // 自定义接口一般指向局域网 / Tailscale / 自己电脑，地址不通就该几秒内报错；
        // 干等 20 秒只会让人以为 App 卡死。公网服务给 15 秒（跨境 TLS 握手偶尔慢）。
        val ct = if (p == PROVIDER_CUSTOM) 6000 else 15000
        return postChat(url, k, model, msgs, maxTokens, temperature, readTimeout, isHy, ct)
    }

    /**
     * 一次 OpenAI 兼容调用，**完全不依赖 Context**（v3.28 抽出来）。
     *
     * 为什么值得单独抽：真机/模拟器都拿不到的环境里，只有把「拼请求体 → 发 HTTP → 解析 choices」
     * 这段变成纯 JVM 可调用的函数，才能用本地 mock 服务端到端验证「请求格式对不对、鉴权头带没带、
     * 返回怎么解析」。UI 之外的所有环节因此都能在 CI 里跑。
     */
    fun postChat(
        url: String,
        key: String,
        model: String,
        msgs: List<Pair<String, String>>,
        maxTokens: Int,
        temperature: Double,
        readTimeout: Int,
        isHy: Boolean,
        connectTimeout: Int = 15000
    ): String {
        val text: String
        val code: Int
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = connectTimeout
            conn.readTimeout = readTimeout
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer " + key)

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
            // 断网、DNS 解析不到、超时都会走到这里；拆开说清楚卡在哪一层（v3.28）
            throw RuntimeException(netError(e, url))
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

    /**
     * 把 IOException 拆成「卡在哪一层」（v3.28）。
     * 之前所有网络异常都压成一句「网络连不上」，用户只能靠外部工具定位；现在按异常类型分出
     * DNS / TCP 握手被拒 / TCP 超时 / 读超时 / 路由不可达，并对私有网段给出针对性建议。
     */
    fun netError(e: IOException, url: String): String {
        val u = try { URL(url) } catch (x: Exception) { null }
        val host = u?.host ?: ""
        val port = when {
            u == null -> 0
            u.port > 0 -> u.port
            u.protocol == "https" -> 443
            else -> 80
        }
        val raw = e.message ?: e.javaClass.simpleName
        val stage: String
        val tip: String
        when (e) {
            is java.net.UnknownHostException -> {
                stage = "域名解析失败（DNS 这一层就没过）"
                tip = "「$host」解析不到 IP。自建域名检查拼写；手机换 Wi-Fi，或把 DNS 改成 223.5.5.5 再试。"
            }
            is java.net.ConnectException -> {
                stage = "TCP 握手被拒（$host:$port）"
                tip = "对端回了 RST：服务没启动、只监听了 127.0.0.1，或被防火墙 REJECT。" + connectTip(host)
            }
            is java.net.NoRouteToHostException -> {
                stage = "没有到 $host 的路由"
                tip = "这个地址不在手机当前能到达的网络里。" + connectTip(host)
            }
            is java.net.SocketTimeoutException -> {
                val isConnect = raw.contains("connect", true)
                stage = if (isConnect) "TCP 连接超时（$host:$port 三次握手没回应）"
                else "已连上，但服务没在时限内回包（读超时）"
                tip = if (isConnect) connectTip(host)
                else "端口通了、请求也发出去了，但服务端迟迟不返回：模型太大、排队，或网关在转圈。把模型换成小一号的再试。"
            }
            else -> {
                stage = "网络异常"
                tip = "原始错误：" + raw
            }
        }
        return "网络连不上：$stage\n目标：$url\n$tip\n原始错误：$raw"
    }

    /** 按 host 给出具体的排查方向：私有段/Tailscale/模拟器/本机，处理方式完全不同 */
    fun connectTip(host: String): String {
        val h = host.trim()
        val isTailscale = h.startsWith("100.") &&
            (h.split(".").getOrNull(1)?.toIntOrNull() ?: -1) in 64..127
        return when {
            isTailscale ->
                "100.64.0.0/10 是运营商 NAT / Tailscale 的私有段，不是公网地址：手机必须装 Tailscale 并登录同一账号，" +
                    "对端设备要在 tailnet 里在线（tailscale status 显示 active）；手机同时开别的 VPN/代理会把 Tailscale 挤掉。"
            h == "10.0.2.2" ->
                "10.0.2.2 是模拟器访问宿主机的固定地址：确认电脑上服务在跑、端口对得上、监听的是 0.0.0.0。"
            h == "127.0.0.1" || h == "localhost" ->
                "127.0.0.1 指手机自己。服务跑在电脑上时，模拟器用 10.0.2.2，真机用电脑的局域网 IP。"
            h.startsWith("192.168.") || h.startsWith("10.") ->
                "这是局域网地址：手机和服务器要在同一个 Wi-Fi，路由器没开 AP 隔离，服务监听 0.0.0.0 而不是 127.0.0.1。"
            Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\.").containsMatchIn(h) ->
                "这是局域网地址（172.16–31）：手机和服务器要在同一个 Wi-Fi，服务监听 0.0.0.0。"
            else ->
                "地址在网络上不可达：服务没起、防火墙拦了，或者这个 IP 已经变了。"
        }
    }

    /** TCP 连通性自检结果 */
    class Diag(val ok: Boolean, val ms: Long, val stage: String, val detail: String)

    /**
     * 只做一次 TCP 握手，专门判断「地址 + 端口」这一层。
     * 和 sendOnce 分开是有意的：HTTP 请求失败时，用户分不清是网络不通还是 Key/模型不对，
     * 先量出 TCP 这一层，结论立刻明确（也和用户自己用外部工具测出来的结果对得上）。
     */
    fun probeTcp(url: String, timeoutMs: Int = 3500): Diag {
        val u = try { URL(url) } catch (e: Exception) { return Diag(false, 0, "地址不合法", url) }
        val host = u.host ?: return Diag(false, 0, "地址里没有主机名", url)
        val port = if (u.port > 0) u.port else if (u.protocol == "https") 443 else 80
        val t0 = System.currentTimeMillis()
        return try {
            val s = java.net.Socket()
            try {
                s.connect(java.net.InetSocketAddress(host, port), timeoutMs)
            } finally {
                try { s.close() } catch (x: Exception) {}
            }
            val ms = System.currentTimeMillis() - t0
            Diag(true, ms, "TCP 通：$host:$port（${ms}ms 握手完成）", "端口这一层没问题，失败就出在 HTTP 路径 / Key / 模型名上。")
        } catch (e: Exception) {
            val ms = System.currentTimeMillis() - t0
            Diag(
                false, ms,
                "TCP 不通：$host:$port（${ms}ms 内没握手）",
                connectTip(host) + "\n原始错误：" + (e.message ?: e.javaClass.simpleName)
            )
        }
    }

    /** 设置页「网络自检」：一次性列出服务商 / 地址 / Key 长度 / TCP 结论 */
    fun diag(ctx: Context): String {
        val p = provider(ctx)
        val url = urlOf(ctx, p, modelOf(ctx, p))
        if (url.isBlank()) return "还没填接口地址。设置里「自定义接口」那一栏填到 /v1 这一级。"
        val key = keyOf(ctx, p)
        val d = probeTcp(url)
        val sb = StringBuilder()
        sb.append("服务商：").append(label(p)).append("\n")
        sb.append("地址：").append(url).append("\n")
        sb.append("模型：").append(modelOf(ctx, p)).append("\n")
        sb.append("Key：").append(if (key.isBlank()) "未填" else "已填（" + key.length + " 位）").append("\n")
        sb.append("————————\n")
        sb.append(if (d.ok) "✓ " else "✗ ").append(d.stage).append("\n")
        sb.append(d.detail)
        if (d.ok) sb.append("\n\nTCP 既然通了，再点「测试连接」看 HTTP 层：404 是路径错，401/403 是 Key 错，读超时是模型太慢。")
        return sb.toString()
    }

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
            throw RuntimeException(netError(e, base + "/models"))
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
