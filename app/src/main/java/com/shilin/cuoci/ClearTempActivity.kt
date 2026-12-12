package com.shilin.cuoci

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * 清理临时数据（v3.7）
 *
 * 用户的诉求：生成句子、拆句这些缓存不一定需要长期记录，得有个地方一键清；
 * 但这些内容云端也存了一份，所以清完还能「从云端拉回」。
 *
 * 顺序很重要：**先补传、再删本地**。
 * 如果某一类在云端还没传成功（脏标记还在），这一类就跳过不删——宁可留着占点空间，
 * 也不能断网时一清就真丢了（下次启动 CloudStore 会继续重试上传）。
 */
class ClearTempActivity : AppCompatActivity() {

    private lateinit var box: LinearLayout
    private lateinit var tvHead: TextView
    private lateinit var tvFree: TextView
    private lateinit var btnClear: Button
    private lateinit var btnPull: Button
    private lateinit var btnAll: Button
    private val main = Handler(Looper.getMainLooper())
    private val checks = LinkedHashMap<String, CheckBox>()
    private var items: List<TempData.Item> = emptyList()

    private var busy = false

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

        tvFree = TextView(this)
        tvFree.textSize = 12f
        tvFree.setTextColor(SkinManager.textTertiary(this))
        tvFree.setPadding(0, dp(6), 0, dp(6))
        root.addView(tvFree)

        val scroll = ScrollView(this)
        scroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        scroll.addView(box)
        root.addView(scroll)

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setPadding(0, dp(8), 0, 0)

        btnAll = Button(this)
        btnAll.text = "全不选"
        btnAll.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnAll.setOnClickListener { toggleAll() }

        btnClear = Button(this)
        btnClear.text = "清理选中"
        btnClear.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnClear.setOnClickListener { confirmClear() }

        bar.addView(btnAll)
        bar.addView(btnClear)
        root.addView(bar)

        btnPull = Button(this)
        btnPull.text = "从云端拉回"
        btnPull.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        btnPull.setOnClickListener { pullFromCloud() }
        root.addView(btnPull)

