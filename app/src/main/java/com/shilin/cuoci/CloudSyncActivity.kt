package com.shilin.cuoci

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/**
 * 云同步详情（v3.3）。
 *
 * 一页看清三件事：本地哪些文件还没传上去、云端实际存了什么、服务器还剩多少空间。
 * 所有网络操作都在后台线程，按钮点下去立刻禁用，避免连点打爆服务器。
 */
class CloudSyncActivity : AppCompatActivity() {

    private lateinit var box: LinearLayout
    private lateinit var tvHead: TextView
    private lateinit var btnSync: Button
    private lateinit var btnPull: Button
    private lateinit var btnRefresh: Button
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        CloudStore.init(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(12), dp(16), dp(10))

        tvHead = TextView(this)
        tvHead.textSize = 13f
        tvHead.setTextColor(SkinManager.textSub(this))
        tvHead.setLineSpacing(dp(4).toFloat(), 1f)
        root.addView(tvHead)

        val scroll = ScrollView(this)
        scroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        scroll.setPadding(0, dp(8), 0, 0)
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        scroll.addView(box)
        root.addView(scroll)

        val bar1 = LinearLayout(this)
        bar1.orientation = LinearLayout.HORIZONTAL
        bar1.setPadding(0, dp(8), 0, 0)

        btnSync = Button(this)
        btnSync.text = "立即同步"
        btnSync.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnSync.setOnClickListener { doSync(pull = true) }

        btnPull = Button(this)
        btnPull.text = "只拉取"
        btnPull.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnPull.setOnClickListener { doSync(pull = false) }

        bar1.addView(btnSync)
        bar1.addView(btnPull)
        root.addView(bar1)

        btnRefresh = Button(this)
        btnRefresh.text = "刷新状态"
        btnRefresh.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        btnRefresh.setOnClickListener { refresh() }
        root.addView(btnRefresh)

