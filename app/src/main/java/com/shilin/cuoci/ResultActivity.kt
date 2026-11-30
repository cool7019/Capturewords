package com.shilin.cuoci

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class ResultActivity : AppCompatActivity() {

    companion object {
        /** 生成结果放这里，避免用 Intent 传大对象。 */
        var parts: List<EssayGenerator.Part> = emptyList()

        /** 这批短文是哪一档（普通 / 四级 / 六级），用于标题。 */
        var levelLabel: String = ""

        fun open(activity: Context, list: List<EssayGenerator.Part>, level: Int) {
            parts = list
            levelLabel = EssayGenerator.levelName(level)
            activity.startActivity(Intent(activity, ResultActivity::class.java))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_result)
        title = if (levelLabel.isEmpty()) "今日短文" else "今日短文 · " + levelLabel

        val container = findViewById<LinearLayout>(R.id.resultContainer)
        val tvSummary = findViewById<TextView>(R.id.tvSummary)

        if (parts.isEmpty()) {
            tvSummary.text = "没有生成结果"
            return
        }

        val totalWords = parts.sumOf { it.words.size }
        val missingAll = parts.flatMap { it.missing }
        val lvText = if (levelLabel.isEmpty()) "" else levelLabel + "短文 · "
        if (missingAll.isEmpty()) {
            tvSummary.text = lvText + "共 " + totalWords + " 个错词，分 " + parts.size + " 组 · ✅ 全部包含"
            tvSummary.setTextColor(0xFF1B7F28.toInt())
        } else {
            tvSummary.text = lvText + "共 " + totalWords + " 个错词，分 " + parts.size + " 组 · ⚠️ 未包含：" + missingAll.joinToString(", ")
            tvSummary.setTextColor(0xFFB3261E.toInt())
        }

        for ((index, p) in parts.withIndex()) {
            container.addView(buildCard(index + 1, p))
        }

        findViewById<Button>(R.id.btnShare).setOnClickListener {
            val i = Intent(Intent.ACTION_SEND)
            i.type = "text/plain"
            i.putExtra(Intent.EXTRA_SUBJECT, "错词捕手 · " + WordStore.todayKey())
            i.putExtra(Intent.EXTRA_TEXT, buildFullText())
            startActivity(Intent.createChooser(i, "分享到"))
        }

        findViewById<Button>(R.id.btnCopyAll).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("essay", buildFullText()))
            Toast.makeText(this, "全文已复制", Toast.LENGTH_SHORT).show()
        }
    }

    /** 拼出用于分享/复制的完整文本。 */
    private fun buildFullText(): String {
        val sb = StringBuilder()
        sb.append("【错词捕手 · ").append(WordStore.todayKey())
        if (levelLabel.isNotEmpty()) sb.append(" · ").append(levelLabel).append("短文")
        sb.append("】\n\n")
        val allWords = parts.flatMap { it.words }
        sb.append("今日错词（").append(allWords.size).append("）：")
            .append(allWords.joinToString("、")).append("\n")

        for ((i, p) in parts.withIndex()) {
            sb.append("\n—— 短文 ").append(i + 1).append(" ——\n")
            sb.append(p.english).append("\n")
            if (p.chinese.isNotEmpty()) {
                sb.append("\n").append(p.chinese).append("\n")
            }
        }
        return sb.toString()
    }

    private fun buildCard(no: Int, p: EssayGenerator.Part): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(0, 0, 0, 28)

        val head = TextView(this)
        head.text = "短文 " + no + " · " + p.words.size + " 个词"
        head.textSize = 14f
        head.setTextColor(0xFF888888.toInt())
        card.addView(head)

        val hint = SentenceText.hint(this, "点句子看这句的译文（再点收起）· 长按句子出「拆骨」：主谓宾 / 断句 / 修饰 / 逐段直译")
        card.addView(hint)

        val enBox = LinearLayout(this)
        enBox.orientation = LinearLayout.VERTICAL
        enBox.setPadding(0, 0, 0, dp(6))
        card.addView(enBox)
        SentenceText.renderRows(this, enBox, p.english, p.chinese, p.words) { one ->
            SentenceText.showBreakdown(this, one)
        }

        val divider = View(this)
        divider.setBackgroundColor(0xFFEEEEEE.toInt())
        divider.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 1
        )
        card.addView(divider)

        return card
    }

    /** 把短文里的错词（含词形变化）整词加粗。 */
    private fun highlight(text: String, words: List<String>): CharSequence =
        WordHighlight.build(text, words)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
