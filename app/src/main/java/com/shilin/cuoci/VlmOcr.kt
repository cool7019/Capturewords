package com.shilin.cuoci

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * 图片识别 · 云端 VLM（v3.18）：把截图 / 试卷照片直接交给支持视觉的大模型转写文字。
 *
 * 定位：
 *  - 配好开关、Key、接口地址、模型名后，图片识别**优先**走这里；
 *  - 没开 / 没填 Key / 断网 / 非 2xx / 返回空，调用方自动回落本地离线引擎（ML Kit 英文 + Tesseract 中英混排）；
 *  - 走 OpenAI 兼容的 `/chat/completions`，图片以 `data:image/jpeg;base64,...` 放在 content 数组里，
 *    只要是支持视觉的兼容站（GPT-4o / Qwen-VL / 混元视觉 / 中转站聚合模型等）都能接。
 *
 * 与 [Ai] 的区别：Ai 只做纯文本多轮对话；这里专门发「图 + 转写指令」，不共享文本生成的服务商选择。
 */
object VlmOcr {

    private const val MAX_SIDE = 1600
    private const val JPEG_QUALITY = 80
    private const val MAX_IMAGE_BYTES = 1_000_000
    private const val SECOND_SIDE = 1200
    private const val SECOND_QUALITY = 60

    /** 主模型不可用（没开通 / 名字写错 / 4xx）时自动换这个再试一次（较慢但稳）。 */
    private const val FALLBACK_MODEL = "hunyuan-t1-vision-20250916"

    private val PROMPT =
        "逐字转写这张图片里的全部文字，按原图行顺序输出，保留换行。" +
            "不要翻译、不要解释、不要补全题目、不要加额外说明。" +
            "如果是单词表，每行一个词；如果是试卷，保留题号（如 47.）、题干和 A/B/C/D 选项的原始顺序，一个选项一行。"

    /** 是否具备走云端识别的条件：开关打开且 Key 已填。 */
    fun available(ctx: Context): Boolean =
        Prefs.vlmOn(ctx) && Prefs.vlmKey(ctx).isNotBlank()

    /** 带着 HTTP 状态码的失败，便于判断「换个模型再试」还是「Key / 网络问题直接回落」。 */
    private class VlmHttp(val code: Int, msg: String) : RuntimeException(msg)

    /**
     * 识别一张位图，返回转写文本；任何问题都抛 [RuntimeException]，由上层回落离线引擎。
     * 调用方必须在后台线程调用。
     *
     * v3.21：主模型报「模型不存在 / 没开通」这类 4xx 时，自动换 [FALLBACK_MODEL] 再试一次，
     * 少一次「云端明明能用却因为名字写错整张图回落离线」的损失。
     */
    fun recognize(ctx: Context, bitmap: Bitmap): String {
        val key = Prefs.vlmKey(ctx)
        val model = Prefs.vlmModel(ctx).trim()
        if (key.isBlank()) throw RuntimeException("还没填 VLM API Key")
        if (model.isBlank()) throw RuntimeException("还没填 VLM 模型名（如 hy-vision-2.0-instruct）")
        val url = chatUrl(Prefs.vlmBase(ctx))
        if (url.isBlank()) throw RuntimeException("还没填 VLM 接口地址（到 /v1 这一级）")

        val dataUrl = "data:image/jpeg;base64," + encodeJpeg(bitmap)

        try {
            return call(url, key, model, dataUrl)
        } catch (e: VlmHttp) {
            // 400 模型名不存在 / 402 该模型没开通 / 404 服务不存在；200 但空内容或无 choices：
            // 换一个模型有意义（不同模型正文位置 / 输出格式不同）。
            // 401 / 403 是 Key 的问题，换模型没用，直接回落离线引擎。
            val swap = e.code == 400 || e.code == 402 || e.code == 404 || e.code == 200
            if (!swap || model == FALLBACK_MODEL) throw RuntimeException(e.message ?: "请求失败")
            LogStore.add("VLM", "主模型 $model 失败（HTTP " + e.code + "），改用 $FALLBACK_MODEL 重试")
            try {
                return call(url, key, FALLBACK_MODEL, dataUrl)
            } catch (e2: VlmHttp) {
                throw RuntimeException(e2.message ?: "请求失败")
            }
        }
    }

    /** 发一次真实的 /chat/completions（v3.30 提到 internal 供单测直连本地最小服务）。 */
    internal fun call(url: String, key: String, model: String, dataUrl: String): String {
        val body = JSONObject()
        body.put("model", model)
        body.put("stream", false)
        body.put("temperature", 0.1)
        body.put("max_tokens", 1600)

        val content = JSONArray()
        content.put(JSONObject().put("type", "text").put("text", PROMPT))
        content.put(
            JSONObject().put("type", "image_url").put(
                "image_url", JSONObject().put("url", dataUrl)
            )
        )
        val msg = JSONObject().put("role", "user").put("content", content)
        body.put("messages", JSONArray().put(msg))

        val text: String
        val code: Int
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 20000
            conn.readTimeout = 120000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer " + key)

            val writer = OutputStreamWriter(conn.outputStream, Charsets.UTF_8)
            writer.write(body.toString())
            writer.flush()
            writer.close()

            code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        } catch (e: IOException) {
            throw RuntimeException("网络连不上：" + (e.message ?: "请求失败"))
        }

