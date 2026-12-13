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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.roundToInt

/**
 * 语境辨义的答题记录（v3.8，v3.17 重构）。
 *
 * 记录会一直累积，所以这页的重点是「别乱」：
 *   - 按天分组，每天一行标题（日期 + 题数 + 对几道），点一下折叠 / 展开；
 *   - 默认只展开最近 7 天，更早的要点「加载更早」才显示；
 *   - 顶部可以切「全部 / 只看错题」；
 *   - 底部提供「只留最近 30 天 / 清空全部」，清之前弹确认；词级对错次数保留。
 */
class SenseHistoryActivity : AppCompatActivity() {

    private lateinit var box: LinearLayout
    private lateinit var tvHead: TextView
    private lateinit var btnFilter: Button
    private lateinit var btnMore: Button
    private val main = Handler(Looper.getMainLooper())

    private var onlyWrong = false
    private var daysShown = 7
    private var groups: List<Pair<String, List<SenseRecord.Rec>>> = emptyList()
    private val collapsed = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        SenseRecord.init(this)
        SenseBatch.init(this)
        title = "答题记录"

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(12), dp(16), dp(10))

        tvHead = TextView(this)
        tvHead.textSize = 13f
        tvHead.setTextColor(SkinManager.textSub(this))
        tvHead.setLineSpacing(dp(4).toFloat(), 1f)
        root.addView(tvHead)

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setPadding(0, dp(8), 0, 0)

        btnFilter = Button(this)
        btnFilter.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnFilter.setOnClickListener {
            onlyWrong = !onlyWrong
            render()
        }

        btnMore = Button(this)
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.leftMargin = dp(8)
        btnMore.layoutParams = lp
        btnMore.text = "加载更早"
        btnMore.setOnClickListener {
            daysShown += 14
            render()
        }

        bar.addView(btnFilter)
        bar.addView(btnMore)
        root.addView(bar)

        val scroll = ScrollView(this)
        scroll.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        scroll.addView(box)
        root.addView(scroll)

        val tools = LinearLayout(this)
        tools.orientation = LinearLayout.HORIZONTAL

        val btnTrim = Button(this)
        btnTrim.text = "只留最近 30 天"
        btnTrim.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnTrim.setOnClickListener { confirmTrim() }

        val btnClear = Button(this)
        btnClear.text = "清空记录"
        val lp2 = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp2.leftMargin = dp(8)
        btnClear.layoutParams = lp2
        btnClear.setOnClickListener { confirmClear() }

        tools.addView(btnTrim)
        tools.addView(btnClear)
        root.addView(tools)

        setContentView(root)
        render()
    }

    private fun render() {
        btnFilter.text = if (onlyWrong) "只看错题 ✓" else "全部"
        Thread {
            val all = SenseRecord.all()
            val groups = all
                .filter { !onlyWrong || !it.ok }
                .groupBy { DayUtil.keyOf(it.time) }
                .toList()
                .sortedByDescending { it.first }
            main.post {
                this.groups = groups
                paint(all)
            }
        }.start()
    }

    private fun paint(all: List<SenseRecord.Rec>) {
        box.removeAllViews()

        val total = all.size
        val right = all.count { it.ok }
        val rate = if (total == 0) 0 else (right * 100.0 / total).roundToInt()
        val lifeR = SenseRecord.lifetimeRight()
        val lifeW = SenseRecord.lifetimeWrong()
        tvHead.text = if (total == 0) "还没有答题记录。去语境辨义练几题就有了。"
        else "本记录 $total 题 · 对 $right · 正确率 $rate%" + (if (onlyWrong) " · 只看错题" else "") +
            "\n累计对 $lifeR · 错 $lifeW（清记录保留，不跟着删）"

        if (groups.isEmpty()) {
            addLine(if (onlyWrong) "没有错题，全对。" else "没有记录。")
            btnMore.visibility = View.GONE
            btnMore.isEnabled = false
            return
        }

        val shown = groups.take(daysShown)
        for ((day, recs) in shown) {
            val rightN = recs.count { it.ok }
            val head = TextView(this)
            head.text = (if (collapsed.contains(day)) "▸ " else "▾ ") +
                day + "   " + recs.size + " 题 · 对 " + rightN
            head.textSize = 13.5f
            head.setTextColor(SkinManager.brand(this))
            head.setPadding(0, dp(12), 0, dp(6))
            head.setOnClickListener {
                if (collapsed.contains(day)) collapsed.remove(day) else collapsed.add(day)
                paint(SenseRecord.all())
            }
            box.addView(head)

            if (collapsed.contains(day)) continue
            for (r in recs) box.addView(rowOf(r))
        }

        val more = groups.size > shown.size
        btnMore.visibility = if (more) View.VISIBLE else View.GONE
        btnMore.isEnabled = more
        btnMore.text = if (more) "加载更早（还有 " + (groups.size - shown.size) + " 天）" else "已到底"
    }

    private fun rowOf(r: SenseRecord.Rec): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = cardBg()
        card.setPadding(dp(12), dp(10), dp(12), dp(10))
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(8)
        card.layoutParams = lp

        val line = TextView(this)
        val roundTag = if (r.round == 2) "〔二轮〕" else ""
        line.text = (if (r.ok) "✓ " else "✗ ") + roundTag + r.word
        line.textSize = 16f
        line.setTextColor(if (r.ok) GREEN else RED)
        card.addView(line)

        val sub = TextView(this)
        sub.text = if (r.ok) "选对了：" + r.right
        else "你选了「" + r.picked + "」，正确是「" + r.right + "」"
        sub.textSize = 12.5f
        sub.setTextColor(SkinManager.textSub(this))
        sub.setPadding(0, dp(3), 0, dp(3))
        card.addView(sub)

        if (r.sense.isNotBlank()) {
            val s = TextView(this)
            s.text = "这里取的意思：" + r.sense
            s.textSize = 12.5f
            s.setTextColor(SkinManager.textMain(this))
            s.setPadding(0, dp(2), 0, dp(2))
            card.addView(s)
        }
        if (r.others.isNotEmpty()) {
            val o = TextView(this)
            o.text = "其他义项：" + r.others.joinToString(" ／ ")
            o.textSize = 11.5f
            o.setTextColor(SkinManager.textTertiary(this))
            card.addView(o)
        }
        if (r.ctx.isNotBlank()) {
            val c = TextView(this)
            c.text = if (r.ctx.length > 100) r.ctx.substring(0, 100) + "…" else r.ctx
            c.textSize = 11.5f
            c.setTextColor(SkinManager.textTertiary(this))
            card.addView(c)
        }
        if (r.zh.isNotBlank()) {
            val z = TextView(this)
            z.text = "译文：" + r.zh
            z.textSize = 11.5f
            z.setTextColor(SkinManager.textTertiary(this))
            card.addView(z)
        }
        if (r.why.isNotBlank()) {
            val w = TextView(this)
            w.text = "判断依据：" + r.why
            w.textSize = 11.5f
            w.setTextColor(SkinManager.textTertiary(this))
            card.addView(w)
        }
        return card
    }

    private fun confirmTrim() {
        AlertDialog.Builder(this)
            .setTitle("只留最近 30 天")
            .setMessage("30 天以前的答题记录会删掉。删了以后那些词可以重新出题；错词本 / 单词本不受影响，累计对错次数也保留。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                Thread {
                    val n = SenseRecord.clearBefore(System.currentTimeMillis() - 30L * 24 * 3600 * 1000)
                    main.post {
                        Toast.makeText(this, "删了 $n 条记录", Toast.LENGTH_SHORT).show()
                        render()
                    }
                }.start()
            }
            .show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("清空答题记录")
            .setMessage("所有辨义答题记录都会删掉，词会重新进入出题池。累计题量、答对次数，以及每个词的对错次数都保留，不会跟着清空。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空") { _, _ ->
                Thread {
                    val n = SenseRecord.clearAll()
                    // 记录清空后，在途批次一并作废，避免恢复出与记录不一致的进度
                    SenseBatch.clear()
                    main.post {
                        Toast.makeText(this, "清掉了 $n 条", Toast.LENGTH_SHORT).show()
                        render()
                    }
                }.start()
            }
            .show()
    }

    private fun addLine(t: String) {
        val tv = TextView(this)
        tv.text = t
        tv.textSize = 13f
        tv.setTextColor(SkinManager.textSub(this))
        tv.setPadding(0, dp(10), 0, dp(4))
        box.addView(tv)
    }

    private fun cardBg(): android.graphics.drawable.GradientDrawable {
        val g = android.graphics.drawable.GradientDrawable()
        g.cornerRadius = dp(12).toFloat()
        g.setColor(SkinManager.cardSolid(this))
        g.setStroke(dp(1), SkinManager.line(this))
        return g
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val GREEN = 0xFF1E9E6A.toInt()
        private const val RED = 0xFFC0392B.toInt()
    }
}
