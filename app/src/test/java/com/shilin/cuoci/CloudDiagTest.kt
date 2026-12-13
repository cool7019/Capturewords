package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 云存储自检的纯逻辑层（v3.22）：地址解析、接口尾巴剔除、网络类型判定。
 * 不接 Android Context，TCP/HTTP 探测留到真机验证。
 */
class CloudDiagTest {

    @Test
    fun parseFillsSchemeAndPort() {
        assertEquals("http://100.108.56.119:8080", CloudDiag.parse("100.108.56.119:8080")!!.origin())
        assertEquals("http://100.108.56.119:8080", CloudDiag.parse("http://100.108.56.119:8080/")!!.origin())
        assertEquals(8080, CloudDiag.parse("http://a.b:8080").let { it!!.port })
    }

    @Test
    fun parseDropsInterfaceTail() {
        val ep = CloudDiag.parse("http://100.108.56.119:8080/api/files")
        assertNotNull(ep)
        assertEquals("", ep!!.path)
        assertEquals("http://100.108.56.119:8080", ep.origin())

        val ep2 = CloudDiag.parse("http://100.108.56.119:8080/api")
        assertEquals("", ep2!!.path)
    }

    @Test
    fun parseKeepsRealSubPath() {
        val ep = CloudDiag.parse("http://192.168.0.9:9000/cuoci/api")
        assertEquals("/cuoci", ep!!.path)
        assertEquals("http://192.168.0.9:9000/cuoci", ep.origin())
    }

    @Test
    fun parseRejectsGarbage() {
        assertNull(CloudDiag.parse(""))
        assertNull(CloudDiag.parse("   "))
        assertNull(CloudDiag.parse("http://"))
    }

    @Test
    fun netKindClassifiesRanges() {
        assertEquals("tailscale", CloudDiag.netKind("100.108.56.119"))
        assertEquals("tailscale", CloudDiag.netKind("100.64.0.1"))
        assertEquals("lan", CloudDiag.netKind("192.168.0.104"))
        assertEquals("lan", CloudDiag.netKind("10.1.2.3"))
        assertEquals("loopback", CloudDiag.netKind("127.0.0.1"))
        assertEquals("loopback", CloudDiag.netKind("localhost"))
        assertEquals("linklocal", CloudDiag.netKind("169.254.19.133"))
        assertEquals("public", CloudDiag.netKind("8.8.8.8"))
    }

    @Test
    fun keyMaskNeverLeaksFullKey() {
        val masked = CloudDiag.keyMask("sk-1234567890abcdef")
        assertEquals(true, masked.startsWith("sk-"))
        assertEquals(false, masked.contains("1234567890"))
    }
}
