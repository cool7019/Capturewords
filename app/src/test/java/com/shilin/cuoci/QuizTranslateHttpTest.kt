package com.shilin.cuoci

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.Executors

/**
 * 语境辨义「译成中文」的端到端验证（v3.28）。
 *
 * 为什么这么测：这台云主机没有 KVM、起不了 Android 模拟器，也没有真机 adb；
 * 但功能里真正容易出错的部分全在 HTTP 这一层——请求体拼错、鉴权头漏带、返回解析失败、
 * 目标词没遮住。所以这里手写一个极简 HTTP 服务（不依赖 com.sun.net.httpserver，
 * 避免 Android 单测的模块可见性问题），用真的 HttpURLConnection 打过去，
 * 覆盖「拼包 → 传输 → 解析 → 遮词」整条链路，只把 UI 排除在外。
 */
class QuizTranslateHttpTest {

    private lateinit var srv: Mini
    private val options = listOf("v. 启发，开导", "v. 使明亮", "n. 启蒙运动", "adj. 开明的")

    /** 记录一次请求，供断言 */
    class Hit(val path: String, val auth: String, val body: String)

    /** 一个只会说 HTTP/1.1 + JSON 的最小服务器 */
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

    private fun ok(payload: String) = 200 to payload
    private fun err(code: Int, payload: String) = code to payload

    @Before
    fun up() {
        srv = Mini { path, _, _ ->
            when {
                path.contains("/slow/") -> {
                    Thread.sleep(1200)
                    ok("""{"choices":[{"message":{"content":"{}"},"finish_reason":"stop"}]}""")
                }
                path.contains("/bad/") -> err(401, """{"error":{"message":"invalid api key"}}""")
                else -> {
                    // 模拟一个「听话但漏了遮词」的模型：译文里目标词仍是英文
                    val content =
                        """{"lines":["他试图 enlighten 那个固执的学生。","最后学生改变了想法。"],"hint":"两句是结果关系。"}"""
                    ok("""{"choices":[{"message":{"content":${JSONObject.quote(content)}},"finish_reason":"stop"}]}""")
                }
            }
        }.start()
        port = srv.port
    }

    private var port = 0

    @After
    fun down() {
        srv.stop()
    }

    private fun url(path: String) = "http://127.0.0.1:$port$path"

    @Test
    fun fullChainRequestThenParseThenMask() {
        val prompt = QuizTranslate.buildPrompt("enlighten", "He tried to enlighten the stubborn student.", options)
        val out = Ai.postChat(
            url("/v1/chat/completions"), "sk-test-abc", "gpt-4o-mini",
            listOf("system" to "s", "user" to prompt),
            maxTokens = 700, temperature = 0.2, readTimeout = 5000, isHy = false, connectTimeout = 3000
        )
        val tr = QuizTranslate.parse(out, "enlighten")

        // 1) 解析对
        assertEquals(2, tr.lines.size)
        assertEquals("两句是结果关系。", tr.hint)
        // 2) 模型把目标词留成英文，本地必须补遮，否则等于把答案递到眼前
        assertTrue(tr.lines[0].contains(QuizTranslate.BLANK))
        assertTrue(!tr.lines[0].contains("enlighten"))

        // 3) 鉴权头带上了
        assertTrue(srv.hits.any { it.auth == "Bearer sk-test-abc" })

        // 4) 请求体是标准 OpenAI 兼容格式，prompt 原样进去
        val body = srv.hits.first { it.body.startsWith("{") }.body
        assertTrue(body.contains("\"model\":\"gpt-4o-mini\""))
        assertTrue(body.contains("\"max_tokens\":700"))
        assertTrue(body.contains("\"stream\":false"))
        assertTrue(body.contains("目标词：enlighten"))
    }

    @Test
    fun httpErrorIsTranslatedToHumanMessage() {
        var msg = ""
        try {
            Ai.postChat(
                url("/v1/bad/chat/completions"), "sk-wrong", "gpt-4o-mini",
                listOf("user" to "hi"), 16, 0.2, 3000, false, 3000
            )
        } catch (e: Exception) {
            msg = e.message ?: ""
        }
        assertTrue(msg.contains("HTTP 401"))
        assertTrue(msg.contains("Key 无效"))
    }

    @Test
    fun slowServerReportsReadTimeoutNotTcp() {
        var msg = ""
        try {
            Ai.postChat(
                url("/v1/slow/chat/completions"), "sk-test", "gpt-4o-mini",
                listOf("user" to "hi"), 16, 0.2, 300, false, 3000
            )
        } catch (e: Exception) {
            msg = e.message ?: ""
        }
        assertTrue(msg.contains("读超时"))
    }
}
