package com.shilin.cuoci

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * 单词本独立页（v3.23）。
 *
 * 之前「单词本」只是首页第三格上的一个数字，看不到里面有什么词、哪天进来的。
 * 这页把它摊开：
 *   - 只列 reason 以「导入」开头的记录（WordStore.isDict），错词本不混进来；
 *   - 同一个词在多个天都出现时只留最近一条（和历史统计的口径一致）；
 *   - 顶部可切范围：全部 / 今天 / 昨天 / 近 7 天 / 近 30 天（v3.23 新开的档位）；
 *   - 可按天数分组（每天一个日期头）或平铺按时间倒序；
 *   - 缺音标、缺释义的词可以一键让 AI 补齐，补齐只改原记录的空字段，
 *     不新增记录、不改加入时间，备份结构不变。
 */
class WordBookActivity : AppCompatActivity() {

    private lateinit var tvHead: TextView
    private lateinit var box: LinearLayout
    private lateinit var btnGroup: Button
    private lateinit var btnFill: Button
    private val chips = ArrayList<Button>()
    private val main = Handler(Looper.getMainLooper())

    private var range = 0          // 0 全部 / 1 今天 / 2 昨天 / 3 近 7 天 / 4 近 30 天
    private var grouped = true
    private var all: List<Row> = emptyList()
    private var showing: List<Row> = emptyList()
    private var filling = false

    private class Row(val day: String, val rec: WordStore.Rec)

    private val rangeNames = arrayOf("全部", "今天", "昨天", "近 7 天", "近 30 天")

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        WordStore.init(applicationContext)
        title = "单词本"
        range = Prefs.wordBookRange(this)
        grouped = Prefs.wordBookGrouped(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(12), dp(16), dp(10))

        tvHead = TextView(this)
        tvHead.textSize = 13f
        tvHead.setTextColor(SkinManager.textSub(this))
        tvHead.setLineSpacing(dp(4).toFloat(), 1f)
        root.addView(tvHead)

        // 范围：全部 / 今天 / 昨天 / 近 7 天 / 近 30 天
        val row1 = HorizontalScrollView(this)
        row1.isHorizontalScrollBarEnabled = false
        row1.setPadding(0, dp(8), 0, 0)
        val chipsBar = LinearLayout(this)
        chipsBar.orientation = LinearLayout.HORIZONTAL
        for (i in rangeNames.indices) {
            val b = Button(this)
            b.text = rangeNames[i]
            b.textSize = 13f
            b.isAllCaps = false
            b.setPadding(dp(12), dp(4), dp(12), dp(4))
            b.minWidth = 0
            b.minimumWidth = 0
            b.setOnClickListener {
                range = i
                Prefs.setWordBookRange(this, i)
                render()
            }
            chips.add(b)
            chipsBar.addView(b)
        }
        row1.addView(chipsBar)
        root.addView(row1)

        // 分组 / 平铺 + 补释义
        val row2 = LinearLayout(this)
        row2.orientation = LinearLayout.HORIZONTAL
        row2.setPadding(0, dp(2), 0, 0)

        btnGroup = Button(this)
        btnGroup.textSize = 13f
        btnGroup.isAllCaps = false
        btnGroup.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnGroup.setOnClickListener {
            grouped = !grouped
            Prefs.setWordBookGrouped(this, grouped)
            render()
        }

        btnFill = Button(this)
        btnFill.textSize = 13f
        btnFill.isAllCaps = false
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.leftMargin = dp(8)
        btnFill.layoutParams = lp
        btnFill.setOnClickListener { fillMissing() }

        row2.addView(btnGroup)
        row2.addView(btnFill)
        root.addView(row2)

