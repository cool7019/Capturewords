package com.shilin.cuoci

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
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
 * 高频错词例句：把「答错 ≥2 天」的词挑出来，每个词配一句例句 + 中文翻译。
 * 例句分普通 / 四级 / 六级三档，各档独立缓存、互不影响。
 */
class SentenceActivity : AppCompatActivity() {

    private var container: LinearLayout? = null
    private var tvSummary: TextView? = null
    private var tvLevelHint: TextView? = null
    private var btnGenerate: Button? = null

    private var tabNormal: TextView? = null
    private var tabCet4: TextView? = null
    private var tabCet6: TextView? = null

    private val ui = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    private var words: List<WordStore.Stat> = emptyList()
    private var level = SentenceGenerator.LEVEL_CET4
    private var busy = false
    /** 没有高频词时，临时用今天的错词顶上。 */
    private var usingToday = false
    private var pendingText = ""

    /** 「另存为」用的请求码：系统对话框里选目录 → 真写一个 txt 出去。 */
    private val REQ_SAVE = 2001

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sentence)
        WordStore.init(this)
        SentenceStore.init(this)
        title = "高频错词例句"

        container = findViewById(R.id.sentenceContainer)
        tvSummary = findViewById(R.id.tvSummary)
        tvLevelHint = findViewById(R.id.tvLevelHint)
        btnGenerate = findViewById(R.id.btnGenerate)
        tabNormal = findViewById(R.id.tabNormal)
        tabCet4 = findViewById(R.id.tabCet4)
        tabCet6 = findViewById(R.id.tabCet6)

        level = Prefs.sentenceLevel(this)
        tabNormal?.setOnClickListener { switchLevel(SentenceGenerator.LEVEL_NORMAL) }
        tabCet4?.setOnClickListener { switchLevel(SentenceGenerator.LEVEL_CET4) }
        tabCet6?.setOnClickListener { switchLevel(SentenceGenerator.LEVEL_CET6) }

        btnGenerate?.setOnClickListener { startGenerate(null) }
        findViewById<Button>(R.id.btnCopy).setOnClickListener { copyAll() }
        findViewById<Button>(R.id.btnSave).setOnClickListener { askSave() }
        findViewById<TextView>(R.id.tvHistoryEntry).setOnClickListener {
            startActivity(Intent(this, SentenceHistoryActivity::class.java))
        }

        load()
    }

    override fun onResume() {
        super.onResume()
        if (!busy) load()
    }

    private fun switchLevel(lv: Int) {
        if (lv == level || busy) return
        level = lv
        Prefs.setSentenceLevel(this, lv)
        load()
    }

    private fun load() {
        val high = WordStore.highFrequency()
        usingToday = high.isEmpty()
        words = if (usingToday) WordStore.statsOf(WordStore.todayKey()) else high
        render()
    }

    private fun render() {
        val box = container ?: return
        box.removeAllViews()

        styleTabs()

        if (words.isEmpty()) {
            tvSummary?.text = "还没有可以生成例句的词"
            tvLevelHint?.text = levelHint()
            val tv = TextView(this)
            tv.text = "今天还没有抓到错词，也没有高频词。\n\n" +
                "「高频错词」指同一个词在不同天被答错 2 次以上。先去「不背单词」背几个，\n" +
                "答错或点「模糊 / 忘记了」的词会自动进来。"
            tv.setTextColor(SkinManager.textSub(this))
            tv.textSize = 14f
            tv.setPadding(6, 20, 6, 20)
            box.addView(tv)
            btnGenerate?.isEnabled = false
            return
        }

        val done = words.count { SentenceStore.has(it.word, level) }
        val scope = if (usingToday) "今天 " + words.size + " 个错词（还没有高频词，先用今天这些）"
        else "共 " + words.size + " 个高频错词"
        tvSummary?.text = scope + " · " + SentenceGenerator.levelName(level) +
            "例句 " + done + " / " + words.size
        tvSummary?.setTextColor(SkinManager.textSub(this))
        tvLevelHint?.text = levelHint()

        btnGenerate?.isEnabled = true
        btnGenerate?.text = when {
            done >= words.size -> "本档已全部生成"
            done > 0 -> "补齐剩余 " + (words.size - done) + " 个"
            else -> "生成" + SentenceGenerator.levelName(level) + "例句"
        }

        for ((i, s) in words.withIndex()) {
            box.addView(buildCard(i + 1, s))
        }
    }

    private fun styleTabs() {
        val on = SkinManager.brand(this)
        val off = SkinManager.textTertiary(this)
        styleTab(tabNormal, level == SentenceGenerator.LEVEL_NORMAL, on, off)
        styleTab(tabCet4, level == SentenceGenerator.LEVEL_CET4, on, off)
        styleTab(tabCet6, level == SentenceGenerator.LEVEL_CET6, on, off)
        // 标题里带上当前档位，切档时一眼能看出来
        title = "错词例句 · " + SentenceGenerator.levelName(level)
    }

    private fun styleTab(tv: TextView?, active: Boolean, on: Int, off: Int) {
        tv ?: return
        tv.setTextColor(if (active) on else off)
        tv.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun levelHint(): String = when (level) {
        SentenceGenerator.LEVEL_CET4 -> "12–20 词 · 常见从句 · 四六级高频搭配"
        SentenceGenerator.LEVEL_CET6 -> "15–25 词 · 复杂句式 · 抽象/学术表达"
        else -> "8–14 词 · 简单句 · 日常语境"
    }

    private fun buildCard(no: Int, s: WordStore.Stat): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(0, 0, 0, 18)

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL

        val w = TextView(this)
        w.text = if (s.phonetic.isEmpty()) s.word else s.word + "  " + s.phonetic
        w.textSize = 19f
        w.setTextColor(SkinManager.textMain(this))
        w.setTypeface(null, Typeface.BOLD)
        w.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        head.addView(w)

        val cnt = TextView(this)
        cnt.text = "答错 " + s.count + " 次"
        cnt.textSize = 12f
        cnt.setTextColor(SkinManager.brand(this))
        head.addView(cnt)
        card.addView(head)

        if (s.meaning.isNotEmpty()) {
            val m = TextView(this)
            m.text = s.meaning
            m.textSize = 13f
            m.setTextColor(SkinManager.textSub(this))
            m.setPadding(0, 2, 0, 4)
            card.addView(m)
        }

        val entry = SentenceStore.get(s.word, level)
        if (entry == null) {
            val tv = TextView(this)
            tv.text = "还没有" + SentenceGenerator.levelName(level) + "例句，点下面的按钮生成"
            tv.textSize = 13f
            tv.setTextColor(SkinManager.textTertiary(this))
            tv.setPadding(0, 6, 0, 6)
            card.addView(tv)

            val other = otherLevels(s.word)
            if (other.isNotEmpty()) {
                val tv2 = TextView(this)
                tv2.text = "（" + other.joinToString("、") + "版已生成，切换上面标签可看）"
                tv2.textSize = 12f
                tv2.setTextColor(SkinManager.textTertiary(this))
                tv2.setPadding(0, 0, 0, 6)
                card.addView(tv2)
            }
        } else {
            val lvTag = TextView(this)
            lvTag.text = if (entry.time > 0)
                "【" + SentenceGenerator.levelName(entry.level) + "】 " + timeFmt.format(Date(entry.time))
            else "【" + SentenceGenerator.levelName(entry.level) + "】"
            lvTag.textSize = 12f
            lvTag.setTextColor(SkinManager.textTertiary(this))
            lvTag.setPadding(0, 4, 0, 0)
            card.addView(lvTag)

            val en = TextView(this)
            en.text = highlight(entry.english, s.word)
            en.textSize = 18f
            en.setTextColor(SkinManager.textMain(this))
            en.setLineSpacing(12f, 1f)
            en.setPadding(0, 6, 0, 8)
            en.setTextIsSelectable(true)
            card.addView(en)

            val zh = TextView(this)
            zh.text = if (entry.chinese.isEmpty()) "（模型没给翻译）" else entry.chinese
            zh.textSize = 15f
            zh.setTextColor(SkinManager.textSub(this))
            zh.setLineSpacing(9f, 1f)
            zh.setPadding(0, 4, 0, 8)
            zh.visibility = View.GONE
            card.addView(zh)

            val tools = LinearLayout(this)
            tools.orientation = LinearLayout.HORIZONTAL
            tools.gravity = Gravity.CENTER_VERTICAL

            val toggle = TextView(this)
            toggle.text = "显示译文"
            toggle.textSize = 13f
            toggle.setTextColor(SkinManager.brand(this))
            toggle.setPadding(0, 2, 20, 6)
            toggle.setOnClickListener {
                if (zh.visibility == View.GONE) {
                    zh.visibility = View.VISIBLE
                    toggle.text = "隐藏译文"
                } else {
                    zh.visibility = View.GONE
                    toggle.text = "显示译文"
                }
            }
            tools.addView(toggle)

            val brk = TextView(this)
            brk.text = "拆这一句 ›"
            brk.textSize = 13f
            brk.setTextColor(SkinManager.brand(this))
            brk.setTypeface(null, Typeface.BOLD)
            brk.setPadding(0, 2, 0, 6)
            brk.setOnClickListener {
                SentenceText.showBreakdown(this, entry.english)
            }
            tools.addView(brk)

            card.addView(tools)
        }

        card.setOnLongClickListener {
            showRegenerate(s)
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

    /** 这个词在其它难度档里是否已有例句。 */
    private fun otherLevels(word: String): List<String> {
        val out = ArrayList<String>()
        for (lv in intArrayOf(
            SentenceGenerator.LEVEL_NORMAL,
            SentenceGenerator.LEVEL_CET4,
            SentenceGenerator.LEVEL_CET6
        )) {
            if (lv == level) continue
            if (SentenceStore.has(word, lv)) out.add(SentenceGenerator.levelName(lv))
        }
        return out
    }

    private fun showRegenerate(s: WordStore.Stat) {
        AlertDialog.Builder(this)
            .setTitle(s.word)
            .setMessage(
                "重新生成这个词的" + SentenceGenerator.levelName(level) + "例句？会覆盖已有的那句" +
                    "（其他等级的不受影响）。"
            )
            .setPositiveButton("重新生成") { _, _ -> startGenerate(s.word) }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * single 为 null 时补齐当前等级缺的词；传入单词时只重做这一个（先删旧句）。
     */
    private fun startGenerate(single: String?) {
        if (busy) return
        if (!Ai.available(this)) {
            Toast.makeText(this, "还没配置 AI：去设置里选「DeepSeek / 腾讯混元」并填 Key", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }

        val todo: List<String> = if (single != null) {
            SentenceStore.remove(single, level)
            listOf(single)
        } else {
            words.map { it.word }.filter { !SentenceStore.has(it, level) }
        }
        if (todo.isEmpty()) {
            Toast.makeText(this, "这个等级的例句都生成过了，长按某个词可以单独重做", Toast.LENGTH_LONG).show()
            return
        }

        busy = true
        val btn = btnGenerate
        btn?.isEnabled = false
        val groups = (todo.size + SentenceGenerator.GROUP_SIZE - 1) / SentenceGenerator.GROUP_SIZE
        btn?.text = "生成中…（共 " + groups + " 组）"

        val genLevel = level
        Thread {
            try {
                val items = SentenceGenerator.generateAll(this@SentenceActivity, todo, genLevel) { done, total ->
                    ui.post { btn?.text = "生成中… " + done + "/" + total + " 组" }
                }
                SentenceStore.putAll(items)
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    busy = false
                    btn?.isEnabled = true
                    load()
                    val missed = todo.size - items.size
                    val msg = "已生成 " + items.size + " 条" +
                        SentenceGenerator.levelName(genLevel) + "例句" +
                        if (missed > 0) "，" + missed + " 个词没成功（可再点一次补）" else ""
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    busy = false
                    btn?.isEnabled = true
                    btn?.text = "生成例句"
                    Toast.makeText(this, "生成失败：" + e.message, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // ===== 保存 / 复制 =====

    private fun copyAll() {
        val text = buildText(false)
        if (text.isEmpty()) {
            Toast.makeText(this, "还没有可复制的例句", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("sentences", text))
        Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }

    /** 问一下要存当前档还是三档全存，再交给系统「另存为」对话框。 */
    private fun askSave() {
        if (words.isEmpty()) {
            Toast.makeText(this, "还没有可保存的内容", Toast.LENGTH_SHORT).show()
            return
        }
        val items = arrayOf(
            "只存当前档（" + SentenceGenerator.levelName(level) + "）",
            "三档全部存下来"
        )
        AlertDialog.Builder(this)
            .setTitle("保存成 txt 文件")
            .setItems(items) { _, which -> doSave(which == 1) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doSave(allLevels: Boolean) {
        val text = buildText(allLevels)
        if (text.isEmpty()) {
            Toast.makeText(this, "没有可保存的例句，先生成几句吧", Toast.LENGTH_SHORT).show()
            return
        }
        pendingText = text
        val part = if (allLevels) "三档合集" else SentenceGenerator.levelName(level)
        val name = "错词例句-" + part + "-" + WordStore.todayKey() + ".txt"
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

    /** 拼出导出/复制的纯文本；allLevels = true 时把这个词的三档句子都带上。 */
    private fun buildText(allLevels: Boolean): String {
        if (words.isEmpty()) return ""
        val sb = StringBuilder()
        if (allLevels) {
            sb.append("【错词例句 · 普通/四级/六级 · ").append(WordStore.todayKey()).append("】\n")
        } else {
            sb.append("【错词例句 · ").append(SentenceGenerator.levelName(level))
                .append(" · ").append(WordStore.todayKey()).append("】\n")
        }

        for (s in words) {
            sb.append("\n").append(s.word).append("（答错 ").append(s.count).append(" 次）")
            if (s.meaning.isNotEmpty()) sb.append(" ").append(s.meaning)
            sb.append("\n")

            if (allLevels) {
                var any = false
                for (lv in levels()) {
                    val e = SentenceStore.get(s.word, lv) ?: continue
                    any = true
                    sb.append("[").append(SentenceGenerator.levelName(lv)).append("] ")
                        .append(e.english).append("\n")
                    if (e.chinese.isNotEmpty()) {
                        sb.append("　　").append(e.chinese).append("\n")
                    }
                }
                if (!any) sb.append("（未生成）\n")
            } else {
                val e = SentenceStore.get(s.word, level)
                if (e == null) {
                    sb.append("（未生成）\n")
                } else {
                    sb.append(e.english).append("\n")
                    if (e.chinese.isNotEmpty()) sb.append(e.chinese).append("\n")
                }
            }
        }
        return sb.toString()
    }

    private fun levels(): IntArray = intArrayOf(
        SentenceGenerator.LEVEL_NORMAL,
        SentenceGenerator.LEVEL_CET4,
        SentenceGenerator.LEVEL_CET6
    )

    /** 把例句里的这个词（含词形变化）整词加粗。 */
    private fun highlight(text: String, word: String): CharSequence =
        WordHighlight.buildOne(text, word)
}
