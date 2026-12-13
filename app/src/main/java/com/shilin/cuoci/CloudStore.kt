package com.shilin.cuoci

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * 云存储（v3.3）：把例句、短文、拆句这些「生成一次、看很多次」的内容上传到自己的存储服务。
 *
 * 设计原则（按需求）：
 * 1. 本地文件永远是第一落点 —— 断网、服务器挂了，App 照常用，不卡不丢。
 * 2. 写完本地立刻标记「脏」，异步悄悄上传；上传失败不清脏标记，下次启动继续重试。
 * 3. 只用一条后台线程 + 合并提交：一个词一条句子也会连着改好几次，攒 800ms 只传一次。
 * 4. 启动时拉一次远端做并集合并（多设备共用同一份），本地已有的条目绝不覆盖、绝不删除。
 *
 * 服务端接口：
 *   POST   /api/files/<路径>   上传，body 是文件字节
 *   GET    /api/files/<路径>   下载
 *   GET    /api/files?prefix=  列文件
 *   DELETE /api/files/<路径>   删除
 *   GET    /api/usage          容量统计
 */
object CloudStore {

    const val F_SENTENCES = "sentences.json"
    const val F_ESSAYS = "essays.json"
    const val F_BREAKDOWN = "breakdown.json"

    val FILES = listOf(F_SENTENCES, F_ESSAYS, F_BREAKDOWN)

    /** 远端目录，用户要求按「错词捕手/词库/xxx.json」分目录 */
    const val DEFAULT_PREFIX = "错词捕手/词库"

    private val pool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cloud-sync").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    private var appCtx: Context? = null
    private val mergers = HashMap<String, (ByteArray) -> Int>()
    private var scheduled = false
    private var pulling = false

    fun init(c: Context) {
        appCtx = c.applicationContext
    }

    // ==================== 配置 ====================

    fun enabled(c: Context): Boolean = Prefs.cloudEnabled(c)

    fun base(c: Context): String = Prefs.cloudBase(c).trim().trimEnd('/')

    fun prefix(c: Context): String = Prefs.cloudPrefix(c).trim().trim('/')

    fun configured(c: Context): Boolean = enabled(c) && base(c).isNotBlank() && Prefs.cloudKey(c).isNotBlank()

    fun remotePath(c: Context, name: String): String = prefix(c) + "/" + name

    // ==================== 合并钩子 ====================

    /** 各 Store 注册自己的「把远端字节并进内存」实现，返回新增条数 */
    fun register(name: String, merger: (ByteArray) -> Int) {
        mergers[name] = merger
    }

    // ==================== 脏标记 / 状态 ====================

    fun isDirty(c: Context, name: String): Boolean = Prefs.cloudDirty(c, name)

    fun pendingCount(c: Context): Int = FILES.count { isDirty(c, it) }

    fun lastSync(c: Context): Long = Prefs.cloudLastSync(c)

    fun lastError(c: Context): String = Prefs.cloudLastError(c)

    /** 本地内容变了：标脏 + 攒一下再传（同一个词连续改几次只传最后一份） */
    fun onLocalChange(c: Context, name: String, immediate: Boolean = false) {
        val ctx = appCtx ?: c.applicationContext
        appCtx = ctx
        if (!enabled(ctx)) return
        Prefs.setCloudDirty(ctx, name, true)
        if (pulling) return          // 正在拉取时由拉取流程统一收尾，避免自己跟自己打架
        scheduleUpload(if (immediate) 50L else 800L)
    }

    private fun scheduleUpload(delayMs: Long) {
        synchronized(lock2) {
            if (scheduled) return
            scheduled = true
        }
        pool.execute {
            try {
                Thread.sleep(delayMs)
            } catch (e: InterruptedException) {
            }
            synchronized(lock2) { scheduled = false }
            val ctx = appCtx ?: return@execute
            if (!configured(ctx)) return@execute
            val wait = backoffRemain(ctx)
            if (wait > 0) {
                // 服务器刚失败过，别每 800ms 撞一次；排到退避结束再试一次（自愈）
                scheduleUpload(wait + 2000L)
                return@execute
            }
            flush(ctx)
        }
    }

    private val lock2 = Any()

    /** 下次允许自动重试的时间；0 表示没在退避 */
    fun backoffUntil(c: Context): Long {
        val n = Prefs.cloudFailN(c)
        if (n <= 0) return 0L
        val step = 5 * 60 * 1000L * (1L shl (n - 1).coerceAtMost(3))   // 5 / 10 / 20 / 40 → 封顶 30
        val wait = step.coerceAtMost(30 * 60 * 1000L)
        return Prefs.cloudFailAt(c) + wait
    }

