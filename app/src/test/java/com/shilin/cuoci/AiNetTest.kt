package com.shilin.cuoci

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 网络层诊断（v3.28）。
 *
 * 起因：接口指向 Tailscale 段（100.64.0.0/10）时 TCP 根本不通，旧代码只抛一句
 * 「网络连不上」，用户只能拿外部工具去量。这里把「卡在哪一层」拆出来，
 * 并保证私有网段的提示不会串档（Tailscale 段说成局域网、本机地址说成防火墙，都是误导）。
 */
class AiNetTest {

    @Test
    fun tailscaleRangeRecognized() {
        val tip = Ai.connectTip("100.108.56.119")
        assertTrue(tip.contains("Tailscale"))
        assertFalse(tip.contains("同一个 Wi-Fi"))
    }

    @Test
    fun emulatorLoopbackRecognized() {
        assertTrue(Ai.connectTip("10.0.2.2").contains("模拟器"))
        assertTrue(Ai.connectTip("127.0.0.1").contains("手机自己"))
    }

    @Test
    fun lanRangesRecognized() {
        assertTrue(Ai.connectTip("192.168.1.30").contains("局域网"))
        assertTrue(Ai.connectTip("10.1.2.3").contains("局域网"))
        assertTrue(Ai.connectTip("172.20.0.3").contains("局域网"))
        // 172 段只认 16–31，172.32 已经是公网
        assertTrue(Ai.connectTip("172.32.0.3").contains("不可达"))
    }

    @Test
    fun publicHostFallsBackToGenericTip() {
        assertTrue(Ai.connectTip("api.deepseek.com").contains("不可达"))
    }

    /** connect 阶段的超时要和 read 阶段的超时分开说，否则用户会去换模型而不是查网络 */
    @Test
    fun connectTimeoutVsReadTimeout() {
        val c = Ai.netError(
            SocketTimeoutException("connect timed out"),
            "http://100.108.56.119:8080/v1/chat/completions"
        )
        assertTrue(c.contains("TCP 连接超时"))
        assertTrue(c.contains("Tailscale"))

        val r = Ai.netError(
            SocketTimeoutException("Read timed out"),
            "https://api.deepseek.com/chat/completions"
        )
        assertTrue(r.contains("读超时"))
        assertFalse(r.contains("三次握手"))
    }

    @Test
    fun dnsAndRefusedAreDistinct() {
        val d = Ai.netError(UnknownHostException("bad.host"), "https://bad.host/v1/chat/completions")
        assertTrue(d.contains("域名解析失败"))

        val r = Ai.netError(ConnectException("Connection refused"), "http://10.0.2.2:8080/v1")
        assertTrue(r.contains("握手被拒"))
        assertTrue(r.contains("模拟器"))
    }

    /** 端口 1 在容器里必定没人监听：用来验证 probeTcp 真的能判出「不通」而不是抛异常 */
    @Test
    fun probeTcpReportsClosedPort() {
        val d = Ai.probeTcp("http://127.0.0.1:1/v1", 400)
        assertFalse(d.ok)
        assertTrue(d.stage.contains("TCP 不通"))
    }

    @Test
    fun probeTcpRejectsBadUrl() {
        val d = Ai.probeTcp("", 400)
        assertFalse(d.ok)
    }
}
