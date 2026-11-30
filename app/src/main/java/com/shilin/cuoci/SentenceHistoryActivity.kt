package com.shilin.cuoci

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 生成记录：所有生成过的例句按天归档，能翻回去看、能删、能一键复制。
 */
class SentenceHistoryActivity : AppCompatActivity() {

    private var container: LinearLayout? = null
    private var tvSummary: TextView? = null

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sentence_history)
        WordStore.init(this)
        SentenceStore.init(this)
        title = "生成记录"

        container = findViewById(R.id.historyContainer)
        tvSummary = findViewById(R.id.tvSummary)
        findViewById<Button>(R.id.btnCopyAll).setOnClickListener { copyAll() }

        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val box = container ?: return
        box.removeAllViews()

        val entries = SentenceStore.history()
        if (entries.isEmpty()) {
            tvSummary?.text = "还没有生成记录"
            val tv = TextView(this)
            tv.text = "去「高频词例句」页生成几句，这里就会按天留下记录：\n" +
                "哪一天、哪个词、哪一档、原句和译文都能翻回来。"
            tv.setTextColor(SkinManager.textSub(this))
            tv.textSize = 14f
            tv.setPadding(6, 20, 6, 20)
            box.addView(tv)
            return
        }

        val words = entries.map { it.word.lowercase(Locale.getDefault()) }.distinct().size
        tvSummary?.text = "共 " + entries.size + " 条记录 · 覆盖 " + words + " 个词 · " +
            "普通 " + SentenceStore.count(SentenceGenerator.LEVEL_NORMAL) + " / " +
            "四级 " + SentenceStore.count(SentenceGenerator.LEVEL_CET4) + " / " +
            "六级 " + SentenceStore.count(SentenceGenerator.LEVEL_CET6)
        tvSummary?.setTextColor(SkinManager.textSub(this))

        // 按「逻辑日」分组，顺序跟着时间从新到旧
        val groups = LinkedHashMap<String, MutableList<SentenceStore.Entry>>()
        for (e in entries) {
            val day = if (e.time > 0) DayUtil.keyOf(e.time) else "早期"
            groups.getOrPut(day) { ArrayList() }.add(e)
        }

        for ((day, list) in groups) {
            box.addView(buildDayHeader(day, list.size))
            for (e in list) box.addView(buildRow(e))
        }
    }

    private fun buildDayHeader(day: String, count: Int): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(2, 16, 2, 6)

        val tv = TextView(this)
        tv.text = dayLabel(day)
        tv.textSize = 15f
        tv.setTextColor(SkinManager.textMain(this))
        tv.setTypeface(null, android.graphics.Typeface.BOLD)
        tv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(tv)

        val cnt = TextView(this)
        cnt.text = count.toString() + " 条"
        cnt.textSize = 12f
        cnt.setTextColor(SkinManager.textTertiary(this))
        row.addView(cnt)
        return row
    }

    private fun dayLabel(day: String): String {
        if (day == "早期") return "早期（升级前生成）"
        val today = WordStore.todayKey()
        return when (day) {
            today -> "今天 · " + DayUtil.shortLabel(day)
            DayUtil.prevKey(today) -> "昨天 · " + DayUtil.shortLabel(day)
            else -> day
        }
    }

    private fun buildRow(e: SentenceStore.Entry): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(2, 4, 2, 14)

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL

        val tag = TextView(this)
        tag.text = "[" + SentenceGenerator.levelName(e.level) + "]"
        tag.textSize = 12f
        tag.setTextColor(levelColor(e.level))
        head.addView(tag)

        val w = TextView(this)
        w.text = e.word
        w.textSize = 18f
        w.setTextColor(SkinManager.textMain(this))
        w.setTypeface(null, android.graphics.Typeface.BOLD)
        w.setPadding(6, 0, 8, 0)
        head.addView(w)

        if (e.time > 0) {
            val t = TextView(this)
            t.text = timeFmt.format(Date(e.time))
            t.textSize = 12f
            t.setTextColor(SkinManager.textTertiary(this))
            t.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            t.gravity = Gravity.RIGHT
            head.addView(t)
        }
        card.addView(head)

        val en = TextView(this)
        en.text = highlight(e.english, e.word)
        en.textSize = 17f
        en.setTextColor(SkinManager.textMain(this))
        en.setLineSpacing(11f, 1f)
        en.setPadding(0, 6, 0, 4)
        en.setTextIsSelectable(true)
        card.addView(en)

        if (e.chinese.isNotEmpty()) {
            val zh = TextView(this)
            zh.text = e.chinese
            zh.textSize = 14f
            zh.setTextColor(SkinManager.textSub(this))
            zh.maxLines = 3
            zh.ellipsize = TextUtils.TruncateAt.END
            card.addView(zh)
        }

        card.setOnLongClickListener {
            confirmDelete(e)
            true
        }

        val divider = View(this)
        divider.setBackgroundColor(SkinManager.line(this))
        divider.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 1
        )
        card.addView(divider)
        return card
    }

    private fun levelColor(level: Int): Int = when (level) {
        SentenceGenerator.LEVEL_CET6 -> 0xFFB26A00.toInt()
        SentenceGenerator.LEVEL_CET4 -> SkinManager.brand(this)
        else -> SkinManager.textSub(this)
    }

    private fun confirmDelete(e: SentenceStore.Entry) {
        AlertDialog.Builder(this)
            .setTitle("删除这条记录？")
            .setMessage(
                "「" + SentenceGenerator.levelName(e.level) + "」" + e.word +
                    "\n删除后这个词在这一档就变回「未生成」，下次可以重新生成。"
            )
            .setPositiveButton("删除") { _, _ ->
                SentenceStore.remove(e.word, e.level)
                render()
                Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun copyAll() {
        val entries = SentenceStore.history()
        if (entries.isEmpty()) {
            Toast.makeText(this, "还没有记录可复制", Toast.LENGTH_SHORT).show()
            return
        }
        val sb = StringBuilder()
        sb.append("【生成记录 · 共 ").append(entries.size).append(" 条】\n")
        var lastDay = ""
        for (e in entries) {
            val day = if (e.time > 0) DayUtil.keyOf(e.time) else "早期"
            if (day != lastDay) {
                lastDay = day
                sb.append("\n== ").append(dayLabel(day)).append(" ==\n")
            }
            sb.append("[").append(SentenceGenerator.levelName(e.level)).append("] ")
                .append(e.word).append("\n")
                .append(e.english).append("\n")
            if (e.chinese.isNotEmpty()) sb.append(e.chinese).append("\n")
        }

        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("history", sb.toString()))
        Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }

    private fun highlight(text: String, word: String): CharSequence =
        WordHighlight.buildOne(text, word)
}
