package com.shilin.cuoci

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

/**
 * 语境辨义（v3.6）。
 *
 * 一个词往往有好几个义项，单词表只能背到第一个；真读文章时考的是「这句里它到底是哪个意思」。
 * 这里把错词放进一段 AI 写的英文语境里，给 4 个该词的义项让用户选，答完立刻给译文和判断依据。
 *
 * UI 全部用代码搭（和 ConfuseActivity 一个路子），颜色一律从 SkinManager 取，换皮肤不用改布局。
 */
class SenseDrillActivity : AppCompatActivity() {

    private data class Q(
        val item: SenseGen.Item,
        val options: List<String>,
        val answer: Int
    )

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView

    private var qs = ArrayList<Q>()
    private var idx = 0
    private var correctCount = 0
    private var answered = false
    private var loading = false
    private var statSaved = false
    private val wrongItems = ArrayList<SenseGen.Item>()

    private var optionButtons = ArrayList<MaterialButton>()
    private var feedback: LinearLayout? = null
    private var btnNext: MaterialButton? = null
    private var tvLoading: TextView? = null

    companion object {
        private const val MAX_WORDS = 8
        private const val GREEN = 0xFF1E9E6A.toInt()
        private const val RED = 0xFFC0392B.toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        WordStore.init(this)
        title = "语境辨义"

        scroll = ScrollView(this)
        scroll.isFillViewport = true
        content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(16), dp(14), dp(16), dp(24))
        scroll.addView(
            content,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        setContentView(scroll)

        load(force = false)
    }

    // ---------------- 数据 ----------------

    /** 今天错词优先；不够 3 个就拿最近 7 天补齐。最多 8 题，一次练完不累。 */
    private fun pickWords(): List<String> {
        val out = LinkedHashSet<String>()
        for (r in WordStore.today()) if (r.word.isNotBlank()) out.add(r.word)
        if (out.size < 3) {
            for (d in WordStore.days().take(7)) {
                if (out.size >= MAX_WORDS) break
                for (r in WordStore.of(d)) {
                    if (out.size >= MAX_WORDS) break
                    if (r.word.isNotBlank()) out.add(r.word)
                }
            }
        }
        return out.toList().take(MAX_WORDS)
    }

    private fun load(force: Boolean) {
        if (loading) return
        val words = pickWords()
        if (words.isEmpty()) {
            renderEmpty()
            return
        }
        if (!Ai.available(this)) {
            renderNoKey()
            return
        }

        if (!force) {
            val cached = SenseGen.fromJson(Prefs.senseCache(this, WordStore.todayKey()))
            if (cached.size >= 3) {
                startQuiz(cached.take(MAX_WORDS))
                return
            }
        }

        loading = true
        renderLoading(words.size)
        Thread {
            var items: List<SenseGen.Item>? = null
            var err: String? = null
            try {
                items = SenseGen.generateAll(this, words, Prefs.sentenceLevel(this)) { d, t ->
                    ui.post { tvLoading?.text = "AI 正在出题… $d / $t 批" }
                }
            } catch (e: Exception) {
                err = e.message ?: "生成失败"
            }
            val got = items
            val e2 = err
            ui.post {
                loading = false
                if (got == null || got.isEmpty()) {
                    renderError(e2 ?: "生成失败")
                    return@post
                }
                Prefs.setSenseCache(this, WordStore.todayKey(), SenseGen.toJson(got))
                startQuiz(got)
            }
        }.start()
    }

    private fun startQuiz(items: List<SenseGen.Item>) {
        qs = ArrayList(items.map { Q(it, it.options(), it.answerIndex()) })
        idx = 0
        correctCount = 0
        wrongItems.clear()
        statSaved = false
        renderQuestion()
    }

    // ---------------- 渲染 ----------------

    private fun renderLoading(n: Int) {
        content.removeAllViews()
        content.addView(tv("正在给 $n 个错词造语境…", 16f, SkinManager.textMain(this)))
        content.addView(note("每道题都会写一段英文，再从这个词的多个义项里出 4 个选项。"))
        tvLoading = tv("AI 正在出题… 0 / 1 批", 13f, SkinManager.brand(this))
        tvLoading!!.setPadding(0, dp(14), 0, 0)
        content.addView(tvLoading)
    }