        val scroll = ScrollView(this)
        scroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, dp(6), 0, dp(6))
        scroll.addView(box)
        root.addView(scroll)

        val tools = LinearLayout(this)
        tools.orientation = LinearLayout.HORIZONTAL

        val btnImport = Button(this)
        btnImport.text = "导入单词本"
        btnImport.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnImport.setOnClickListener {
            startActivity(Intent(this, ImportWordsActivity::class.java))
        }

        val btnSense = Button(this)
        btnSense.text = "练语境辨义"
        val lp2 = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp2.leftMargin = dp(8)
        btnSense.layoutParams = lp2
        btnSense.setOnClickListener {
            startActivity(Intent(this, SenseDrillActivity::class.java))
        }

        tools.addView(btnImport)
        tools.addView(btnSense)
        root.addView(tools)

        setContentView(root)
        reload()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    /** 重新读一遍单词本，再按当前筛选渲染 */
    private fun reload() {
        val map = HashMap<String, Row>()
        for (day in WordStore.days()) {
            for (r in WordStore.of(day)) {
                if (!WordStore.isDict(r)) continue
                val k = r.word.lowercase(Locale.getDefault())
                val old = map[k]
                if (old == null || r.time > old.rec.time) map[k] = Row(day, r)
            }
        }
        all = map.values.sortedWith(
            compareByDescending<Row> { it.day }.thenByDescending { it.rec.time }
        )
        render()
    }

    private fun inRange(day: String): Boolean =
        WordBookFilter.inRange(day, range, DayUtil.todayKey())

    private fun render() {
        // 头部统计
        val todayKey = DayUtil.todayKey()
        val todayCount = all.count { it.day == todayKey }
        val lastDay = all.firstOrNull()?.day ?: ""
        val missing = all.count { it.rec.phonetic.isBlank() || it.rec.meaning.isBlank() }
        tvHead.text = "共 " + all.size + " 词 · 今天导入 " + todayCount + " 个" +
            (if (lastDay.isNotEmpty()) " · 最近 " + DayUtil.shortLabel(lastDay) else "") +
            (if (missing > 0) " · 有 " + missing + " 个缺音标/释义" else "")

        // 档位按钮高亮
        val on = SkinManager.brand(this)
        val off = SkinManager.textTertiary(this)
        for (i in chips.indices) {
            val b = chips[i]
            b.setTextColor(if (i == range) on else off)
            b.setTypeface(null, if (i == range) Typeface.BOLD else Typeface.NORMAL)
        }
        btnGroup.text = if (grouped) "按天数分组" else "按时间平铺"
        btnFill.text = if (filling) "补全中…" else "补全释义（" + missing + "）"
        btnFill.isEnabled = missing > 0 && !filling

        showing = all.filter { inRange(it.day) }
        box.removeAllViews()

        if (showing.isEmpty()) {
            val tv = TextView(this)
            tv.text = if (all.isEmpty())
                "🌱 单词本还是空的\n\n去「导入单词本」贴一份词表、\n选个 txt / csv / json 文件，\n或者在不背单词里抓词书"
            else
                "这段时间没有导入过词。\n换成「全部」看看，" + all.size + " 个词都在里面。"
            tv.setTextColor(SkinManager.textSub(this))
            tv.textSize = 14f
            tv.gravity = Gravity.CENTER
            tv.setPadding(dp(12), dp(60), dp(12), dp(40))
            box.addView(tv)
            return
        }

        var lastDayHeader = ""
        for (row in showing) {
            if (grouped && row.day != lastDayHeader) {
                lastDayHeader = row.day
                val head = TextView(this)
                head.text = dayTitle(row.day) + " · " + showing.count { it.day == row.day } + " 词"
                head.textSize = 12f
                head.setTextColor(SkinManager.textTertiary(this))
                head.setPadding(dp(2), dp(14), 0, dp(4))
                box.addView(head)
            }
            box.addView(rowView(row))
        }
    }

    private fun dayTitle(day: String): String {
        val today = DayUtil.todayKey()
        return when (day) {
            today -> "今天 " + DayUtil.shortLabel(day)
            DayUtil.keyOffset(1) -> "昨天 " + DayUtil.shortLabel(day)
            DayUtil.keyOffset(2) -> "前天 " + DayUtil.shortLabel(day)
            else -> day
        }
    }

    private fun rowView(row: Row): View {
        val r = row.rec
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(dp(4), dp(10), dp(4), dp(10))
        wrap.isClickable = true
        wrap.setBackgroundColor(0x00000000)

        val line1 = LinearLayout(this)
        line1.orientation = LinearLayout.HORIZONTAL
        line1.gravity = Gravity.CENTER_VERTICAL

        val word = TextView(this)
        word.text = r.word
        word.textSize = 17f
        word.setTypeface(null, Typeface.BOLD)
        word.setTextColor(SkinManager.textMain(this))
        line1.addView(word)

        if (r.phonetic.isNotBlank()) {
            val ph = TextView(this)
            ph.text = "  " + r.phonetic
            ph.textSize = 12f
            ph.setTextColor(SkinManager.textTertiary(this))
            line1.addView(ph)
        }
        wrap.addView(line1)

        val mean = TextView(this)
        mean.text = if (r.meaning.isBlank()) "（还没有释义）" else r.meaning
        mean.textSize = 13f
        mean.setTextColor(if (r.meaning.isBlank()) SkinManager.textTertiary(this) else SkinManager.textSub(this))
        mean.setLineSpacing(dp(2).toFloat(), 1f)
        mean.setPadding(0, dp(3), 0, 0)
        wrap.addView(mean)

        wrap.setOnClickListener { showWord(row) }
        return wrap
    }

    private fun showWord(row: Row) {
        val r = row.rec
        val sb = StringBuilder()
        sb.append(if (r.phonetic.isBlank()) "音标：（无）" else "音标：" + r.phonetic).append("\n\n")
        sb.append(if (r.meaning.isBlank()) "释义：（无）" else "释义：" + r.meaning).append("\n\n")
        sb.append("加入时间：").append(row.day).append(" ").append(timeOf(r.time)).append("\n")
        sb.append("来源：").append(r.reason)
        AlertDialog.Builder(this)
            .setTitle(r.word)
            .setMessage(sb.toString())
            .setPositiveButton("关闭", null)
            .setNeutralButton("补全这条") { _, _ -> fillOne(row) }
            .show()
    }

    /** 只补这一条：不新增记录、不改时间，只填空着的字段 */
    private fun fillOne(row: Row) {
        val w = row.rec.word
        Toast.makeText(this, "正在补 " + w + "…", Toast.LENGTH_SHORT).show()
        Thread {
            val items = try {
                MeaningFiller.fill(this, listOf(w))
            } catch (e: Exception) {
                emptyList<MeaningFiller.Item>()
            }
            val it0 = items.firstOrNull()
            val ok = it0 != null && WordStore.updateMeta(w, it0.phonetic, it0.meaning)
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (ok) "已补全 " + w else "没补上：检查网络或 AI Key",
                    Toast.LENGTH_SHORT
                ).show()
                reload()
            }
        }.start()
    }

    /** 批量补全所有缺音标/释义的词（每批 20 个，避免一次请求太大） */
    private fun fillMissing() {
        val need = all.filter { it.rec.phonetic.isBlank() || it.rec.meaning.isBlank() }
        if (need.isEmpty() || filling) return
        filling = true
        render()
        val words = need.map { it.rec.word }
        Thread {
            var okCount = 0
            var failBatches = 0
            for (chunk in words.chunked(20)) {
                val items = try {
                    MeaningFiller.fill(this, chunk)
                } catch (e: Exception) {
                    emptyList<MeaningFiller.Item>()
                }
                if (items.isEmpty()) {
                    failBatches++
                    continue
                }
                for (it0 in items) {
                    if (WordStore.updateMeta(it0.word, it0.phonetic, it0.meaning)) okCount++
                }
            }
            main.post {
                filling = false
                val msg = "补全 " + okCount + " 个" + if (failBatches > 0) "，失败 " + failBatches + " 批" else ""
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                LogStore.add("DICT", "单词本补全：" + msg)
                reload()
            }
        }.start()
    }

    private fun timeOf(t: Long): String {
        val f = java.text.SimpleDateFormat("HH:mm", Locale.getDefault())
        return f.format(java.util.Date(t))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
