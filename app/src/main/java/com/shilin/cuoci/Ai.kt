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

    private const val DS_URL = "https://api.deepseek.com/chat/completions"

    /** 新版混元（hy4 / hy4-flash 等平台模型）走 TokenHub，广州站 */
    private const val TOKENHUB_URL = "https://tokenhub.tencentmaas.com/v1/chat/completions"

    /** 老版混元（hunyuan-lite / hunyuan-turbos-latest 这类自带 hunyuan- 前缀的模型）走老入口 */
    private const val HY_URL = "https://api.hunyuan.cloud.tencent.com/v1/chat/completions"

    const val DS_MODEL = "deepseek-chat"

    /** 默认用 hy4-flash：Hy4 系列最轻的一档，日常批量生成足够，便宜且快 */
    const val HY_MODEL_DEFAULT = "hy4-flash"

    /** 混元的模型名决定走哪个域名：hunyuan-* 走老入口，其余（hy4/hy3/平台模型）走 TokenHub */
    fun endpointName(ctx: Context): String {
        if (provider(ctx) != PROVIDER_HUNYUAN) return "api.deepseek.com"
        return if (model(ctx).startsWith("hunyuan-")) "api.hunyuan.cloud.tencent.com" else "tokenhub.tencentmaas.com"
    }

    fun provider(ctx: Context): Int = Prefs.provider(ctx)

    fun providerName(ctx: Context): String =
        if (provider(ctx) == PROVIDER_HUNYUAN) "腾讯混元" else "DeepSeek"

    fun model(ctx: Context): String =
        if (provider(ctx) == PROVIDER_HUNYUAN) Prefs.hunyuanModel(ctx) else DS_MODEL

    fun key(ctx: Context): String =
        if (provider(ctx) == PROVIDER_HUNYUAN) Prefs.hunyuanKey(ctx) else Prefs.apiKey(ctx)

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
        val k = key(ctx)
        if (k.isBlank()) {
            throw RuntimeException("还没填 API Key。设置里选好「DeepSeek / 腾讯混元」再填对应的 Key。")
        }
        val isHy = provider(ctx) == PROVIDER_HUNYUAN
        val url = when {
            !isHy -> DS_URL
            model(ctx).startsWith("hunyuan-") -> HY_URL
            else -> TOKENHUB_URL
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
            body.put("model", model(ctx))
            body.put("stream", false)
            body.put("temperature", temperature)
            body.put("max_tokens", maxTokens)

            // hy4 / hy3 这类 TokenHub 模型默认开着「深度思考」，推理内容会吃光 max_tokens，
            // 导致 content 为空。我们的任务都是结构化生成，直接关掉思考，省 token 也更快。
            if (isHy && !model(ctx).startsWith("hunyuan-")) {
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
        val content = choices.getJSONObject(0).optJSONObject("message")?.optString("content", "") ?: ""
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
                else "（DeepSeek：Key 无效或余额不足）"
            code == 402 ->
                if (isHy) "（TokenHub：这个模型服务没开通或额度不足，先去控制台开通 hy4-flash）" else ""
            code == 404 ->
                if (isHy) "（混元：模型名不对。TokenHub 用 hy4-flash / hy4 / hy3；老混元用 hunyuan-turbos-latest）" else ""
            code == 429 -> "（请求太频繁，等几秒再试）"
            else -> ""
        }
        return "HTTP " + code + "：" + msg + hint
    }

    /** 设置页「测试连接」用：只发一个极短请求 */
    fun test(ctx: Context): String =
        chat(ctx, null, "只回复两个字：可用", maxTokens = 20, temperature = 0.1, readTimeout = 30000)
            .replace("\n", " ")
            .take(40)
}
