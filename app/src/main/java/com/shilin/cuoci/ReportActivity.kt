package com.shilin.cuoci

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * 学习周报：本地统计 + AI 分析。7 天 / 30 天两档，可按天切换；结果存 reports.json，能复制、能存 txt、能翻历史。
 */
class ReportActivity : AppCompatActivity() {

    private var days = 7
    private var tvReport: TextView? = null
    private var tabWeek: TextView? = null
    private var tabMonth: TextView? = null
    private var btnGen: Button? = null
    private var pendingText = ""

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_report)
        WordStore.init(this)
        ReviewStore.init(this)
        UsageStore.init(this)
        ReportGen.init(this)
        title = "学习周报"

        tvReport = findViewById(R.id.tvReport)
        tabWeek = findViewById(R.id.tabWeek)
        tabMonth = findViewById(R.id.tabMonth)
        btnGen = findViewById(R.id.btnGenReport)

        tabWeek?.setOnClickListener {
            if (days == 7) return@setOnClickListener
            days = 7
            renderTabs()
            loadDay()
        }
        tabMonth?.setOnClickListener {
            if (days == 30) return@setOnClickListener
            days = 30
            renderTabs()
            loadDay()
        }

        btnGen?.setOnClickListener {
            val cached = ReportGen.cached(this, days)
            if (cached.isNotEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle("今天已经生成过了")
                    .setMessage("同一份数据重复生成只是再花一次 token，内容差不多。\n要再生成一份新的吗？")
                    .setPositiveButton("重新生成") { _, _ -> doGenerate() }
                    .setNegativeButton("看上次的", null)
                    .show()
            } else {
                doGenerate()
            }
        }

        findViewById<Button>(R.id.btnCopyReport).setOnClickListener { copyReport() }
        findViewById<Button>(R.id.btnSaveReport).setOnClickListener { saveReport() }
        findViewById<Button>(R.id.btnReportHistory).setOnClickListener { showHistory() }

        renderTabs()
        loadDay()
    }

    private fun renderTabs() {
        val on = SkinManager.brand(this)
        val off = SkinManager.textTertiary(this)
        tabWeek?.setTextColor(if (days == 7) on else off)
        tabWeek?.setTypeface(null, if (days == 7) Typeface.BOLD else Typeface.NORMAL)
        tabMonth?.setTextColor(if (days == 30) on else off)
        tabMonth?.setTypeface(null, if (days == 30) Typeface.BOLD else Typeface.NORMAL)
    }

    /** 切档时先看本地有没有今天存的，有就直接显示，省一次请求 */
    private fun loadDay() {
        val cached = ReportGen.cached(this, days)
        if (cached.isNotEmpty()) {
            tvReport?.text = cached
            return
        }
        if (!Ai.available(this)) {
            tvReport?.text = "还没配置 AI。先去「我的 → 设置」选好 DeepSeek 或 腾讯混元并填 Key，" +
                "再回来生成报告。\n\n（本地统计不依赖 AI，但分析建议需要它来写。）\n\n" +
                ReportGen.snapshot(days)
            return
        }
        tvReport?.text = "点上面「生成报告」，AI 会把你这" + (if (days <= 7) "一周" else "一个月") +
            "的错词整理成一份复盘：总评、最该盯的词、下周动作。\n\n" +
            "下面这段就是它要看的原始数据（本机算的，AI 不许编）：\n\n" +
            ReportGen.snapshot(days)
    }

    private fun doGenerate() {
        val btn = btnGen ?: return
        btn.isEnabled = false
        btn.text = "生成中…（统计 + 分析，约 15 秒）"
        val span = if (days <= 7) "本周" else "本月"
        tvReport?.text = "正在生成" + span + "报告…"
        Thread {
            var text = ""
            var err: String? = null
            try {
                text = ReportGen.generate(this, days, levelHint())
            } catch (e: Exception) {
                err = e.message
            }
            handler.post {
                btn.isEnabled = true
                btn.text = "生成报告"
                if (err != null) {
                    tvReport?.text = "生成失败：" + err
                } else {
                    tvReport?.text = text
                    Toast.makeText(this, "报告已生成并保存", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    /** 把「目标」这一句一起给 AI，让它按四级/六级/普通的口径给建议 */
    private fun levelHint(): String {
        return when (Prefs.essayLevel(this)) {
            EssayGenerator.LEVEL_LONG -> "学生在练长难句，目标六级以上写作/翻译"
            EssayGenerator.LEVEL_CET6 -> "学生准备大学英语六级"
            EssayGenerator.LEVEL_CET4 -> "学生准备大学英语四级"
            else -> "学生没有明确的考试目标，想把错词真正用起来"
        }
    }

    private fun copyReport() {
        val t = tvReport?.text?.toString() ?: ""
        if (t.isBlank()) return
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("学习周报", t))
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "复制失败：" + e.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun saveReport() {
        pendingText = tvReport?.text?.toString() ?: ""
        if (pendingText.isBlank()) {
            Toast.makeText(this, "还没有内容可保存", Toast.LENGTH_SHORT).show()
            return
        }
        val span = if (days <= 7) "7天" else "30天"
        val name = "学习周报-" + span + "-" + WordStore.todayKey() + ".txt"
        try {
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "text/plain"
            i.putExtra(Intent.EXTRA_TITLE, name)
            startActivityForResult(i, REQ_SAVE)
        } catch (e: Exception) {
            Toast.makeText(this, "这台手机没有文件选择器：" + e.message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.openOutputStream(uri)?.use {
                it.write(pendingText.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "已保存到手机文件", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "保存失败：" + e.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun showHistory() {
        val list = ReportGen.list(this)
        if (list.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("历史报告")
                .setMessage("还没有生成过报告。点「生成报告」试试。")
                .setPositiveButton("好", null)
                .show()
            return
        }
        val labels = ArrayList<String>()
        for ((d, day, _) in list) {
            labels.add((if (d <= 7) "近 7 天 · " else "近 30 天 · ") + day)
        }
        AlertDialog.Builder(this)
            .setTitle("历史报告")
            .setItems(labels.toTypedArray()) { _, which ->
                val item = list[which]
                days = item.first
                renderTabs()
                tvReport?.text = item.third
                findViewById<View>(R.id.tvReport)?.scrollTo(0, 0)
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    companion object {
        private const val REQ_SAVE = 2001
    }
}
