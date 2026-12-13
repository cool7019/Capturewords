package com.shilin.cuoci

import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException

/**
 * 云存储自检（v3.22）：把一个「连不上」拆成可以看懂的几段。
 *
 * 为什么需要它：v3.21 之前「保存并测试」只把第一条异常 message 抛出来，
 * Android 的 IOException 文案五花八门（isConnected failed: ECONNREFUSED / 
 * failed to connect to /100.x.x.x:8080 ...），用户看不出是「地址不可达」
 * 还是「端口没开」还是「Key 不对」。这里按层拆开：
 *   ① 地址能不能解析（顺带纠正「末尾带 /api」这类填法）
 *   ② 地址属于哪类网络（Tailscale / 局域网 / 本机回环 / 公网）
 *   ③ TCP 能不能连上端口（超时 / 被拒绝 / 无路由 分别给不同结论）
 *   ④ HTTP /api/usage 的状态码（401 Key 不对、404 不是这套服务、200 非 JSON 被网关劫持）
 *
 * 这个文件里的解析/分类逻辑不依赖 Android，可以跑纯 JVM 单测。
 */
object CloudDiag {

    /** TCP 探测超时：比正式请求的 8s 短，自检要快 */
    const val TCP_TIMEOUT_MS = 3500

    data class Endpoint(val scheme: String, val host: String, val port: Int, val path: String) {
        /** 拼回「协议 + 主机 + 端口 + 路径」，只用于显示 */
        fun origin(): String {
            val defaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
            return scheme + "://" + host + (if (defaultPort) "" else ":" + port) + path
        }
    }

    /**
     * 解析用户填的地址，容忍这几种常见填法：
     *  - 省略 scheme：`100.108.56.119:8080`
     *  - 末尾多斜杠：`http://100.108.56.119:8080/`
     *  - 误把接口尾巴粘进来：`http://100.108.56.119:8080/api`、`.../api/files`
     * 返回 null 表示完全不是个地址。
     */
    fun parse(raw: String): Endpoint? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://" + s
        val u = try {
            URI(s)
        } catch (e: Exception) {
            return null
        }
        val host = u.host ?: return null
        if (host.isBlank()) return null
        val scheme = (u.scheme ?: "http").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val port = if (u.port > 0) u.port else if (scheme == "https") 443 else 80
        val path = stripApiTail(u.path ?: "")
        return Endpoint(scheme, host, port, path.trimEnd('/'))
    }

    /** 用户常把接口路径一起粘进来，这里把 `/api`、`/api/files` 尾巴去掉 */
    fun stripApiTail(path: String): String {
        var p = path.trim()
        while (true) {
            val lower = p.lowercase().trimEnd('/')
            p = when {
                lower.endsWith("/api/files") -> p.trimEnd('/').dropLast("/api/files".length)
                lower.endsWith("/api/usage") -> p.trimEnd('/').dropLast("/api/usage".length)
                lower == "/api" || lower.endsWith("/api") -> p.trimEnd('/').dropLast("/api".length)
                else -> return p
            }
        }
    }

    /** 网络类型，决定「为什么连不上」的第一层判断 */
    fun netKind(host: String): String {
        val h = host.lowercase()
        if (h == "localhost" || h.startsWith("127.") || h == "0.0.0.0" || h == "::1") return "loopback"
        val parts = h.split(".")
        if (parts.size == 4 && parts.all { it.toIntOrNull() != null }) {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            // 100.64.0.0/10 是运营商级 NAT 段，Tailscale 也在这里发地址
            if (a == 100 && b in 64..127) return "tailscale"
            if (a == 10) return "lan"
            if (a == 192 && b == 168) return "lan"
            if (a == 172 && b in 16..31) return "lan"
            if (a == 169 && b == 254) return "linklocal"
        }
        if (h.endsWith(".local")) return "lan"
        if (h.endsWith(".ts.net")) return "tailscale"
        return "public"
    }

    fun netKindLabel(kind: String): String = when (kind) {
        "tailscale" -> "Tailscale / 运营商 NAT 段（100.64.0.0/10）"
        "lan" -> "局域网地址"
        "loopback" -> "本机回环地址"
        "linklocal" -> "链路本地地址（169.254.x.x，通常是没拿到 DHCP）"
        else -> "公网地址"
    }

    fun netKindHint(kind: String): String = when (kind) {
        "tailscale" ->
            "100.64.0.0/10 不是公网：手机必须开着 Tailscale 并登录同一账号，" +
                "服务器那台设备要在 tailnet 里在线（tailscale status 显示 active）；" +
                "手机同时开别的 VPN/代理会把 Tailscale 挤掉，也是常见原因"
        "lan" ->
            "局域网地址：手机要连同一个 WiFi；服务器要监听 0.0.0.0 而不是只绑 127.0.0.1；" +
                "Windows 还要在防火墙上放行这个端口"
        "loopback" ->
            "127.0.0.1 / localhost 在手机上指的是手机自己，永远连不到电脑或服务器，要填服务器的实际地址"
        "linklocal" ->
            "169.254.x.x 说明服务器自己没拿到局域网 IP，先去服务器上查 ipconfig / ip addr"
        else ->
            "公网地址：需要路由器端口映射或云服务器安全组放行，部分运营商还会封 80/8080"
    }

    /** TCP 探测：null 表示通，返回字符串表示失败原因（可直接展示给人看） */
    fun tcpProbe(host: String, port: Int, timeoutMs: Int = TCP_TIMEOUT_MS): String? {
        val sock = Socket()
        return try {
            sock.connect(InetSocketAddress(host, port), timeoutMs)
            null
        } catch (e: UnknownHostException) {
            "域名解析失败（DNS 查不到这个主机名）"
        } catch (e: SocketTimeoutException) {
            "TCP 连接超时（" + timeoutMs + "ms 内没握手：包被丢，通常是不在同一网络、防火墙拦了，或服务没监听这个网卡）"
        } catch (e: ConnectException) {
            "TCP 被拒绝（对方回了 RST：端口没有进程监听，或服务只绑了 127.0.0.1）"
        } catch (e: NoRouteToHostException) {
            "没有到该地址的路由（不在同一网络）"
        } catch (e: Exception) {
            "TCP 失败：" + e.javaClass.simpleName + " " + (e.message ?: "")
        } finally {
            try {
                sock.close()
            } catch (ignored: Exception) {
            }
        }
    }

    fun keyMask(key: String): String {
        val k = key.trim()
        if (k.isEmpty()) return "（空）"
        return if (k.length <= 6) "***（" + k.length + " 位）" else k.take(3) + "…" + k.takeLast(3) + "（" + k.length + " 位）"
    }
}