    /** 不在退避里就返回 0，否则返回还要等多少毫秒 */
    fun backoffRemain(c: Context): Long {
        val until = backoffUntil(c)
        if (until <= 0L) return 0L
        return (until - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    fun humanWait(ms: Long): String {
        val m = (ms + 59999) / 60000
        return if (m <= 1) "不到 1 分钟" else m.toString() + " 分钟"
    }

    /** 把所有脏文件传上去，失败的保留脏标记 */
    private fun flush(ctx: Context) {
        for (name in FILES) {
            if (!Prefs.cloudDirty(ctx, name)) continue
            val f = localFile(ctx, name)
            if (f == null || !f.exists()) {
                // 本地没这个文件说明这条数据本来就不存在，不用传，直接清标记
                Prefs.setCloudDirty(ctx, name, false)
                continue
            }

            // v3.7：本地被清理过又生成了新内容 —— 上传前先把云端那份并回本地，
            // 否则本地只剩几条的新文件会把云端的完整数据顶掉，清理就成了真删。
            if (Prefs.cloudCleared(ctx, name)) {
                val remote = try {
                    download(ctx, name)
                } catch (e: Exception) {
                    // 拿不到云端就不传，保留脏标记下次再来，宁可晚传也不覆盖
                    Prefs.setCloudLastError(ctx, name + "：清理后合并云端失败 " + (e.message ?: ""))
                    LogStore.add("CLOUD", "跳过上传 " + name + "（合并云端失败，避免覆盖）")
                    continue
                }
                if (remote != null) {
                    try {
                        mergers[name]?.invoke(remote)
                    } catch (e: Exception) {
                        Prefs.setCloudLastError(ctx, name + "：云端内容解析失败 " + (e.message ?: ""))
                        continue
                    }
                }
            }

            try {
                upload(ctx, name, f.readBytes())
                Prefs.setCloudDirty(ctx, name, false)
                Prefs.setCloudCleared(ctx, name, false)
                Prefs.setCloudLastSync(ctx, System.currentTimeMillis())
                Prefs.setCloudLastError(ctx, "")
                Prefs.resetCloudFail(ctx)
                LogStore.add("CLOUD", "已上传 " + name + " （" + f.length() + " 字节）")
            } catch (e: Exception) {
                val msg = name + "：" + (e.message ?: "上传失败")
                Prefs.setCloudLastError(ctx, msg)
                Prefs.noteCloudFail(ctx)
                LogStore.add("CLOUD", "上传失败 " + msg + "（" + humanWait(backoffRemain(ctx)) + "后再自动重试）")
                // 不 break：一个文件失败不影响其它文件重试
            }
        }
    }

    /** 清理临时数据时调用：本地这份已经主动删了，标成「清过」，等用户自己要回来再拉。 */
    fun markCleared(c: Context, name: String) {
        val ctx = c.applicationContext
        Prefs.setCloudDirty(ctx, name, false)
        Prefs.setCloudCleared(ctx, name, true)
    }

    /**
     * 手动/启动时的完整同步：先拉远端并集合并，再把本地脏文件推上去。
     * 全程在后台线程，结果回调到主线程。
     */
    fun syncNow(c: Context, doPull: Boolean, onDone: ((String) -> Unit)? = null) {
        val ctx = c.applicationContext
        appCtx = ctx
        if (!configured(ctx)) {
            onDone?.invoke("还没配置云存储：先在设置里填服务器地址和 API Key")
            return
        }
        Prefs.resetCloudFail(ctx)   // 手动点同步：立刻重试，不吃退避
        pool.execute {
            val report = StringBuilder()
            if (doPull) {
                try {
                    report.append(pullAll(ctx, true))
                } catch (e: Exception) {
                    report.append("拉取失败：").append(e.message ?: "未知错误").append('\n')
                }
            }
            flush(ctx)
            val pending = pendingCount(ctx)
            report.append(if (pending == 0) "上传完成，云端已是最新" else "还有 " + pending + " 个文件没传上去，下次启动自动重试")
            main.post { onDone?.invoke(report.toString().trim()) }
        }
    }

    /** 启动时：有脏文件就重试上传；距上次拉取超过 10 分钟就顺带拉一次 */
    fun onAppStart(c: Context) {
        val ctx = c.applicationContext
        appCtx = ctx
        if (!configured(ctx)) return
        val pending = pendingCount(ctx)
        val stale = System.currentTimeMillis() - Prefs.cloudLastPull(ctx) > 10 * 60 * 1000L
        if (pending == 0 && !stale) return
        // 刚失败过：启动时不再无条件撞一次，等退避结束（scheduleUpload 会接上）
        val wait = backoffRemain(ctx)
        if (wait > 0) {
            LogStore.add("CLOUD", "上次连接失败，自动重试暂停中（还有 " + humanWait(wait) + "）")
            scheduleUpload(wait + 2000L)
            return
        }
        pool.execute {
            if (pending > 0) {
                LogStore.add("CLOUD", "启动补传 " + pending + " 个文件")
                flush(ctx)
            }
            if (stale) {
                try {
                    pullAll(ctx, false)
                } catch (e: Exception) {
                    Prefs.setCloudLastError(ctx, "启动拉取失败：" + (e.message ?: ""))
                }
                // 合并进来的新条目会标脏，这里补一次上传，把并集写回云端
                flush(ctx)
            }
        }
    }

    // ==================== 拉取合并 ====================

    private fun pullAll(ctx: Context, includeCleared: Boolean): String {
        pulling = true
        val sb = StringBuilder()
        var totalAdded = 0
        try {
            for (name in FILES) {
                // 清过的项：自动同步时不拉回来（不然清了等于没清），用户主动点才恢复
                if (!includeCleared && Prefs.cloudCleared(ctx, name)) {
                    sb.append(name).append("：本地已清理，跳过（需要时手动从云端拉回）\n")
                    continue
                }
                val bytes = try {
                    download(ctx, name)
                } catch (e: Exception) {
                    sb.append(name).append("：下载失败 ").append(e.message ?: "").append('\n')
                    continue
                }
                if (bytes == null) {
                    sb.append(name).append("：云端还没有\n")
                    continue
                }
                val merger = mergers[name]
                if (merger == null) {
                    sb.append(name).append("：没注册合并器\n")
                    continue
                }
                val added = try {
                    merger(bytes)
                } catch (e: Exception) {
                    sb.append(name).append("：内容解析失败 ").append(e.message ?: "").append('\n')
                    continue
                }
                totalAdded += added
                Prefs.setCloudCleared(ctx, name, false)
                sb.append(name).append("：新增 ").append(added).append(" 条\n")
            }
            Prefs.setCloudLastPull(ctx, System.currentTimeMillis())
            Prefs.setCloudLastError(ctx, "")
            if (totalAdded == 0) sb.append("和云端一致，没有新内容")
            return sb.toString().trim()
        } finally {
            pulling = false
        }
    }

    // ==================== HTTP ====================

    private fun localFile(ctx: Context, name: String): File? = File(ctx.filesDir, name)

    private fun open(url: String, method: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 8000
        conn.readTimeout = 25000
        val ctx = appCtx
        conn.setRequestProperty("X-API-Key", if (ctx == null) "" else Prefs.cloudKey(ctx))
        conn.setRequestProperty("User-Agent", "Cuoci/3.3 (Android)")
        return conn
    }

    /** 路径里有中文，逐段做 UTF-8 百分号编码（空格用 %20，不用 +） */
    private fun encodePath(path: String): String =
        path.split("/").filter { it.isNotEmpty() }
            .joinToString("/") { seg ->
                URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
            }

    private fun urlOf(ctx: Context, name: String): String = base(ctx) + "/api/files/" + encodePath(remotePath(ctx, name))

    fun upload(ctx: Context, name: String, bytes: ByteArray) {
        val conn = open(urlOf(ctx, name), "POST")
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw IOException("HTTP " + code + " " + body.take(120))
            }
        } finally {
            conn.disconnect()
        }
    }