        setContentView(root)
        render()
    }

    // ---------- 渲染 ----------

    private fun render() {
        Thread {
            val list = TempData.items(this)
            val total = list.sumOf { it.bytes }
            main.post {
                items = list
                box.removeAllViews()
                checks.clear()

                tvHead.text = "临时数据 = AI 生成、可重新生成的内容。清掉不影响学习记录，需要时还能从云端拉回。"
                tvFree.text = "当前共 " + TempData.human(total) + " · 勾选后点「清理选中」"

                val cloudOn = CloudStore.configured(this)
                addSection(if (cloudOn) "可清理（云端有备份）" else "可清理（⚠ 云端未配置，清了不可恢复）")
                for (it in list) {
                    val cb = CheckBox(this)
                    cb.text = it.title + "  ·  " + it.count + " 条" + if (it.bytes > 0) " · " + TempData.human(it.bytes) else ""
                    cb.textSize = 14f
                    cb.setTextColor(SkinManager.textMain(this))
                    cb.isChecked = it.bytes > 1024 * 20 || it.count > 0
                    checks[it.key] = cb
                    box.addView(cb)

                    val sub = TextView(this)
                    sub.text = "   " + it.desc
                    sub.textSize = 11f
                    sub.setTextColor(SkinManager.textTertiary(this))
                    box.addView(sub)
                }

                addSection("不会被清的（重要）")
                addLine("错词本 + 单词本：" + WordStore.wrongCount() + " 错词 / " + WordStore.dictCount() + " 单词本词")
                addLine("Leitner 复习进度、学习时长、辨义累计战绩（X 题 / 对 Y 题）：" +
                    Prefs.senseTotal(this) + " / " + Prefs.senseCorrect(this))
                addLine("辨义答题记录：" + SenseRecord.size() + " 题（在辨义页「记录」里手动清理；不自动淘汰，清记录保留累计对错次数）")
                addLine("这些是你自己攒出来的东西，不在临时数据范围里。")
                addLine("提示：清过的项，下次启动不会自己从云端冒回来；但如果你之后又生成了新内容，上传前会把云端旧内容并回来（防止小文件覆盖云端大全集）。想彻底不要，去「同步详情」把云端对应文件删掉。")
            }
        }.start()
    }

    private fun toggleAll() {
        val anyUnchecked = checks.values.any { !it.isChecked }
        for (c in checks.values) c.isChecked = anyUnchecked
    }

    // ---------- 清理 ----------

    private fun confirmClear() {
        if (busy) return
        val picked = items.filter { checks[it.key]?.isChecked == true }
        if (picked.isEmpty()) {
            Toast.makeText(this, "没勾选任何项", Toast.LENGTH_SHORT).show()
            return
        }
        val names = picked.joinToString("、") { it.title }
        val cloudOn = CloudStore.configured(this)
        AlertDialog.Builder(this)
            .setTitle("清理临时数据")
            .setMessage(
                "将清理：" + names + "\n\n" +
                    (if (cloudOn) "清理前会先把本地改动补传到云端；没传成功的那类会跳过不删，避免丢数据。"
                    else "云端还没配置，清掉后就没了，只能重新生成。")
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("清理") { _, _ -> doClear(picked) }
            .show()
    }

    private fun doClear(picked: List<TempData.Item>) {
        setBusy(true)
        Thread {
            val pushed = try {
                CloudStore.pushBlocking(this)
            } catch (e: Exception) {
                "补传失败：" + (e.message ?: "未知错误")
            }

            val done = ArrayList<String>()
            val skipped = ArrayList<String>()
            for (it in picked) {
                val cloudName = cloudFileOf(it.key)
                if (cloudName != null && CloudStore.isDirty(this, cloudName)) {
                    skipped.add(it.title)
                    continue
                }
                try {
                    it.clear()
                    done.add(it.title)
                } catch (e: Exception) {
                    skipped.add(it.title)
                }
            }

            val msg = StringBuilder()
            msg.append(pushed).append('\n')
            msg.append(if (done.isEmpty()) "没清任何项" else "已清理：" + done.joinToString("、"))
            if (skipped.isNotEmpty()) {
                msg.append('\n').append("跳过：" + skipped.joinToString("、"))
                    .append("（云端还没传成功，留着等下次启动重传，避免丢数据）")
            }

            main.post {
                setBusy(false)
                Toast.makeText(this, msg.toString(), Toast.LENGTH_LONG).show()
                render()
            }
        }.start()
    }

    // ---------- 从云端拉回 ----------

    private fun pullFromCloud() {
        if (busy) return
        if (!CloudStore.configured(this)) {
            Toast.makeText(this, "先在设置里填服务器地址和 API Key", Toast.LENGTH_LONG).show()
            return
        }
        setBusy(true)
        btnPull.text = "拉取中…"
        Thread {
            val msg = CloudStore.pullBlocking(this)
            main.post {
                setBusy(false)
                btnPull.text = "从云端拉回"
                Toast.makeText(this, msg.toString(), Toast.LENGTH_LONG).show()
                render()
            }
        }.start()
    }

    // ---------- 小工具 ----------

    private fun setBusy(b: Boolean) {
        busy = b
        btnClear.isEnabled = !b
        btnPull.isEnabled = !b
        btnAll.isEnabled = !b
        btnClear.text = if (b) "处理中…" else "清理选中"
    }

    /** 这三类在云端有备份，删之前要确认已同步 */
    private fun cloudFileOf(key: String): String? = when (key) {
        "sentences" -> CloudStore.F_SENTENCES
        "essays" -> CloudStore.F_ESSAYS
        "breakdown" -> CloudStore.F_BREAKDOWN
        else -> null
    }

    private fun addSection(t: String) {
        val tv = TextView(this)
        tv.text = t
        tv.textSize = 13f
        tv.setTextColor(SkinManager.textTertiary(this))
        tv.setPadding(0, dp(10), 0, dp(2))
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
