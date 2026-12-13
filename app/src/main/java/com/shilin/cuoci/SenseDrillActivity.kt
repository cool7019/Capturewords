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
import java.util.Locale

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

    /** 出题词源（v3.7）：默认单词本，可切错词本 */
    private var poolDict = true
    private lateinit var barDict: MaterialButton
    private lateinit var barWrong: MaterialButton

    private var qs = ArrayList<Q>()
    private var idx = 0
    private var correctCount = 0
    private var answered = false
    private var loading = false
    private var statSaved = false
    private val wrongItems = ArrayList<SenseGen.Item>()

    /** 每题是否已作答（与 qs 一一对应）；v3.20 随在途批次落盘，退出不丢 */
    private var qAnswered = BooleanArray(0)

    /** 当前轮次：1=首轮全覆盖，2=错题重练（AI 重新出一套不同的题） */
    private var round = 1

    private var optionButtons = ArrayList<MaterialButton>()
    private var feedback: LinearLayout? = null
    private var btnNext: MaterialButton? = null
    private var tvLoading: TextView? = null

    /** 已译过的题（v3.28）：key = 词|语境哈希，同一题重复点不再打模型 */
    private val trCache = HashMap<String, QuizTranslate.Tr>()

    companion object {
        private const val MAX_WORDS = 8
        private const val GREEN = 0xFF1E9E6A.toInt()
        private const val RED = 0xFFC0392B.toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        WordStore.init(this)
        SenseRecord.init(this)
        SenseBatch.init(this)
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

        // 顶部词源切换：单词本 / 错词本（v3.7）
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setPadding(dp(16), dp(10), dp(16), dp(2))

        barDict = chip(poolLabel(true))
        barDict.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        barDict.setOnClickListener {
            if (poolDict) return@setOnClickListener
            poolDict = true
            paintBar()
            load(force = false)
        }

        barWrong = chip(poolLabel(false))
        val lp2 = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lp2.leftMargin = dp(8)
        barWrong.layoutParams = lp2
        barWrong.setOnClickListener {
            if (!poolDict) return@setOnClickListener
            poolDict = false
            paintBar()
            load(force = false)
        }

        val btnHist = chip("记录")
        val lp3 = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp3.leftMargin = dp(8)
        btnHist.layoutParams = lp3
        btnHist.setOnClickListener {
            startActivity(Intent(this, SenseHistoryActivity::class.java))
        }

        bar.addView(barDict)
        bar.addView(barWrong)
        bar.addView(btnHist)
        root.addView(bar)

        val hint = note("先把池里每个词过一遍；全练完后，首轮答错的词自动进第二轮，AI 重新出题。没做完的这批题会存下来，退出再进来接着上次没答的题继续，不会重新生成。")
        hint.setPadding(dp(16), 0, dp(16), 0)
        root.addView(hint)

        root.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(root)
        paintBar()

        load(force = false)
    }

    /** 选中态：选中的用实心，另一个用描边 */
    private fun paintBar() {
        styleChip(barDict, poolDict)
        styleChip(barWrong, !poolDict)
        barDict.text = poolLabel(true)
        barWrong.text = poolLabel(false)
    }

    private fun sourceWords(): List<String> =
        if (poolDict) WordStore.dictWords() else WordStore.wrongWords()

    /** 池的落盘名（与 SenseRecord.pool 一致），不带剩余数括号 */
    private fun poolName(): String = if (poolDict) "单词本" else "错词本"

    /** 「单词本 (剩 12/80)」：斜杠后面是这个池的总数，前面是首轮还没练过的 */
    private fun poolLabel(dict: Boolean): String {
        val src = if (dict) WordStore.dictWords() else WordStore.wrongWords()
        val done = SenseRecord.round1Done()
        val left = src.count { !done.contains(it.lowercase(java.util.Locale.getDefault())) }
        return (if (dict) "单词本" else "错词本") + " (剩 " + left + "/" + src.size + ")"
    }

    private fun styleChip(b: MaterialButton, on: Boolean) {
        b.backgroundTintList = ColorStateList.valueOf(if (on) SkinManager.brand(this) else SkinManager.cardSolid(this))
        b.setTextColor(if (on) SkinManager.colorOnBrand(this) else SkinManager.brand(this))
        b.strokeWidth = if (on) 0 else dp(1)
        b.strokeColor = ColorStateList.valueOf(SkinManager.brand(this))
    }

    private fun chip(label: String): MaterialButton {
        val b = MaterialButton(this)
        b.text = label
        b.textSize = 13f
        b.isAllCaps = false
        b.insetTop = 0
        b.insetBottom = 0
        b.cornerRadius = dp(14)
        b.minHeight = 0
        b.setPadding(dp(6), dp(8), dp(6), dp(8))
        return b
    }

    // ---------------- 数据 ----------------

    /**
     * 出题词源（v3.7）：单词本优先，可切错词本。
     * 单词本 = 导入 / 抓词书进来的词；错词本 = 答错、收藏、手动添加的词。两池按 reason 区分，互不混淆。
     * 池里词不够 3 个就补另一池的量？不补——用户就是想练「自己要背的那本」，
     * 混进错词反而分不清是在练词书还是在罚错。
     *
     * v3.17 两轮调度：先取首轮没练过的词；首轮全完后，再取首轮答错、尚未二轮的词。
     */
    private fun pickWords(): List<String> {
        val src = sourceWords()
        val done = SenseRecord.round1Done()
        val out = ArrayList<String>(MAX_WORDS)
        for (w in src) {
            if (out.size >= MAX_WORDS) break
            if (w.isBlank()) continue
            if (done.contains(w.lowercase(java.util.Locale.getDefault()))) continue
            out.add(w)
        }
        if (out.isNotEmpty()) {
            round = 1
            return out
        }
        // 首轮全覆盖完 → 错题重练，AI 重新出题
        round = 2
        val pool = if (poolDict) "单词本" else "错词本"
        return SenseRecord.round2Pending(src, pool).take(MAX_WORDS)
    }

    private fun load(force: Boolean) {
        if (loading) return
        // v3.20：先看有没有没做完的在途批次，有就恢复接着答，不再调 AI 重新出题；
        // force=true（重试 / 再练一批 / 按池重练）才丢弃旧批次重新生成。
        if (!force) {
            if (restoreBatch()) return
        } else {
            SenseBatch.clear()
        }
        val words = pickWords()
        if (words.isEmpty()) {
            // 池里还有词、但都被练过了 → 提示重置，而不是「单词本是空的」
            val poolSize = if (poolDict) WordStore.dictCount() else WordStore.wrongCount()
            if (poolSize > 0) renderAllDone(poolSize) else renderEmpty()
            return
        }
        if (!Ai.available(this)) {
            renderNoKey()
            return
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
                startQuiz(got)
            }
        }.start()
    }

    /**
     * 恢复在途批次。返回 true 表示已有一批没做完的题、已接着上次进度渲染；
     * false 表示没有可恢复批次（或批次已答完 / 词已不在词池），走正常出题流程。
     */
    private fun restoreBatch(): Boolean {
        val b = SenseBatch.load() ?: return false
        if (b.pool != poolName()) return false

        val src = sourceWords().map { it.trim().lowercase(Locale.getDefault()) }
        val kept = ArrayList<SenseGen.Item>()
        val ans = ArrayList<Boolean>()
        b.items.forEachIndexed { i, item ->
            if (!src.contains(item.word.trim().lowercase(Locale.getDefault()))) return@forEachIndexed
            kept.add(item)
            ans.add(i < b.answered.size && b.answered[i])
        }
        if (kept.isEmpty()) {
            SenseBatch.clear()
            return false
        }

        // 与已落盘记录对账：记录里已答的补标为已答（应对写记录成功、批次还没更新就退出的情况）
        val rec = SenseRecord.answeredWords(b.pool, b.round)
        var correct = 0
        val wrong = ArrayList<SenseGen.Item>()
        kept.forEachIndexed { i, item ->
            val k = item.word.trim().lowercase(Locale.getDefault())
            val recorded = rec[k]
            // 记录没落上（写记录失败 / 被清）→ 这题回退为未答，重新答一遍
            ans[i] = recorded != null
            if (ans[i]) {
                if (recorded == true) correct++ else wrong.add(item)
            }
        }

        // 整批都答完了 → 关掉批次，走正常调度（下一批 / 二轮 / 全练完）
        if (ans.all { it }) {
            SenseBatch.clear()
            return false
        }

        round = b.round
        qs = ArrayList(kept.map { Q(it, it.options(), it.answerIndex()) })
        qAnswered = BooleanArray(kept.size) { ans[it] }
        correctCount = correct
        wrongItems.clear()
        wrongItems.addAll(wrong)
        idx = ans.indexOfFirst { !it }
        answered = false
        statSaved = false
        persistBatch()
        renderQuestion()
        return true
    }

    /** 把当前在途批次（含答题进度）落盘。 */
    private fun persistBatch() {
        SenseBatch.save(
            SenseBatch.Batch(
                pool = poolName(),
                round = round,
                items = qs.map { it.item },
                answered = qAnswered,
                correct = correctCount,
                wrong = wrongItems.map { it.word.trim().lowercase(Locale.getDefault()) }
            )
        )
    }

    private fun startQuiz(items: List<SenseGen.Item>) {
        qs = ArrayList(items.map { Q(it, it.options(), it.answerIndex()) })
        idx = 0
        correctCount = 0
        wrongItems.clear()
        qAnswered = BooleanArray(items.size) { false }
        statSaved = false
        persistBatch()
        renderQuestion()
    }

    // ---------------- 渲染 ----------------

    private fun renderLoading(n: Int) {
        content.removeAllViews()
        val phase = if (round == 2) "错题重练 · 重新出题" else "首轮过一遍"
        content.addView(tv("【$phase】正在给 $n 个" + (if (poolDict) "单词本里的词" else "错词") + "造语境…", 16f, SkinManager.textMain(this)))
        content.addView(note("每道题都会写一段英文，再从这个词的多个义项里出 4 个选项。第二轮的语境和选项都重新写。"))
        tvLoading = tv("AI 正在出题… 0 / 1 批", 13f, SkinManager.brand(this))
        tvLoading!!.setPadding(0, dp(14), 0, 0)
        content.addView(tvLoading)
    }

    private fun renderEmpty() {
        content.removeAllViews()
        if (poolDict) {
            content.addView(tv("单词本还是空的", 18f, SkinManager.textMain(this), bold = true))
            content.addView(note("先导入一份单词本（不背单词的词书也能直接导），或者在不背单词里划词抓进来。这里会拿单词本里的词出阅读题。"))
        } else {
            content.addView(tv("错词本还是空的", 18f, SkinManager.textMain(this), bold = true))
            content.addView(note("错词本只收你真答错、收藏、手动加的词，和导入的单词本是分开的。先去背几个词再从这边练。"))
        }
        content.addView(primary("去导入单词本") {
            startActivity(Intent(this, ImportWordsActivity::class.java))
        })
    }

    /** 池里有词但都练过了（含二轮错题）：给出「重练」和「看记录」的出口，而不是卡在空页面 */
    private fun renderAllDone(poolSize: Int) {
        content.removeAllViews()
        val pool = if (poolDict) "单词本" else "错词本"
        content.addView(tv("$pool 里的词都练完了", 18f, SkinManager.textMain(this), bold = true))
        content.addView(
            note(
                "共 $poolSize 个词：首轮各过了一遍，首轮答错的词也进第二轮重新出过题。" +
                    "累计对 ${SenseRecord.lifetimeRight()} · 错 ${SenseRecord.lifetimeWrong()}（清记录也保留）。" +
                    "想再从头练一遍，就把这个池的练习记录清掉（不影响错词本、单词本本身和累计对错次数）。"
            )
        )
        content.addView(primary("重新练这 $poolSize 个词") {
            SenseRecord.clearPool(pool)
            paintBar()
            load(force = true)
        })
        content.addView(outline("查看答题记录（" + SenseRecord.size() + " 题）") {
            startActivity(Intent(this, SenseHistoryActivity::class.java))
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

        // v3.28：答题时就能把句子译成中文。译文里目标词留 ____，选项里的中文说法也被拦住，
        // 所以看得懂句子不等于能直接抄答案——这是这个功能唯一的设计难点。
        val trBox = LinearLayout(this)
        trBox.orientation = LinearLayout.VERTICAL
        content.addView(trBox)

        val btnTr = outline("看不懂？译成中文（答案词藏起来）") {}
        btnTr.setOnClickListener { askTranslate(q, trBox, btnTr) }
        content.addView(btnTr)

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

    // ---------------- 译成中文（v3.28） ----------------

    private fun trKey(q: Q): String = q.item.word + "|" + q.item.ctx.hashCode()

    private fun askTranslate(q: Q, box: LinearLayout, btn: MaterialButton?) {
        val key = trKey(q)
        trCache[key]?.let {
            showTr(box, it)
            btn?.visibility = View.GONE
            return
        }
        if (!Ai.available(this)) {
            showTrError(box, "还没填 API Key。翻译要靠模型现译，去「设置 → AI 服务」填一把再回来。")
            return
        }
        btn?.isEnabled = false
        btn?.text = "正在翻译…"
        box.removeAllViews()
        Thread {
            var tr: QuizTranslate.Tr? = null
            var err: String? = null
            try {
                tr = QuizTranslate.translate(this, q.item.word, q.item.ctx, q.options)
            } catch (e: Exception) {
                err = e.message ?: "翻译失败"
            }
            val got = tr
            val e2 = err
            ui.post {
                btn?.isEnabled = true
                btn?.text = "看不懂？译成中文（答案词藏起来）"
                if (got != null) {
                    trCache[key] = got
                    showTr(box, got)
                    btn?.visibility = View.GONE
                } else {
                    showTrError(box, e2 ?: "翻译失败")
                }
            }
        }.start()
    }

    private fun showTr(box: LinearLayout, tr: QuizTranslate.Tr) {
        box.removeAllViews()
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = cardBg()
        card.setPadding(dp(12), dp(10), dp(12), dp(10))
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(8)
        card.layoutParams = lp

        card.addView(tv("译文 · " + QuizTranslate.BLANK + " 就是题目问的那个词", 11.5f, SkinManager.textSub(this)))
        for (line in tr.lines) {
            val t = tv(line, 14f, SkinManager.textMain(this))
            t.setPadding(0, dp(4), 0, 0)
            card.addView(t)
        }
        if (tr.hint.isNotBlank()) {
            val h = tv("句子结构：" + tr.hint, 12.5f, SkinManager.textSub(this))
            h.setPadding(0, dp(8), 0, 0)
            card.addView(h)
        }
        box.addView(card)
    }

    private fun showTrError(box: LinearLayout, msg: String) {
        box.removeAllViews()
        val t = tv("翻译没成功：" + msg, 12.5f, RED)
        t.setPadding(0, dp(8), 0, 0)
        box.addView(t)
    }

    private fun choose(i: Int) {
        if (answered) return
        answered = true
        val q = qs[idx]
        val ok = i == q.answer
        if (ok) correctCount++ else wrongItems.add(q.item)
        if (idx < qAnswered.size) qAnswered[idx] = true

        // v3.17：每题落一条完整题目快照（语境/译文/正确释义/干扰项/依据 + 对错 + 轮次），退出不丢
        try {
            SenseRecord.add(
                word = q.item.word,
                ok = ok,
                picked = q.options.getOrElse(i) { "" },
                right = q.options.getOrElse(q.answer) { "" },
                ctx = q.item.ctx,
                pool = if (poolDict) "单词本" else "错词本",
                round = round,
                sense = q.item.sense,
                others = q.item.others,
                zh = q.item.zh,
                why = q.item.why
            )
        } catch (e: Exception) {
            LogStore.add("STORE", "答题记录写入失败：" + e.message)
        }
        // v3.20：答题进度随在途批次落盘，退出再进来从下一题接着答
        persistBatch()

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
        // 整批答完 → 在途批次关闭，下一批重新生成
        SenseBatch.clear()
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
        content.addView(outline("查看答题记录（共 " + SenseRecord.size() + " 题）") {
            startActivity(Intent(this, SenseHistoryActivity::class.java))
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

    override fun onResume() {
        super.onResume()
        // 从记录页回来（可能清了记录）→ 剩余数要重算；有在途批次就按最新记录重新对账
        if (!::barDict.isInitialized) return
        paintBar()
        if (SenseBatch.load() != null && !restoreBatch()) load(force = false)
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
    }
}