    private fun renderEmpty() {
        content.removeAllViews()
        content.addView(tv("错词本还是空的", 18f, SkinManager.textMain(this), bold = true))
        content.addView(note("先在不背单词里划几个词（无障碍抓词），或者在首页手动添加 / 导入单词本，这里就能拿它们出题。"))
        content.addView(primary("去导入单词本") {
            startActivity(Intent(this, ImportWordsActivity::class.java))
        })
    }

    private fun renderNoKey() {
        content.removeAllViews()
        content.addView(tv("需要先填 API Key", 18f, SkinManager.textMain(this), bold = true))
        content.addView(note("语境辨义要靠模型现场写一段英文语境，还要给出同一单词的其他义项，没 Key 造不出来（不像例句有本地兜底）。填 Key 后就能用，TokenHub 那把也能直接用。"))
        content.addView(primary("去设置里填 Key") {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
    }

    private fun renderError(msg: String) {
        content.removeAllViews()
        content.addView(tv("这批没出成", 18f, SkinManager.textMain(this), bold = true))
        content.addView(note("模型的返回没能解析成题目，或者请求失败：\n$msg\n\n可以重试一次；如果一直失败，去设置里换个模型（hy4 / glm / kimi 都行）。"))
        content.addView(primary("重试") { load(force = true) })
    }

    private fun renderQuestion() {
        content.removeAllViews()
        optionButtons = ArrayList()
        feedback = null
        btnNext = null
        answered = false

        val q = qs[idx]

        content.addView(tv("第 ${idx + 1} / ${qs.size} 题 · 已答对 $correctCount", 12f, SkinManager.textSub(this)))

        val w = tv(q.item.word, 27f, SkinManager.brand(this), bold = true)
        w.setPadding(0, dp(10), 0, 0)
        content.addView(w)

        val ask = tv("下面这段话里，它是哪个意思？", 13f, SkinManager.textSub(this))
        ask.setPadding(0, dp(2), 0, dp(10))
        content.addView(ask)

        // 英文语境（目标词加粗 + 品牌色 + 淡底）
        val ctxCard = LinearLayout(this)
        ctxCard.orientation = LinearLayout.VERTICAL
        ctxCard.background = cardBg()
        ctxCard.setPadding(dp(14), dp(14), dp(14), dp(14))

        val tvCtx = TextView(this)
        tvCtx.text = markCtx(q.item.ctx, q.item.word)
        tvCtx.textSize = 16.5f
        tvCtx.setTextColor(SkinManager.textMain(this))
        tvCtx.setLineSpacing(dp(5).toFloat(), 1f)
        ctxCard.addView(tvCtx)
        content.addView(ctxCard)

        val pick = tv("选一个：", 12f, SkinManager.textSub(this))
        pick.setPadding(0, dp(16), 0, dp(6))
        content.addView(pick)

        val letters = arrayOf("A", "B", "C", "D")
        for (i in q.options.indices) {
            val b = MaterialButton(this)
            b.text = letters.getOrElse(i) { "?" } + "   " + q.options[i]
            b.textSize = 15f
            b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            b.isAllCaps = false
            b.insetTop = 0
            b.insetBottom = 0
            b.cornerRadius = dp(12)
            b.strokeWidth = dp(1)
            b.strokeColor = ColorStateList.valueOf(SkinManager.line(this))
            b.backgroundTintList = ColorStateList.valueOf(SkinManager.cardSolid(this))
            b.setTextColor(SkinManager.textMain(this))
            b.setPadding(dp(12), dp(12), dp(12), dp(12))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = dp(8)
            b.layoutParams = lp
            b.setOnClickListener { choose(i) }
            content.addView(b)
            optionButtons.add(b)
        }

        val fb = LinearLayout(this)
        fb.orientation = LinearLayout.VERTICAL
        fb.visibility = View.GONE
        fb.setPadding(0, dp(6), 0, 0)
        content.addView(fb)
        feedback = fb

        val next = primary(if (idx == qs.size - 1) "看结果" else "下一个 ›") {
            if (!answered) {
                Toast.makeText(this, "先选一个义项", Toast.LENGTH_SHORT).show()
                return@primary
            }
            if (idx == qs.size - 1) {
                saveStat()
                renderResult()
            } else {
                idx++
                renderQuestion()
                scroll.scrollTo(0, 0)
            }
        }
        next.isEnabled = false
        next.alpha = 0.5f
        content.addView(next)
        btnNext = next
    }

    private fun choose(i: Int) {
        if (answered) return
        answered = true
        val q = qs[idx]
        val ok = i == q.answer
        if (ok) correctCount++ else wrongItems.add(q.item)

        val letters = arrayOf("A", "B", "C", "D")
        for ((k, b) in optionButtons.withIndex()) {
            b.isEnabled = false
            b.strokeWidth = 0
            when {
                k == q.answer -> {
                    b.backgroundTintList = ColorStateList.valueOf(GREEN)
                    b.setTextColor(0xFFFFFFFF.toInt())
                    b.text = "✓   " + letters[k] + "   " + q.options[k]
                    b.alpha = 1f
                }
                k == i -> {
                    b.backgroundTintList = ColorStateList.valueOf(RED)
                    b.setTextColor(0xFFFFFFFF.toInt())
                    b.text = "✗   " + letters[k] + "   " + q.options[k]
                    b.alpha = 1f
                }
                else -> b.alpha = 0.55f
            }
        }

        val fb = feedback ?: return
        fb.removeAllViews()
        fb.visibility = View.VISIBLE

        fb.addView(
            tv(
                if (ok) "答对了 · 这里取的是「${q.item.sense}」"
                else "答错了 · 正确是 ${letters[q.answer]}「${q.item.sense}」",
                14f, if (ok) GREEN else RED, bold = true
            )
        )
        if (q.item.others.isNotEmpty()) {
            fb.addView(note("同一个词的其他常见义项：" + q.item.others.joinToString(" ／ ")))
        }
        if (q.item.why.isNotBlank()) {
            fb.addView(note("凭什么这么判断：${q.item.why}"))
        }
        if (q.item.zh.isNotBlank()) {
            fb.addView(note("整段译文：${q.item.zh}"))
        }

        btnNext?.isEnabled = true
        btnNext?.alpha = 1f
    }

    private fun renderResult() {
        content.removeAllViews()
        val total = qs.size
        val rate = if (total == 0) 0 else (correctCount * 100.0 / total).roundToInt()

        content.addView(tv("这批练完了", 20f, SkinManager.textMain(this), bold = true))
        val big = tv(
            "$correctCount / $total · $rate%", 34f,
            if (rate >= 80) GREEN else if (rate >= 50) SkinManager.brand(this) else RED,
            bold = true
        )
        big.setPadding(0, dp(10), 0, dp(2))
        content.addView(big)

        val allT = Prefs.senseTotal(this)
        val allC = Prefs.senseCorrect(this)
        val allRate = if (allT == 0) 0 else (allC * 100.0 / allT).roundToInt()
        content.addView(note("累计练了 $allT 题，总正确率 $allRate%。"))

        if (wrongItems.isEmpty()) {
            content.addView(note("全对——这些词在语境里你都能挑对义项，说明是真读懂了，不是靠词表第一个意思在猜。"))
        } else {
            content.addView(sectionTitle("这次的错题（${wrongItems.size}）"))
            for (it in wrongItems) {
                val card = LinearLayout(this)
                card.orientation = LinearLayout.VERTICAL
                card.background = cardBg()
                card.setPadding(dp(12), dp(10), dp(12), dp(10))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = dp(8)
                card.layoutParams = lp

                card.addView(tv(it.word, 17f, SkinManager.brand(this), bold = true))
                val s = tv("这里的意思是：${it.sense}", 13.5f, SkinManager.textMain(this))
                s.setPadding(0, dp(3), 0, dp(3))
                card.addView(s)
                val snip = it.ctx
                val shortCtx = if (snip.length > 90) snip.substring(0, 90) + "…" else snip
                card.addView(tv(shortCtx, 12f, SkinManager.textSub(this)))
                content.addView(card)
            }
        }

        content.addView(primary("再练一批（AI 重新出题）") {
            load(force = true)
        })
        if (wrongItems.isNotEmpty()) {
            content.addView(outline("把这 ${wrongItems.size} 个词记进错词本") {
                val recs = wrongItems.map {
                    WordStore.Rec(it.word, "语境辨义答错", System.currentTimeMillis())
                }
                val n = WordStore.addBatch(recs, WordStore.todayKey(), "语境辨义")
                Toast.makeText(
                    this,
                    if (n > 0) "已记进今天的错词本：$n 个" else "这些词已经在错词本里了",
                    Toast.LENGTH_SHORT
                ).show()
            })
        }
    }

    private fun saveStat() {
        if (statSaved) return
        statSaved = true
        Prefs.addSenseStat(this, qs.size, correctCount)
    }

    // ---------------- 小工具 ----------------

    /** 把语境里的目标词（含变形）加粗 + 品牌色 + 淡底，眼睛一眼能找到考的是哪个词。 */
    private fun markCtx(text: String, word: String): CharSequence {
        if (text.isEmpty() || word.isEmpty()) return text
        val stem = EssayGenerator.stem(word).ifEmpty { word }
        val re = try {
            Regex("(?i)\\b" + Regex.escape(stem) + "[A-Za-z]{0,9}\\b")
        } catch (e: Exception) {
            return text
        }
        val ss = SpannableString(text)
        val brand = SkinManager.brand(this)
        val bg = (brand and 0x00FFFFFF) or 0x22000000
        for (m in re.findAll(text)) {
            val s = m.range.first
            val e = m.range.last + 1
            ss.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ss.setSpan(ForegroundColorSpan(brand), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ss.setSpan(BackgroundColorSpan(bg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return ss
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 卡片 / 选项的底色：实心 + 1dp 描边 + 12dp 圆角 */
    private fun cardBg(): android.graphics.drawable.GradientDrawable {
        val g = android.graphics.drawable.GradientDrawable()
        g.shape = android.graphics.drawable.GradientDrawable.RECTANGLE
        g.cornerRadius = dp(12).toFloat()
        g.setColor(SkinManager.cardSolid(this))
        g.setStroke(dp(1), SkinManager.line(this))
        return g
    }

    private fun tv(t: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = size
        v.setTextColor(color)
        if (bold) v.setTypeface(null, Typeface.BOLD)
        v.setLineSpacing(dp(3).toFloat(), 1f)
        return v
    }

    private fun note(t: String): TextView {
        val v = tv(t, 13f, SkinManager.textSub(this))
        v.setPadding(0, dp(8), 0, dp(8))
        return v
    }

    private fun sectionTitle(t: String): TextView {
        val v = tv(t, 14f, SkinManager.textMain(this), bold = true)
        v.setPadding(0, dp(18), 0, dp(8))
        return v
    }

    private fun primary(label: String, onClick: () -> Unit): MaterialButton {
        val b = MaterialButton(this)
        b.text = label
        b.textSize = 15f
        b.isAllCaps = false
        b.insetTop = 0
        b.insetBottom = 0
        b.cornerRadius = dp(12)
        b.strokeWidth = 0
        b.setTextColor(SkinManager.colorOnBrand(this))
        b.backgroundTintList = ColorStateList.valueOf(SkinManager.brand(this))
        b.setPadding(dp(12), dp(12), dp(12), dp(12))
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(14)
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }

    private fun outline(label: String, onClick: () -> Unit): MaterialButton {
        val b = MaterialButton(this)
        b.text = label
        b.textSize = 14f
        b.isAllCaps = false
        b.insetTop = 0
        b.insetBottom = 0
        b.cornerRadius = dp(12)
        b.strokeWidth = dp(1)
        b.strokeColor = ColorStateList.valueOf(SkinManager.brand(this))
        b.backgroundTintList = ColorStateList.valueOf(SkinManager.cardSolid(this))
        b.setTextColor(SkinManager.brand(this))
        b.setPadding(dp(12), dp(12), dp(12), dp(12))
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(8)
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
    }
}