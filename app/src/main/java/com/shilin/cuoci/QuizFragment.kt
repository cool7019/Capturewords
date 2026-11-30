package com.shilin.cuoci

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import java.util.Locale

/**
 * 复习：按 Leitner 盒子排队（到期才出现），三档自评
 * 「不认识 / 模糊 / 认识」，结果写进 ReviewStore，用来算掌握度和下次复习时间。
 */
class QuizFragment : Fragment() {

    /** 一次最多复习多少个，防止队列太长没耐心做完 */
    private val SESSION_MAX = 20

    private var queue: List<WordStore.Rec> = emptyList()
    private var index = 0
    private var judged = false
    private var knowCount = 0
    private var fuzzyCount = 0
    private val forgotList = ArrayList<WordStore.Rec>()

    private var tvWord: TextView? = null
    private var tvPhonetic: TextView? = null
    private var tvMeaning: TextView? = null
    private var tvHint: TextView? = null
    private var tvProgress: TextView? = null
    private var btnShow: Button? = null
    private var btnSpeak: Button? = null
    private var judgeRow: LinearLayout? = null

    private var tts: TextToSpeech? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_quiz, parent, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        tvWord = view.findViewById(R.id.tvWord)
        tvPhonetic = view.findViewById(R.id.tvPhonetic)
        tvMeaning = view.findViewById(R.id.tvMeaning)
        tvHint = view.findViewById(R.id.tvHint)
        tvProgress = view.findViewById(R.id.tvProgress)
        btnShow = view.findViewById(R.id.btnShow)
        btnSpeak = view.findViewById(R.id.btnSpeak)
        judgeRow = view.findViewById(R.id.judgeRow)

        ReviewStore.init(requireContext())

