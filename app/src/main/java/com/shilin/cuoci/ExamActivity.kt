package com.shilin.cuoci

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 四六级阅读套题：选难度和题型 → AI 出题 → 预览 → 导出 .docx / 分享 / 复制。
 * 全部题目正文落盘到 exams.json，关掉再进来还能从「生成记录」里翻出来重导。
 */
class ExamActivity : AppCompatActivity() {

    private val REQ_SAVE = 21

    private var level = ExamGen.LV4
    private var type = ExamGen.TYPE_BOTH

    private var chipLv4: TextView? = null
    private var chipLv6: TextView? = null
    private var chipLong: TextView? = null
    private var chipCare: TextView? = null
    private var chipBoth: TextView? = null
    private var tvTip: TextView? = null
    private var btnGen: Button? = null
    private var tvProgress: TextView? = null
    private var cardPreview: LinearLayout? = null
    private var boxPreview: LinearLayout? = null
    private var boxHistory: LinearLayout? = null

    private var current: ExamStore.Item? = null

    private val handler = Handler(Looper.getMainLooper())
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_exam)

        ExamStore.init(this)
        WordStore.init(this)
        level = Prefs.examLevel(this)
        type = Prefs.examType(this)

        chipLv4 = findViewById(R.id.chipLv4)
        chipLv6 = findViewById(R.id.chipLv6)
        chipLong = findViewById(R.id.chipLong)
        chipCare = findViewById(R.id.chipCare)
        chipBoth = findViewById(R.id.chipBoth)
        tvTip = findViewById(R.id.tvTip)
        btnGen = findViewById(R.id.btnGen)
        tvProgress = findViewById(R.id.tvProgress)
        cardPreview = findViewById(R.id.cardPreview)
        boxPreview = findViewById(R.id.boxPreview)
        boxHistory = findViewById(R.id.boxHistory)

        chipLv4?.setOnClickListener { if (!busy) { level = ExamGen.LV4; sync() } }
        chipLv6?.setOnClickListener { if (!busy) { level = ExamGen.LV6; sync() } }
        chipLong?.setOnClickListener { if (!busy) { type = ExamGen.TYPE_LONG; sync() } }
        chipCare?.setOnClickListener { if (!busy) { type = ExamGen.TYPE_CARE; sync() } }
        chipBoth?.setOnClickListener { if (!busy) { type = ExamGen.TYPE_BOTH; sync() } }

        btnGen?.setOnClickListener { gen() }
        findViewById<Button>(R.id.btnWord).setOnClickListener { saveAs() }
        findViewById<Button>(R.id.btnShareWord).setOnClickListener { shareWord() }
        findViewById<Button>(R.id.btnCopyQ).setOnClickListener { copy(true) }
        findViewById<Button>(R.id.btnCopyA).setOnClickListener { copy(false) }

        sync()
        renderHistory()
    }

    // ==================== 选项 / 提示 ====================

    private fun sync() {
        Prefs.setExamLevel(this, level)
        Prefs.setExamType(this, type)
        val on = SkinManager.brand(this)
        val off = SkinManager.textMain(this)

        styleChip(chipLv4, level == ExamGen.LV4, on, off)
        styleChip(chipLv6, level == ExamGen.LV6, on, off)
        styleChip(chipLong, type == ExamGen.TYPE_LONG, on, off)
        styleChip(chipCare, type == ExamGen.TYPE_CARE, on, off)
        styleChip(chipBoth, type == ExamGen.TYPE_BOTH, on, off)

        tvTip?.text = tipText()
    }

    private fun styleChip(tv: TextView?, sel: Boolean, on: Int, off: Int) {
        tv ?: return
        tv.setTextColor(if (sel) on else off)
        tv.setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
        tv.setBackgroundResource(if (sel) R.drawable.bg_soft else 0)
    }

    private fun tipText(): String {
        val six = level == ExamGen.LV6
        val base = if (six)
            "六级：长篇 1300–1500 词、15 段 A–O；仔细阅读 2 篇各 400–450 词，长难句更多。" else
            "四级：长篇 1000–1200 词、15 段 A–O；仔细阅读 2 篇各 300–360 词，句式较平。"
        val body = when (type) {
            ExamGen.TYPE_LONG -> "本次只出长篇阅读（10 条段落信息匹配，36–45）。"
            ExamGen.TYPE_CARE -> "本次只出仔细阅读（2 篇 × 5 题，46–55）。"
            else -> "本次出整套：长篇 10 题 + 仔细 10 题，共 20 题，够做一次完整阅读专项。"
        }
        val cost = if (type == ExamGen.TYPE_BOTH) "整套要连调两次模型（长篇一次、仔细一次），大概 20–40 秒。"
        else "单题型一次调用，大概 10–20 秒。"
        val pool = ExamGen.wordPool()
        val poolLine = if (pool.isEmpty())
            "词汇池：库里还没有错词，这次按正常真题出；等记了错词再来，就会优先用上它们。"
        else
            "词汇池：会带上你记错的 " + pool.size + " 个词（错得最多的排前面），让模型尽量写进文章和题目里；用不上的不强塞。"
        return base + "\n" + body + "\n" + cost + "\n" + poolLine + "\n出完会自动存进「生成记录」，可随时重导 Word。"
    }

    // ==================== 生成 ====================

    private fun gen() {
        if (busy) return
        val ctx = this
        if (!Ai.available(ctx)) {
            Toast.makeText(ctx, "先去「我的 → 设置」填 API Key", Toast.LENGTH_LONG).show()
            return
        }
        busy = true
        btnGen?.isEnabled = false
        btnGen?.text = "生成中…"
        tvProgress?.visibility = View.VISIBLE
        tvProgress?.text = "正在出题，别退出…"

        val words = ExamGen.wordPool()
        Thread {
            var err: String? = null
            var longPaper: ExamGen.LongPaper? = null
            var care: List<ExamGen.Care>? = null
            try {
                if (type == ExamGen.TYPE_LONG || type == ExamGen.TYPE_BOTH) {
                    handler.post { tvProgress?.text = "正在写长篇阅读（15 段 + 10 条 statement）…" }
                    longPaper = ExamGen.genLong(ctx, level, words)
                }
                if (type == ExamGen.TYPE_CARE || type == ExamGen.TYPE_BOTH) {
                    handler.post { tvProgress?.text = "正在写仔细阅读（2 篇 + 10 道选择题）…" }
                    care = ExamGen.genCare(ctx, level, words)
                }
            } catch (e: Exception) {
                err = e.message ?: e.javaClass.simpleName
            }

            handler.post {
                busy = false
                btnGen?.isEnabled = true
                btnGen?.text = "再生成一套（AI）"
                tvProgress?.visibility = View.GONE

                if (err != null) {
                    AlertDialog.Builder(ctx)
                        .setTitle("生成失败")
                        .setMessage("原因：$err\n\n常见情况：Key 没填 / 模型名不对 / 网络超时。可以只重试一个题型，省时间。")
                        .setPositiveButton("知道了", null)
                        .show()
                    return@post
                }

                val keepLong = longPaper ?: current?.let {
                    ExamGen.LongPaper(it.longTitle, it.longParas, it.longStmts)
                }
                val keepCare = care ?: current?.let { it.care }

                if ((keepLong == null || keepLong.paras.isEmpty()) && (keepCare == null || keepCare.isEmpty())) {
                    Toast.makeText(ctx, "模型没返回有效内容，再试一次", Toast.LENGTH_LONG).show()
                    return@post
                }

                val texts = ArrayList<String>()
                keepLong?.let { lp ->
                    texts.add(lp.title)
                    texts.addAll(lp.paras)
                    for (s in lp.stmts) {
                        texts.add(s.stem)
                        texts.addAll(s.opts)
                    }
                }
                keepCare?.forEach { c ->
                    texts.add(c.title)
                    texts.add(c.body)
                    for (q in c.qs) {
                        texts.add(q.stem)
                        texts.addAll(q.opts)
                    }
                }
                val used = ExamGen.usedWords(words, texts)
                val item = ExamStore.Item(
                    System.currentTimeMillis(),
                    WordStore.todayKey(),
                    level,
                    type,
                    if (level == ExamGen.LV6) "CET-6" else "CET-4",
                    keepLong?.title ?: "",
                    keepLong?.paras ?: emptyList(),
                    keepLong?.stmts ?: emptyList(),
                    keepCare ?: emptyList(),
                    words.size,
                    used.size
                )
                ExamStore.add(item)
                show(item)
                renderHistory()
            }
        }.start()
    }

    // ==================== 预览 ====================

    private fun show(item: ExamStore.Item) {
        current = item
        val box = boxPreview ?: return
        box.removeAllViews()
        cardPreview?.visibility = View.VISIBLE
        val ctx = this

        box.addView(label("大学英语" + ExamGen.levelName(item.level) + " · " + ExamGen.typeName(item.type), 13f, SkinManager.textSub(ctx)))
        box.addView(txt(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(item.id)) +
            "　共 " + (item.longStmts.size + item.care.sumOf { it.qs.size }) + " 题", 12f, SkinManager.textTertiary(ctx)))
        if (item.poolSize > 0) {
            val cov = if (item.usedCount > 0)
                "错词覆盖：用上了 " + item.usedCount + " / " + item.poolSize + " 个你记错的词"
            else
                "错词覆盖：0 / " + item.poolSize + "，这次没自然塞进去，可以再生成一套试试"
            box.addView(txt(cov, 12f, if (item.usedCount > 0) SkinManager.brand(ctx) else SkinManager.textTertiary(ctx)))
        }

        if (item.longParas.isNotEmpty()) {
            box.addView(section("Part I　长篇阅读（段落信息匹配）", 15f))
            box.addView(txt("从 A–O 里选出每条信息出自哪一段，可重复。", 12f, SkinManager.textSub(ctx)))
            if (item.longTitle.isNotBlank()) box.addView(txt(item.longTitle, 15f, SkinManager.brand(ctx), true))
            for (p in item.longParas) box.addView(txt(p, 15f, SkinManager.textMain(ctx)))
            box.addView(txt("Questions 36–45", 14f, SkinManager.textSub(ctx), true))
            for ((i, s) in item.longStmts.withIndex()) {
                box.addView(txt((36 + i).toString() + ".　" + ExamGen.cleanStem(s.stem) + "　（　　）", 15f, SkinManager.textMain(ctx)))
            }
        }

        if (item.care.isNotEmpty()) {
            val part = if (item.longParas.isEmpty()) "Part I" else "Part II"
            box.addView(section(part + "　仔细阅读（Section C）", 15f))
            var no = 46
            for ((i, c) in item.care.withIndex()) {
                val name = if (c.title.isNotBlank()) c.title else if (i == 0) "Passage One" else "Passage Two"
                box.addView(txt(name, 15f, SkinManager.brand(ctx), true))
                box.addView(txt(c.body, 15f, SkinManager.textMain(ctx)))
                for (q in c.qs) {
                    box.addView(txt(no.toString() + ".　" + ExamGen.cleanStem(q.stem), 15f, SkinManager.textMain(ctx)))
                    for (o in q.opts) box.addView(txt("　" + o, 14f, SkinManager.textSub(ctx)))
                    no++
                }
            }
        }

        // 答案速查
        box.addView(section("答案速查", 15f))
        if (item.longStmts.isNotEmpty()) {
            box.addView(txt("36–45：" + item.longStmts.joinToString("  ") { it.answer }, 14f, SkinManager.textMain(ctx), true))
        }
        if (item.care.isNotEmpty()) {
            val keys = ArrayList<String>()
            for (c in item.care) for (q in c.qs) keys.add(q.answer)
            box.addView(txt("46–55：" + keys.joinToString("  "), 14f, SkinManager.textMain(ctx), true))
        }
        box.addView(txt("完整解析在导出的 Word「答案与解析」页里。", 12f, SkinManager.textTertiary(ctx)))
    }

    private fun label(text: String, size: Float, color: Int): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = size
        tv.setTextColor(color)
        return tv
    }

    private fun txt(text: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = size
        tv.setTextColor(color)
        tv.setLineSpacing(dp(3f).toFloat(), 1f)
        if (bold) tv.setTypeface(null, Typeface.BOLD)
        tv.setPadding(0, dp(6f), 0, dp(2f))
        return tv
    }

    private fun section(text: String, size: Float): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = size
        tv.setTypeface(null, Typeface.BOLD)
        tv.setTextColor(SkinManager.brand(this))
        tv.setPadding(0, dp(16f), 0, dp(6f))
        return tv
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    // ==================== 历史 ====================

    private fun renderHistory() {
        val box = boxHistory ?: return
        box.removeAllViews()
        val items = ExamStore.all()
        if (items.isEmpty()) {
            val tv = TextView(this)
            tv.text = "还没有记录。生成第一套后会出现在这里。"
            tv.textSize = 13f
            tv.setTextColor(SkinManager.textTertiary(this))
            tv.setPadding(0, dp(14f), 0, dp(14f))
            box.addView(tv)
            return
        }
        for ((i, item) in items.withIndex()) {
            if (i > 0) {
                val d = View(this)
                d.setBackgroundColor(SkinManager.line(this))
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                d.layoutParams = lp
                box.addView(d)
            }
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, dp(12f), 0, dp(12f))
            row.setBackgroundColor(0x00000000)

            val title = TextView(this)
            title.text = ExamGen.levelName(item.level) + " · " + ExamGen.typeName(item.type) +
                " · " + (item.longStmts.size + item.care.sumOf { c -> c.qs.size }) + " 题"
            title.textSize = 14f
            title.setTypeface(null, Typeface.BOLD)
            title.setTextColor(SkinManager.textMain(this))

            val sub = TextView(this)
            sub.text = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(item.id)) +
                if (item.longTitle.isNotBlank()) "　" + item.longTitle else ""
            sub.textSize = 12f
            sub.setTextColor(SkinManager.textTertiary(this))
            sub.setPadding(0, dp(3f), 0, 0)

            row.addView(title)
            row.addView(sub)
            row.setOnClickListener { show(item) }
            row.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setTitle("删除这套题？")
                    .setMessage("只删本地记录，不影响已经导出的 Word。")
                    .setPositiveButton("删除") { _, _ ->
                        ExamStore.remove(item.id)
                        if (current?.id == item.id) {
                            current = null
                            cardPreview?.visibility = View.GONE
                        }
                        renderHistory()
                    }
                    .setNegativeButton("取消", null)
                    .show()
                true
            }
            box.addView(row)
        }
    }

    // ==================== 导出 / 分享 / 复制 ====================

    private fun saveAs() {
        val item = current ?: return
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        i.putExtra(Intent.EXTRA_TITLE, ExamDocx.fileName(item))
        try {
            startActivityForResult(i, REQ_SAVE)
        } catch (e: Exception) {
            Toast.makeText(this, "这台设备没有「保存文件」界面，改用「分享 Word」", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE) return
        val item = current ?: return
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            var ok = false
            var msg = ""
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    ExamDocx.write(item, out)
                }
                ok = true
            } catch (e: Exception) {
                msg = e.message ?: e.javaClass.simpleName
            }
            handler.post {
                if (ok) Toast.makeText(this, "已保存：" + ExamDocx.fileName(item), Toast.LENGTH_LONG).show()
                else AlertDialog.Builder(this).setTitle("保存失败").setMessage(msg).setPositiveButton("知道了", null).show()
            }
        }.start()
    }

    private fun shareWord() {
        val item = current ?: return
        Thread {
            var file: File? = null
            var msg = ""
            try {
                val dir = File(cacheDir, "exam")
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, ExamDocx.fileName(item))
                ExamDocx.writeToFile(item, f)
                file = f
            } catch (e: Exception) {
                msg = e.message ?: e.javaClass.simpleName
            }
            handler.post {
                val f = file
                if (f == null) {
                    Toast.makeText(this, "生成 Word 失败：$msg", Toast.LENGTH_LONG).show()
                    return@post
                }
                val uri = FileProvider.getUriForFile(this, "com.shilin.cuoci.fileprovider", f)
                val i = Intent(Intent.ACTION_SEND)
                i.type = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                i.putExtra(Intent.EXTRA_STREAM, uri)
                i.putExtra(Intent.EXTRA_SUBJECT, ExamDocx.fileName(item))
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    startActivity(Intent.createChooser(i, "把 Word 发到"))
                } catch (e: Exception) {
                    Toast.makeText(this, "没有能接收 Word 的应用（装个 WPS / 微信再试）", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun copy(question: Boolean) {
        val item = current ?: return
        val text = if (question) ExamDocx.plainQuestions(item) else ExamDocx.plainAnswers(item)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(if (question) "阅读题" else "答案", text))
        Toast.makeText(this, if (question) "题目已复制" else "答案已复制", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
