package com.shilin.cuoci

import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.text.InputType
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * 错词统计：今日 / 近 7 天 / 累计 / 去重 + 近 14 天柱状图 + 高频错词榜。
 */
class StatisticsActivity : AppCompatActivity() {

    private var highContainer: LinearLayout? = null
    private var tvHighHint: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_statistics)
        WordStore.init(this)
        SentenceStore.init(this)
        ReviewStore.init(this)
        title = "错词统计"

        highContainer = findViewById(R.id.highContainer)
        tvHighHint = findViewById(R.id.tvHighHint)

        findViewById<Button>(R.id.btnSentence).setOnClickListener { openSentences() }
        findViewById<TextView>(R.id.tvExtProgress).setOnClickListener { editExt() }
        refreshStats()
        renderHigh()
    }

    override fun onResume() {
        super.onResume()
        refreshStats()
        renderHigh()
    }

    /** 数字和柱状图都重新算一遍，防止在页面停留时数据过期。 */
    private fun refreshStats() {
        findViewById<TextView>(R.id.tvTodayNum).text = WordStore.countOf(WordStore.todayKey()).toString()
        findViewById<TextView>(R.id.tvWeekNum).text = WordStore.countInLastDays(7).toString()
        findViewById<TextView>(R.id.tvTotalNum).text = WordStore.totalRecords().toString()
        findViewById<TextView>(R.id.tvUniqueNum).text = WordStore.uniqueCount().toString()

        val chart = findViewById<BarChartView>(R.id.chartWords)
        chart.setMinScale(1)
        chart.setColors(SkinManager.brand(this), 0x11000000, SkinManager.textTertiary(this))
        chart.setData(WordStore.lastDays(14))

        renderMastery()
        renderExt()
        renderHealth()
    }

    /**
     * 数据自检（v3.34）：把「本机到底存了多少条」摊开。
     * 之所以要加这一行，是因为「统计不到错词」有两种完全不同的原因：
     *  - 文件坏了 → 数字全 0，单词本也空（旧版会静默吞掉读取异常）；
     *  - 只是口径不同 → 复习时答错只记进 review.json，不算「错词记录」。
     * 这一行能让人一眼分清，不用再猜。
     */
    private fun renderHealth() {
        val h = WordStore.health()
        val (rvWords, rvMastered, rvFails) = ReviewStore.health()
        val state = when {
            h.corruptBackedUp -> "⚠ 主数据文件损坏且无备份（已留档 records.bad.json）"
            h.recoveredFromBak -> "⚠ 主数据文件曾损坏，已从备份恢复"
            h.records == 0 -> "记录文件里 0 条（若单词本页面也空，就是文件没读到）"
            else -> "正常"
        }
        // v3.35：把两个词池、监听绑定状态、样例词摊开，一次分清是「文件坏了 / 口径不同 / 服务没绑上 / 控件没认出来」
        val dict = WordStore.dictCount()
        val wrong = WordStore.wrongCount()
        val svc = when (ServiceHealth.state(this)) {
            ServiceHealth.OK -> "监听中"
            ServiceHealth.DEAD -> "监听已断开"
            else -> "无障碍未开启"
        }
        val samples = WordStore.allStats().take(3).joinToString("、") { it.word }
        findViewById<TextView>(R.id.tvDataHealth).text = buildString {
            append("数据自检：").append(state).append("\n")
            append("错词记录 ").append(h.records).append(" 条 · 去重 ").append(h.unique)
            append(" 词 · 今日 ").append(h.today).append(" 条 · 文件 ").append(h.fileBytes / 1024).append(" KB\n")
            append("词池：错词本 ").append(wrong).append(" 词 / 单词本 ").append(dict).append(" 词\n")
            append("监听：").append(svc).append(" · 样例：")
            append(if (samples.isEmpty()) "（无）" else samples).append("\n")
            append("复习进度 ").append(rvWords).append(" 词（已掌握 ").append(rvMastered)
            append("）· 复习答「不认识」累计 ").append(rvFails).append(" 次")
        }
    }

    /** 掌握度：已掌握 / 掌握率 / 待复习 + 近 14 天曲线。 */
    private fun renderMastery() {
        val all = WordStore.allStats()
        val total = all.size
        val mastered = ReviewStore.masteredCount().coerceAtMost(total)
        val due = ReviewStore.dueWords(all).size
        val rate = if (total > 0) mastered * 100 / total else 0

        findViewById<TextView>(R.id.tvMasteredNum).text = mastered.toString()
        findViewById<TextView>(R.id.tvRateNum).text = rate.toString() + "%"
        findViewById<TextView>(R.id.tvDueNum).text = due.toString()
        findViewById<TextView>(R.id.tvMasteryHint).text = if (total == 0) {
            "还没有错词，先去「不背单词」背几个"
        } else {
            "共 " + total + " 个词 · 今天该复习 " + due + " 个（点底部「复习」开始）"
        }

        val curve = findViewById<LineChartView>(R.id.chartMastery)
        curve.setColors(SkinManager.brand(this), SkinManager.textTertiary(this))
        curve.setData(ReviewStore.masteryCurve(14))
    }

    /** 不背单词侧的进度：只作参考，不参与掌握率。 */
    private fun renderExt() {
        val n = ProgressSync.learned(this)
        val tv = findViewById<TextView>(R.id.tvExtProgress)
        tv.text = if (n <= 0) {
            "不背单词侧进度：未同步" + "\n" +
                "点这里手动填一个数；或去「不背单词」的学习报告页翻一下，它会自动抓屏幕上的数字。"
        } else {
            "不背单词侧进度：已学 " + n + " 词 · " + ProgressSync.src(this) + " " + ProgressSync.day(this) + "\n" +
                "这行只作参考：上面的掌握率只统计本 App 记过的错词，两者口径不同。"
        }
    }

    private fun editExt() {
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.hint = "例如 1200"
        input.textSize = 16f
        val cur = ProgressSync.learned(this)
        if (cur > 0) input.setText(cur.toString())
        input.setSelection(input.text.length)
        input.setPadding(dp(20), dp(12), dp(20), dp(12))

        AlertDialog.Builder(this)
            .setTitle("同步不背单词进度")
            .setMessage(
                "为什么不直接读它的数据？不背单词的学习记录存在它自己的私有目录里，" +
                    "安卓只允许 root 读，别的 App 拿不到。我们能合法拿到的只有它画在屏幕上的文字，" +
                    "所以抓不到时手填一次就够了。"
            )
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val n = input.text.toString().trim().toIntOrNull()
                if (n == null || n < 0) {
                    Toast.makeText(this, "填个数字就行", Toast.LENGTH_SHORT).show()
                } else {
                    ProgressSync.setManual(this, n)
                    renderExt()
                    Toast.makeText(this, "已记下：" + n + " 词", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("清空", { _, _ ->
                ProgressSync.setManual(this, 0)
                renderExt()
            })
            .setNegativeButton("取消", null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    /** 无论有没有高频词都进得去，页面自己会提示空状态，别把入口堵死。 */
    private fun openSentences() {
        startActivity(Intent(this, SentenceActivity::class.java))
    }

    private fun renderHigh() {
        val box = highContainer ?: return
        box.removeAllViews()
        val list = WordStore.highFrequency()
        val lv = Prefs.sentenceLevel(this)
        val generated = list.count { SentenceStore.has(it.word, lv) }

        if (list.isEmpty()) {
            tvHighHint?.text = "同一个词在不同天被答错 ≥2 次才算高频"
            val tv = TextView(this)
            tv.text = "还没有高频错词。\n\n继续背，等某个词在两天以上都被答错，" +
                "它就会出现在这里——那才是你真正记不住的词。"
            tv.setTextColor(SkinManager.textSub(this))
            tv.textSize = 13f
            tv.setPadding(4, 14, 4, 6)
            box.addView(tv)
            return
        }

        tvHighHint?.text = "共 " + list.size + " 个词（按答错天数排序）· " +
            SentenceGenerator.levelName(lv) + "例句已生成 " + generated + " / " + list.size

        for ((index, s) in list.take(20).withIndex()) {
            box.addView(buildRow(index + 1, s, lv))
        }
        if (list.size > 20) {
            val more = TextView(this)
            more.text = "只显示前 20 个，共 " + list.size + " 个"
            more.setTextColor(SkinManager.textTertiary(this))
            more.textSize = 11f
            more.setPadding(4, 10, 4, 2)
            box.addView(more)
        }
    }

    private fun buildRow(no: Int, s: WordStore.Stat, lv: Int): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(4, 10, 4, 10)

        val idx = TextView(this)
        idx.text = no.toString()
        idx.textSize = 12f
        idx.setTextColor(SkinManager.textTertiary(this))
        idx.width = dp(22)
        idx.gravity = Gravity.CENTER
        row.addView(idx)

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

        val w = TextView(this)
        w.text = if (s.phonetic.isEmpty()) s.word else s.word + "  " + s.phonetic
        w.textSize = 16f
        w.setTextColor(SkinManager.textMain(this))
        w.setTypeface(null, android.graphics.Typeface.BOLD)
        col.addView(w)

        if (s.meaning.isNotEmpty()) {
            val m = TextView(this)
            m.text = s.meaning
            m.textSize = 11f
            m.setTextColor(SkinManager.textSub(this))
            m.maxLines = 1
            m.ellipsize = TextUtils.TruncateAt.END
            col.addView(m)
        }
        row.addView(col)

        val cnt = TextView(this)
        cnt.text = "×" + s.count
        cnt.textSize = 13f
        cnt.setTextColor(SkinManager.brand(this))
        cnt.setTypeface(null, android.graphics.Typeface.BOLD)
        cnt.setPadding(dp(6), 0, dp(6), 0)
        row.addView(cnt)

        val badge = TextView(this)
        badge.textSize = 10f
        if (SentenceStore.has(s.word, lv)) {
            badge.text = "有" + SentenceGenerator.levelName(lv)
            badge.setTextColor(0xFF1B7F28.toInt())
        } else {
            badge.text = ""
        }
        row.addView(badge)

        return row
    }

}