        if (code !in 200..299) throw VlmHttp(code, describeError(code, text))

        val root = JSONObject(text)
        val choices = root.optJSONArray("choices")
        if (choices == null || choices.length() == 0) {
            LogStore.add("VLM", "返回无 choices，原始报文：" + text.take(300))
            throw VlmHttp(200, "返回里没有 choices，可能是该模型不支持视觉输入")
        }
        val message = choices.getJSONObject(0).optJSONObject("message")
        val contentText = extractContent(message)
        if (contentText.isBlank()) {
            // 200 但没取出正文：把原始报文落日志，下次能直接看出是拒答、字段错位还是数组结构
            LogStore.add("VLM", "返回空内容，原始报文：" + text.take(300))
            throw VlmHttp(200, "VLM 返回了空内容")
        }
        return contentText.trim()
    }

    /**
     * 从 message 里抽正文，兼容三种返回：
     *  - content 是字符串（OpenAI / 混元视觉标准格式）；
     *  - content 是多段数组（[{'type':'text','text':...}, ...]）；
     *  - 正文落在 reasoning_content（部分推理模型把答案写在思考段）。
     * 顺手剥掉 <think>/<answer> 这类包裹标签。
     */
    private fun extractContent(message: JSONObject?): String {
        if (message == null) return ""
        val c = message.opt("content")
        val sb = StringBuilder()
        when (c) {
            is JSONArray -> {
                for (i in 0 until c.length()) {
                    val seg = c.optJSONObject(i) ?: continue
                    val t = seg.optString("text", "")
                    if (t.isNotBlank()) sb.append(t).append('\n')
                }
            }
            is String -> if (c.isNotBlank()) sb.append(c)
            else -> {}
        }
        if (sb.toString().isBlank()) {
            sb.append(message.optString("reasoning_content", ""))
        }
        return stripTags(sb.toString())
    }

    /** 剥掉模型常见包裹标签：<think>…</think>、<answer>…</answer>。 */
    private fun stripTags(s: String): String =
        s.replace(Regex("(?is)<think>.*?</think>"), "")
            .replace(Regex("(?is)<answer>"), "")
            .replace(Regex("(?is)</answer>"), "")
            .trim()

    /** 把用户填的 base 统一成 /chat/completions；留空返回空串。 */
    private fun chatUrl(base: String): String {
        var b = base.trim()
        if (b.isEmpty()) return ""
        if (!b.startsWith("http://") && !b.startsWith("https://")) b = "https://" + b
        b = b.trimEnd('/')
        if (b.endsWith("/chat/completions")) return b
        if (Regex(".*/v\\d+[a-z]?$").matches(b)) return b + "/chat/completions"
        return b + "/v1/chat/completions"
    }

    /** 等比缩到长边 ≤ MAX_SIDE，JPEG 编码成 base64；原图超体积再降分辨率 / 质量压一次，控制请求体大小。 */
    private fun encodeJpeg(src: Bitmap): String {
        val w = src.width
        val h = src.height
        val longSide = maxOf(w, h)
        var owned: Bitmap? = null
        var cur: Bitmap = if (longSide > MAX_SIDE) {
            val scale = MAX_SIDE.toFloat() / longSide
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(src, nw, nh, true).also { owned = it }
        } else src

        var out = java.io.ByteArrayOutputStream()
        cur.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)

        // 超体积兜底：再降一档分辨率与质量，避免整页高清图把请求体撑到被网关拒
        if (out.size() > MAX_IMAGE_BYTES) {
            val l2 = maxOf(cur.width, cur.height)
            if (l2 > SECOND_SIDE) {
                val s = SECOND_SIDE.toFloat() / l2
                val b2 = Bitmap.createScaledBitmap(
                    cur, (cur.width * s).toInt().coerceAtLeast(1),
                    (cur.height * s).toInt().coerceAtLeast(1), true
                )
                owned?.recycle()
                owned = b2
                cur = b2
            }
            out = java.io.ByteArrayOutputStream()
            cur.compress(Bitmap.CompressFormat.JPEG, SECOND_QUALITY, out)
        }

        owned?.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun describeError(code: Int, body: String): String {
        var msg = body.take(160)
        try {
            val o = JSONObject(body)
            val e = o.optJSONObject("error")
            val m = e?.optString("message", "") ?: ""
            if (m.isNotBlank()) msg = m
            else if (o.optString("message", "").isNotBlank()) msg = o.optString("message")
        } catch (_: Exception) {
        }
        val hint = when {
            code == 401 -> "（Key 签名校验失败：Key 复制不全 / 带空格 / 不是本平台的 Key；模型有没有开通不影响这一步。自填 Key 无效可在设置页「恢复出厂内置」）"
            code == 403 -> "（Key 有效但没权限：没开通该视觉模型，或 Key 无此模型额度）"
            code == 402 -> "（额度不足 / 该视觉模型没开通，先去控制台开通或换模型）"
            code == 404 -> "（接口地址或模型名不对：地址填到 /v1，模型名用站点模型列表里的视觉模型）"
            code == 429 -> "（请求太频繁，等几秒再试）"
            else -> ""
        }
        return "HTTP " + code + "：" + msg + hint
    }
}