    /** 云端没有这个文件返回 null（不是错误） */
    fun download(ctx: Context, name: String): ByteArray? {
        val conn = open(urlOf(ctx, name), "GET")
        try {
            val code = conn.responseCode
            if (code == 404) return null
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw IOException("HTTP " + code + " " + body.take(120))
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    fun deleteRemote(ctx: Context, name: String) {
        val conn = open(urlOf(ctx, name), "DELETE")
        try {
            val code = conn.responseCode
            if (code !in 200..299 && code != 404) throw IOException("HTTP " + code)
        } finally {
            conn.disconnect()
        }
    }

    class RemoteFile(val path: String, val size: Long, val modified: String)

    fun listFiles(ctx: Context, subPrefix: String = ""): List<RemoteFile> {
        val p = prefix(ctx) + (if (subPrefix.isBlank()) "" else "/" + subPrefix)
        val url = base(ctx) + "/api/files?prefix=" + URLEncoder.encode(p, "UTF-8").replace("+", "%20")
        val conn = open(url, "GET")
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP " + code + " " + text.take(120))
            val root = JSONObject(text)
            val arr = root.optJSONArray("files") ?: return emptyList()
            val out = ArrayList<RemoteFile>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    RemoteFile(
                        o.optString("path", ""),
                        o.optLong("size", 0L),
                        o.optString("modified", "")
                    )
                )
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    fun usage(ctx: Context): JSONObject {
        val conn = open(base(ctx) + "/api/usage", "GET")
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP " + code + " " + text.take(120))
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 清理临时数据前调用（v3.7）：把本地还没传上去的内容先推一遍，**在调用线程同步跑**。
     * 顺序必须是「先确认云端有 → 再删本地」，否则断网时清理就等于真丢数据。
     */
    fun pushBlocking(c: Context): String {
        val ctx = c.applicationContext
        appCtx = ctx
        if (!configured(ctx)) return "云端没配置，全部只在本机，清理后无法恢复"
        val before = pendingCount(ctx)
        if (before == 0) return "云端已是最新，可以安全清理"
        flush(ctx)
        val after = pendingCount(ctx)
        return if (after == 0) "已把 " + before + " 类内容补传到云端" else "还有 " + after + " 类没传上去：" + lastError(ctx)
    }

    /** 清理页「从云端拉回」（v3.7）：把云端三类内容合并回本地，在调用线程同步跑。 */
    fun pullBlocking(c: Context): String {
        val ctx = c.applicationContext
        appCtx = ctx
        if (!configured(ctx)) return "还没配置云存储：先在设置里填服务器地址和 API Key"
        val report = try {
            pullAll(ctx, true)
        } catch (e: Exception) {
            return "拉取失败：" + (e.message ?: "未知错误")
        }
        flush(ctx)
        return report
    }

    /** 设置页「测试连接」：能拿到容量统计就算通 */
    fun testConnection(ctx: Context): String {
        if (base(ctx).isBlank()) throw RuntimeException("先填服务器地址")
        if (Prefs.cloudKey(ctx).isBlank()) throw RuntimeException("先填 API Key")
        val u = usage(ctx)
        val used = u.optLong("used", u.optLong("used_bytes", -1))
        val total = u.optLong("total", u.optLong("total_bytes", -1))
        return if (used >= 0 && total > 0) {
            "连接正常 · 已用 " + human(used) + " / " + human(total)
        } else {
            "连接正常 · " + u.toString().take(80)
        }
    }

    // ==================== 自检（v3.22）====================

    /** HTTP 探测结果：code = -1 表示根本没拿到响应，err 里放原因 */
    private class Probe(val code: Int, val body: String, val err: String)

    private fun probeGet(url: String, key: String): Probe {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.setRequestProperty("X-API-Key", key)
            conn.setRequestProperty("User-Agent", "Cuoci/3.3 (Android)")
            try {
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() } ?: ""
                Probe(code, text, "")
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Probe(-1, "", e.javaClass.simpleName + " " + (e.message ?: ""))
        }
    }

    /**
     * 完整自检：返回多行报告，第一行以 ✅ / ❌ 开头，方便调用方判断成败。
     * 每一步都不抛异常，失败也把「卡在哪一层、为什么」写清楚。
     */
    fun diagnose(ctx: Context): String {
        val sb = StringBuilder()
        val raw = Prefs.cloudBase(ctx)
        val key = Prefs.cloudKey(ctx).trim()

        // ① 地址
        if (raw.isBlank()) {
            return "❌ ① 服务器地址是空的\n→ 在设置里填，例如 http://100.108.56.119:8080（只填到端口）"
        }
        val ep = CloudDiag.parse(raw)
            ?: return "❌ ① 地址解析失败：" + raw + "\n→ 正确格式是 http://IP:端口，不要带 /api/files 这类接口路径"
        sb.append("① 地址 ").append(raw.trim()).append(" → ").append(ep.scheme).append("://")
            .append(ep.host).append(':').append(ep.port).append('\n')
        if (!raw.trim().startsWith("http", true)) {
            sb.append("   · 没写 http:// ，已按 http 处理\n")
        }
        if (ep.path.isNotEmpty()) {
            sb.append("   · 地址里带了路径 “").append(ep.path).append("”，已忽略（只填到端口就行）\n")
        }
        val kind = CloudDiag.netKind(ep.host)
        sb.append("   · 网络类型：").append(CloudDiag.netKindLabel(kind)).append('\n')

        // ② Key
        sb.append("② API Key：").append(CloudDiag.keyMask(key))
            .append(if (key.isEmpty()) " → 没填，服务器会回 401\n" else "\n")

        // ③ TCP
        val tcpErr = CloudDiag.tcpProbe(ep.host, ep.port)
        if (tcpErr != null) {
            sb.append("③ TCP ").append(ep.host).append(':').append(ep.port).append(" → 不通\n")
            sb.append("   · ").append(tcpErr).append('\n')
            sb.append("   · ").append(CloudDiag.netKindHint(kind)).append('\n')
            sb.append("④ HTTP 未执行（端口都没连上）\n")
            sb.append("❌ 卡在 TCP 这一层：地址和端口在网络上不可达，跟 App 配置、Key 都无关")
            val out = sb.toString()
            LogStore.add("CLOUD", "自检：TCP 不通 " + ep.host + ":" + ep.port + " —— " + tcpErr)
            Prefs.setCloudLastError(ctx, "自检 TCP 不通：" + tcpErr)
            return out
        }
        sb.append("③ TCP ").append(ep.host).append(':').append(ep.port).append(" → 通\n")

        // ④ HTTP
        val p = probeGet(ep.origin() + "/api/usage", key)
        if (p.code < 0) {
            sb.append("④ HTTP GET /api/usage → 没有响应\n   · ").append(p.err).append('\n')
            sb.append("   · 端口通但 HTTP 不通：可能连到了别的程序（不是这套存储服务），或服务在握手时崩了\n")
            sb.append("❌ 卡在 HTTP 这一层")
            val out = sb.toString()
            LogStore.add("CLOUD", "自检：HTTP 无响应 " + ep.origin() + " —— " + p.err)
            Prefs.setCloudLastError(ctx, "自检 HTTP 无响应：" + p.err)
            return out
        }
        sb.append("④ HTTP GET /api/usage → ").append(p.code).append('\n')
        val bodyHead = p.body.trim().replace("\n", " ").take(100)

        val verdict: String
        when {
            p.code == 200 -> {
                val obj = try {
                    JSONObject(p.body)
                } catch (e: Exception) {
                    null
                }
                if (obj == null) {
                    verdict = "❌ 状态 200 但返回的不是 JSON：「" + bodyHead +
                        "」\n→ 多半是路由器/网关/运营商插了个页面（认证页、广告页），不是你的存储服务"
                } else {
                    val used = obj.optLong("used", obj.optLong("used_bytes", -1))
                    val total = obj.optLong("total", obj.optLong("total_bytes", -1))
                    verdict = "✅ 通了 · 服务正常" + (
                        if (used >= 0 && total > 0) "（已用 " + human(used) + " / " + human(total) + "）" else ""
                        )
                }
            }
            p.code == 401 || p.code == 403 ->
                verdict = "❌ 服务连得上，但 Key 不被接受（HTTP " + p.code + "）" +
                    "\n→ 手机里填的 Key 和服务器 config.json 里的不一致；区分大小写，别带空格/换行" +
                    (if (bodyHead.isNotEmpty()) "\n→ 服务器原话：" + bodyHead else "")
            p.code == 404 ->
                verdict = "❌ 服务连得上，但这个地址上没有 /api/usage（HTTP 404）" +
                    "\n→ 这个端口跑的不是错词捕手这套存储服务，或服务挂在子路径下（例如 /cuoci）" +
                    (if (bodyHead.isNotEmpty()) "\n→ 服务器原话：" + bodyHead else "")
            p.code == 502 || p.code == 503 || p.code == 504 ->
                verdict = "❌ 前面的反向代理连不上后端（HTTP " + p.code + "）" +
                    "\n→ 代理起来了但存储服务没起，去服务器看服务进程和端口"
            p.code in 500..599 ->
                verdict = "❌ 服务端自己报错（HTTP " + p.code + "）" +
                    (if (bodyHead.isNotEmpty()) "\n→ 服务器原话：" + bodyHead else "")
            else ->
                verdict = "❌ 异常状态码 HTTP " + p.code +
                    (if (bodyHead.isNotEmpty()) "\n→ 响应：" + bodyHead else "")
        }
        sb.append(verdict)
        val out = sb.toString()
        if (verdict.startsWith("✅")) {
            LogStore.add("CLOUD", "自检通过 " + ep.origin())
            Prefs.setCloudLastError(ctx, "")
        } else {
            LogStore.add("CLOUD", "自检失败：" + verdict.substringBefore('\n'))
            Prefs.setCloudLastError(ctx, "自检：" + verdict.substringBefore('\n').removePrefix("❌ "))
        }
        return out
    }

    fun human(b: Long): String = when {
        b >= 1L shl 30 -> String.format("%.2f GB", b / 1073741824.0)
        b >= 1L shl 20 -> String.format("%.1f MB", b / 1048576.0)
        b >= 1L shl 10 -> String.format("%.0f KB", b / 1024.0)
        else -> b.toString() + " B"
    }
}