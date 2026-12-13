package com.shilin.cuoci

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.Executors

/**
 * 云端 VLM 的端到端验证（v3.30）。
 *
 * 背景：用户反馈「明明有云端 VLM，感觉跟没有差不多」。复盘发现两个真问题——
 * 一是老版本只要点过一次开关就永久写死 vlm_on=false，带出厂 Key 的新版本也不会自动开；
 * 二是 [ImageOcr] 里 catch 之后什么都不记，云端失败静默回落离线，用户没有任何依据判断。
 *
 * 这里不测 UI，只测最容易出错的传输层：请求体字段、鉴权头、200 解析、401 文案、
 * 空内容与非 JSON 的处理。用真的 HttpURLConnection 打本地手写最小 HTTP 服务
 * （不用 com.sun.net.httpserver，避开 Android 单测的模块可见性问题）。
 */
class VlmOcrHttpTest {

    private lateinit var srv: Mini
    private var port = 0

    class Hit(val path: String, val auth: String, val body: String)

    private class Mini(val route: (path: String, auth: String, body: String) -> Pair<Int, String>) {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int = server.localPort
        val hits: MutableList<Hit> = Collections.synchronizedList(ArrayList())
        @Volatile private var alive = true
        private val pool = Executors.newFixedThreadPool(6)

        fun start() = apply {
            Thread {
                while (alive) {
                    try {
                        val c = server.accept()
                        pool.submit { serve(c) }
                    } catch (e: Exception) {
                    }
                }
            }.also { it.isDaemon = true; it.start() }
        }

        private fun serve(c: Socket) {
            c.use { s ->
                val ins = BufferedInputStream(s.getInputStream())
                val head = StringBuilder()
                while (true) {
                    val b = ins.read()
                    if (b < 0) return
                    head.append(b.toChar())
                    if (head.endsWith("\r\n\r\n")) break
                }
                val lines = head.split("\r\n")
                val path = lines.firstOrNull()?.split(" ")?.getOrNull(1) ?: "/"
                var auth = ""
                var len = 0
                for (l in lines) {
                    val lower = l.lowercase()
                    if (lower.startsWith("authorization:")) auth = l.substringAfter(":").trim()
                    if (lower.startsWith("content-length:")) len = l.substringAfter(":").trim().toIntOrNull() ?: 0
                }
                val buf = ByteArray(len)
                var read = 0
                while (read < len) {
                    val n = ins.read(buf, read, len - read)
                    if (n < 0) break
                    read += n
                }
                val body = String(buf, 0, read, Charsets.UTF_8)
                hits.add(Hit(path, auth, body))

                val (code, payload) = route(path, auth, body)
                val bytes = payload.toByteArray(Charsets.UTF_8)
                val out = s.getOutputStream()
                val reason = if (code == 200) "OK" else if (code == 401) "Unauthorized" else "ERR"
                out.write(
                    ("HTTP/1.1 $code $reason\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
                )
                out.write(bytes)
                out.flush()
            }
        }

        fun stop() {
            alive = false
            try { server.close() } catch (e: Exception) {}
            pool.shutdownNow()
        }
    }

    @Before
    fun up() {
        srv = Mini { path, _, _ ->
            when {
                path.contains("/deny/") ->
                    401 to """{"error":{"message":"invalid api key"}}"""
                path.contains("/empty/") ->
                    200 to """{"choices":[{"message":{"content":"   "},"finish_reason":"stop"}]}"""
                path.contains("/array/") ->
                    200 to """{"choices":[{"message":{"content":[{"type":"text","text":"abandon"},{"type":"text","text":"/əˈbændən/"}]}}]}"""
                path.contains("/reason/") ->
                    200 to """{"choices":[{"message":{"content":"","reasoning_content":"\nanswer: discern 辨别\n"}}]}"""
                path.contains("/junk/") ->
                    200 to "<html>not json</html>"
                else -> {
                    val c = JSONObject.quote("vocabulary test\nabandon  /əˈbændən/")
                    200 to """{"choices":[{"message":{"content":$c},"finish_reason":"stop"}]}"""
                }
            }
        }.start()
        port = srv.port
    }

    @After
    fun down() {
        srv.stop()
    }

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    /** 请求体必须带 model / 非流式 / max_tokens，图片以 image_url + base64 塞进 content 数组。 */
    @Test
    fun requestCarriesModelAndImageUrl() {
        val out = VlmOcr.call(
            url("/v1/chat/completions"), "sk-test-abc", "hy-vision-2.0-instruct",
            "data:image/jpeg;base64,AAAA"
        )
        assertTrue("应返回识别文本", out.contains("abandon"))

        val hit = srv.hits.last()
        assertEquals("Bearer sk-test-abc", hit.auth)
        val body = JSONObject(hit.body)
        assertEquals("hy-vision-2.0-instruct", body.getString("model"))
        assertEquals(false, body.getBoolean("stream"))
        assertEquals(1600, body.getInt("max_tokens"))

        val content = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertTrue("转写指令里要明确「逐字转写」", content.getJSONObject(0).getString("text").contains("逐字转写"))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
        assertTrue(
            "图片必须是 data url",
            content.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/jpeg;base64,")
        )
    }

    /** 401 要翻成人能看懂的话，而不是把原始 JSON 直接糊到界面。 */
    @Test
    fun unauthorizedBecomesReadableMessage() {
        try {
            VlmOcr.call(url("/deny/chat/completions"), "sk-wrong", "m", "data:image/jpeg;base64,AAAA")
            fail("401 必须抛异常，让上层回落离线引擎")
        } catch (e: RuntimeException) {
            val m = e.message ?: ""
            assertTrue("要带 HTTP 401：$m", m.contains("401"))
            assertTrue("要提示 Key 问题：$m", m.contains("Key"))
            assertTrue("要透出服务端原文：$m", m.contains("invalid api key"))
        }
    }

    /** 返回空内容当失败处理，否则会把一张空白结果当成识别成功、把预览清空。 */
    @Test
    fun blankContentIsFailure() {
        try {
            VlmOcr.call(url("/empty/chat/completions"), "sk-test-abc", "m", "data:image/jpeg;base64,AAAA")
            fail("空内容必须抛异常")
        } catch (e: RuntimeException) {
            assertTrue((e.message ?: "").contains("空内容"))
        }
    }

    /** 网关返回 HTML 错误页时不能崩在这层，要抛可读异常交给离线兜底。 */
    @Test
    fun nonJsonBodyThrowsInsteadOfCrashing() {
        try {
            VlmOcr.call(url("/junk/chat/completions"), "sk-test-abc", "m", "data:image/jpeg;base64,AAAA")
            fail("非 JSON 必须抛异常")
        } catch (e: Exception) {
            assertTrue("异常要有信息量", (e.message ?: "").isNotEmpty())
        }
    }

    /** content 是多段数组时，拼出各段 text（v3.33）。 */
    @Test
    fun contentArrayIsJoined() {
        val out = VlmOcr.call(url("/array/chat/completions"), "sk-test-abc", "m", "data:image/jpeg;base64,AAAA")
        assertTrue("拼出词：$out", out.contains("abandon"))
        assertTrue("拼出音标：$out", out.contains("əˈbændən"))
    }

    /** content 为空、正文落在 reasoning_content 时，兜底从思考段取（v3.33）。 */
    @Test
    fun reasoningContentFallback() {
        val out = VlmOcr.call(url("/reason/chat/completions"), "sk-test-abc", "m", "data:image/jpeg;base64,AAAA")
        assertTrue("取到思考段正文：$out", out.contains("discern"))
    }
}