        setContentView(root)
        refresh()
    }

    private fun setBusy(busy: Boolean) {
        btnSync.isEnabled = !busy
        btnPull.isEnabled = !busy
        btnRefresh.isEnabled = !busy
        btnSync.text = if (busy) "同步中…" else "立即同步"
    }

    private fun doSync(pull: Boolean, fromRefresh: Boolean = false) {
        if (!CloudStore.enabled(this) || Prefs.cloudKey(this).isBlank()) {
            Toast.makeText(this, "先在设置里开启云同步并填好地址与 Key", Toast.LENGTH_LONG).show()
            return
        }
        setBusy(true)
        Thread {
            val report = StringBuilder()
            try {
                val u = CloudStore.usage(this)
                report.append("服务器连通 · 已用 ").append(usageText(u)).append('\n')
            } catch (e: Exception) {
                report.append("服务器连不上：").append(e.message ?: "未知错误").append('\n')
            }
            if (pull && !fromRefresh) {
                CloudStore.syncNow(this, true) { }
                Thread.sleep(1500)
            }
            val pending = CloudStore.pendingCount(this)
            report.append(if (pending == 0) "本地改动都已上传\n" else "还有 " + pending + " 个文件待上传\n")
            val wait = CloudStore.backoffRemain(this)
            if (wait > 0) report.append("服务器刚连不上，自动重试已暂停 ").append(CloudStore.humanWait(wait)).append("（手动同步不受限）\n")
            main.post {
                setBusy(false)
                Toast.makeText(this, report.toString().trim(), Toast.LENGTH_LONG).show()
                refresh()
            }
        }.start()
    }

    private fun refresh() {
        val wait = CloudStore.backoffRemain(this)
        tvHead.text = "云存储 · " + (if (CloudStore.enabled(this)) "已开启" else "未开启") +
            (if (wait > 0) "\n⚠ 上次连接失败，" + CloudStore.humanWait(wait) + "后再自动重试；点「立即同步」可马上试" else "")
        box.removeAllViews()

        if (!CloudStore.enabled(this)) {
            addLine("云同步没开。设置页勾上「开启云同步」后，例句、短文、拆句就会自动传到服务器，本地仍保留一份。")
            return
        }

        addSection("本地文件")
        for (name in CloudStore.FILES) {
            val f = File(filesDir, name)
            val size = if (f.exists()) CloudStore.human(f.length()) else "无"
            val dirty = CloudStore.isDirty(this, name)
            addRow(fileLabel(name), (if (dirty) "待上传" else "已同步") + " · " + size, !dirty)
        }

        Thread {
            val lines = ArrayList<Pair<String, String>>()
            try {
                val list = CloudStore.listFiles(this)
                if (list.isEmpty()) {
                    lines.add("（还没上传过文件）" to "")
                } else {
                    for (r in list) {
                        lines.add(r.path to CloudStore.human(r.size) + (if (r.modified.isNotEmpty()) "  " + r.modified.take(16) else ""))
                    }
                }
                val u = CloudStore.usage(this)
                val usageLine = usageText(u)
                main.post {
                    addSection("云端文件（" + CloudStore.prefix(this) + "）")
                    if (lines.isEmpty()) addLine("（空）")
                    for (p in lines) addRow(p.first, p.second, true)
                    addSection("容量")
                    addLine(usageLine)
                    addSection("最近记录")
                    val last = CloudStore.lastSync(this)
                    addLine(if (last == 0L) "还没成功同步过" else "上次成功：" + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(last)))
                    val err = CloudStore.lastError(this)
                    if (err.isNotEmpty()) addLine("⚠ " + err)
                }
            } catch (e: Exception) {
                main.post {
                    addSection("云端")
                    addLine("拉取失败：" + (e.message ?: "未知错误"))
                    addLine("如果这是 100.x 开头的地址，说明它是 Tailscale 虚拟局域网地址，手机需要装 Tailscale 并登录同一账号才能连上。")
                }
            }
        }.start()
    }

    private fun usageText(u: org.json.JSONObject): String {
        val used = u.optLong("used", u.optLong("used_bytes", -1))
        val total = u.optLong("total", u.optLong("total_bytes", -1))
        val count = u.optLong("count", -1)
        return when {
            used >= 0 && total > 0 -> CloudStore.human(used) + " / " + CloudStore.human(total) +
                (if (count >= 0) " · " + count + " 个文件" else "")
            else -> u.toString().take(100)
        }
    }

    private fun fileLabel(name: String): String = when (name) {
        CloudStore.F_SENTENCES -> "例句库 sentences.json"
        CloudStore.F_ESSAYS -> "短文/范文 essays.json"
        CloudStore.F_BREAKDOWN -> "拆句 breakdown.json"
        else -> name
    }

    private fun addSection(t: String) {
        val tv = TextView(this)
        tv.text = t
        tv.textSize = 13f
        tv.setTextColor(SkinManager.textTertiary(this))
        tv.setPadding(0, dp(10), 0, dp(4))
        box.addView(tv)
    }

    private fun addLine(t: String) {
        val tv = TextView(this)
        tv.text = t
        tv.textSize = 13f
        tv.setTextColor(SkinManager.textSub(this))
        tv.setPadding(0, dp(4), 0, dp(4))
        box.addView(tv)
    }

    private fun addRow(left: String, right: String, ok: Boolean) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(7), 0, dp(7))

        val tv = TextView(this)
        tv.text = left
        tv.textSize = 13f
        tv.setTextColor(SkinManager.textMain(this))
        tv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(tv)

        val rv = TextView(this)
        rv.text = right
        rv.textSize = 11f
        rv.setTextColor(if (ok) SkinManager.textTertiary(this) else 0xFFB3261E.toInt())
        row.addView(rv)

        box.addView(row)
        val line = View(this)
        line.setBackgroundColor(SkinManager.line(this))
        line.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        box.addView(line)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}