        tts = TextToSpeech(requireContext()) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
            }
        }

        btnShow?.setOnClickListener {
            if (judged) {
                // 判定完、看完释义，进入下一个词
                index++
                showCurrent()
            } else {
                // 没判定就想看释义：只翻释义，不算判分，判分按钮保留
                revealMeaningOnly()
            }
        }

        btnSpeak?.setOnClickListener {
            val w = queue.getOrNull(index)?.word ?: return@setOnClickListener
            tts?.speak(w, TextToSpeech.QUEUE_FLUSH, null, "cuoci")
        }

        view.findViewById<Button>(R.id.btnKnow).setOnClickListener {
            judge(ReviewStore.Q_KNOW)
            knowCount++
            afterJudge()
        }

        view.findViewById<Button>(R.id.btnFuzzy).setOnClickListener {
            judge(ReviewStore.Q_FUZZY)
            fuzzyCount++
            afterJudge()
        }

        view.findViewById<Button>(R.id.btnForgot).setOnClickListener {
            val r = queue.getOrNull(index)
            if (r != null) forgotList.add(r)
            judge(ReviewStore.Q_FAIL)
            afterJudge()
        }

        load()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && index >= queue.size) load()
    }

    override fun onDestroyView() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroyView()
    }

    private fun judge(q: Int) {
        val r = queue.getOrNull(index) ?: return
        ReviewStore.record(r.word, q)
    }

    private fun load() {
        val all = WordStore.allStats()
        val due = ReviewStore.dueWords(all)

        // 先复习到期的（含从没复习过的新错词），没有到期的才拿今天的词加练
        queue = if (due.isNotEmpty()) {
            due.take(SESSION_MAX).map {
                WordStore.Rec(it.word, "到期复习", it.lastTime, it.phonetic, it.meaning)
            }
        } else {
            WordStore.today()
        }

        index = 0
        knowCount = 0
        fuzzyCount = 0
        forgotList.clear()

        if (queue.isEmpty()) {
            tvWord?.text = "今天没有该复习的词"
            tvPhonetic?.text = ""
            tvMeaning?.visibility = View.GONE
            tvHint?.text = if (all.isEmpty())
                "先去「不背单词」背几个词吧" else "去背新的错词，或明天再来"
            judgeRow?.visibility = View.GONE
            btnShow?.visibility = View.GONE
            btnSpeak?.visibility = View.GONE
            tvProgress?.text = ""
            return
        }

        btnShow?.visibility = View.VISIBLE
        btnSpeak?.visibility = View.VISIBLE
        showCurrent()
    }

    private fun showCurrent() {
        if (index >= queue.size) {
            finishQuiz()
            return
        }
        val r = queue[index]
        judged = false
        tvWord?.text = r.word
        tvPhonetic?.text = r.phonetic
        tvMeaning?.text = if (r.meaning.isEmpty()) "（这个词没抓到释义）" else r.meaning
        tvMeaning?.visibility = View.GONE
        tvHint?.visibility = View.VISIBLE
        tvHint?.text = "认不认识这个词？直接选 不认识 / 模糊 / 认识"
        // 一上来就给三档判定，不用先点「看释义」——自评要在看到中文之前做，否则等于抄答案
        judgeRow?.visibility = View.VISIBLE
        btnShow?.text = "下一个 ›"
        btnShow?.visibility = View.GONE
        btnSpeak?.visibility = View.VISIBLE

        val total = WordStore.allStats().size
        tvProgress?.text = (index + 1).toString() + " / " + queue.size +
            " · 已掌握 " + ReviewStore.masteredCount() + "/" + total
    }

    /** 只看释义、不算判分：判分按钮留着，适合“实在想不起来但不想判成不认识”的犹豫场景。 */
    private fun revealMeaningOnly() {
        tvMeaning?.visibility = View.VISIBLE
        tvHint?.visibility = View.VISIBLE
        tvHint?.text = "先看清楚释义，再选 不认识 / 模糊 / 认识"
    }

    /** 判完之后再把释义亮出来对答案，然后出现「下一个」。 */
    private fun afterJudge() {
        judged = true
        tvMeaning?.visibility = View.VISIBLE
        tvHint?.visibility = View.VISIBLE
        tvHint?.text = "对一下释义。记住那个说不出来的地方，下一个。"
        judgeRow?.visibility = View.GONE
        btnSpeak?.visibility = View.GONE
        btnShow?.text = if (index + 1 >= queue.size) "看这轮结果 ›" else "下一个 ›"
        btnShow?.visibility = View.VISIBLE
    }

    private fun finishQuiz() {
        val total = queue.size
        val forgotCount = forgotList.size
        val all = WordStore.allStats().size
        val msg = "这轮共 " + total + " 个词\n\n" +
            "认识 " + knowCount + " 个 · 模糊 " + fuzzyCount + " 个 · 不认识 " + forgotCount + " 个\n" +
            "已掌握 " + ReviewStore.masteredCount() + " / " + all + " 个词\n\n" +
            "「认识」会拉长下次复习间隔（1→3→7→15→30 天），连续 5 次认识自动算已掌握。"

        if (!isAdded) return

        val builder = AlertDialog.Builder(requireContext())
            .setTitle("复习完成")
            .setMessage(msg)

        if (forgotCount > 0) {
            builder.setPositiveButton("再练没记住的（" + forgotCount + "）") { _, _ ->
                queue = ArrayList(forgotList)
                index = 0
                knowCount = 0
                fuzzyCount = 0
                forgotList.clear()
                showCurrent()
            }
        } else {
            builder.setPositiveButton("很好，全记住了") { _, _ ->
                load()
            }
        }

        builder.setNegativeButton("结束", null)
        builder.show()

        tvHint?.text = "这一轮结束了，可以再来一遍"
        tvHint?.visibility = View.VISIBLE
        tvMeaning?.visibility = View.GONE
        judgeRow?.visibility = View.GONE
        btnShow?.visibility = View.GONE
        tvProgress?.text = total.toString() + " / " + total
    }
}
