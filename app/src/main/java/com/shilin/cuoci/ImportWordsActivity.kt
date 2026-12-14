package com.shilin.cuoci

import android.app.DatePickerDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 导入单词本（v3.4）。
 *
 * 干三件事：把外部词表读进来 → 先在页面上给一份预览（能导入多少、跳过多少、哪些认不出）
 * → 用户确认后才写进单词本，写错了还能一键撤销。
 *
 * 解析规则全在 [WordBookImport] 里，这里只管选文件、贴文本和落盘。
 */
class ImportWordsActivity : AppCompatActivity() {

    private lateinit var tvTarget: TextView
    private lateinit var tvResult: TextView
    private lateinit var tvSample: TextView
    private lateinit var tvUndo: TextView
    private lateinit var tvHarvest: TextView
    private lateinit var btnImport: Button
    private lateinit var btnUndo: Button
    private lateinit var btnHarvest: Button
    private lateinit var btnHarvestStop: Button
    private lateinit var chkOverlap: CheckBox

    private var preview: WordBookImport.Preview? = null
    private var targetDay = ""
    private val main = Handler(Looper.getMainLooper())
    private var busy = false
    /** 已经拿来做过预览的那次抓取（用 startedAt 当版本号），避免重复刷预览 */
    private var harvestConsumed = -1L
    private val tick = object : Runnable {
        override fun run() {
            refreshHarvest()
            if (WordHarvest.running) main.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        WordStore.init(this)
        ReviewStore.init(this)
        targetDay = DayUtil.todayKey()

        val scroll = ScrollView(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(12), dp(16), dp(20))
        scroll.addView(root)

        val head = TextView(this)
        head.text = "三个来源：从「不背单词」单词列表抓整本词书、导入 txt / csv / json 文件、或从词书图片 / 截图识别单词。\n" +
            "三种都先预览、再落盘；导进来的词会进单词本，跟抓错的词一样参与例句、短文、拆句和统计。"
        head.textSize = 13f
        head.setTextColor(SkinManager.textSub(this))
        head.setLineSpacing(dp(4).toFloat(), 1f)
        root.addView(head)

        // --- 方式一：直接从不背单词抓词书 ---
        val t1 = TextView(this)
        t1.text = "① 直接从「不背单词」抓词书"
        t1.textSize = 16f
        t1.setTypeface(t1.typeface, android.graphics.Typeface.BOLD)
        t1.setTextColor(SkinManager.textMain(this))
        t1.setPadding(dp(2), dp(18), dp(2), dp(6))
        root.addView(t1)

        tvHarvest = TextView(this)
        tvHarvest.textSize = 13.5f
        tvHarvest.setTextColor(SkinManager.textSub(this))
        tvHarvest.setLineSpacing(dp(4).toFloat(), 1f)
        tvHarvest.text = "把整本词书一次性导进来：App 用无障碍服务在「不背单词」的单词列表页自动一屏一屏往下抄，不碰它的数据库、不需要 root，也不用你手动导出文件。"
        root.addView(tvHarvest)

        btnHarvest = Button(this)
        btnHarvest.text = "开始抓取整本词书"
        btnHarvest.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        btnHarvest.setPadding(0, dp(6), 0, 0)
        btnHarvest.setOnClickListener { confirmHarvest() }
        root.addView(btnHarvest)

        btnHarvestStop = Button(this)
        btnHarvestStop.text = "停止抓取，先看看抓到多少"
        btnHarvestStop.visibility = View.GONE
        btnHarvestStop.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        btnHarvestStop.setOnClickListener {
            CuociAccessibilityService.instance?.stopHarvest("你点了停止")
            refreshHarvest()
        }
        root.addView(btnHarvestStop)

        val t2 = TextView(this)
        t2.text = "② 或者导入文件 / 粘贴文本"
        t2.textSize = 16f
        t2.setTypeface(t2.typeface, android.graphics.Typeface.BOLD)
        t2.setTextColor(SkinManager.textMain(this))
        t2.setPadding(dp(2), dp(20), dp(2), dp(6))
        root.addView(t2)

        // --- 三个入口按钮 ---
        val row1 = LinearLayout(this)
        row1.orientation = LinearLayout.HORIZONTAL
        row1.setPadding(0, dp(12), 0, 0)

        val btnPick = Button(this)
        btnPick.text = "选文件"
        btnPick.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnPick.setOnClickListener { pickFile() }

        val btnPaste = Button(this)
        btnPaste.text = "粘贴文本"
        btnPaste.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnPaste.setOnClickListener { showPasteDialog() }

        val btnHelp = Button(this)
        btnHelp.text = "看格式"
        btnHelp.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnHelp.setOnClickListener { showHelp() }

        row1.addView(btnPick)
        row1.addView(btnPaste)
        row1.addView(btnHelp)
        root.addView(row1)

        // --- 图片识别（v3.9）：截图 / 词书图片里读出单词 ---
        val btnImage = Button(this)
        btnImage.text = "从图片识别单词（截图也行）"
        btnImage.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        btnImage.setPadding(0, dp(6), 0, 0)
        btnImage.setOnClickListener { pickImage() }
        root.addView(btnImage)

        // v3.26.1：自定义词书没有网页接口，改成「在不背单词里截图 → 一键识别最新截图」
        val btnShot = Button(this)
        btnShot.text = "识别最新截图（自定义词书用这个）"
        btnShot.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        btnShot.setPadding(0, dp(6), 0, 0)
        btnShot.setOnClickListener { useLatestScreenshot() }
        root.addView(btnShot)

        val tvImageHint = TextView(this)
        tvImageHint.text = "选一张清晰的词书 / 单词表 / 试卷截图或照片，离线双引擎识别（ML Kit 英文 + Tesseract 中英混排），下面走和文件导入一样的预览、去重、落盘。\n" +
            "自定义词书（如「四级备考（陌生单词）」）网页端拿不到，就在不背单词里把那页词表截一张图，回来点「识别最新截图」。"
        tvImageHint.textSize = 12f
        tvImageHint.setTextColor(SkinManager.textTertiary(this))
        tvImageHint.setPadding(dp(2), dp(6), dp(2), 0)
        root.addView(tvImageHint)

        // --- 目标日期 ---
        tvTarget = TextView(this)
        tvTarget.textSize = 15f
        tvTarget.setTextColor(SkinManager.textMain(this))
        tvTarget.setPadding(dp(2), dp(14), dp(2), dp(4))
        root.addView(tvTarget)

        val row2 = LinearLayout(this)
        row2.orientation = LinearLayout.HORIZONTAL

        btnImport = Button(this)
        btnImport.text = "导入"
        btnImport.isEnabled = false
        btnImport.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2.2f)
        btnImport.setOnClickListener { doImport() }

        val btnDate = Button(this)
        btnDate.text = "改日期"
        btnDate.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnDate.setOnClickListener { pickDate() }

        row2.addView(btnImport)
        row2.addView(btnDate)
        root.addView(row2)

        chkOverlap = CheckBox(this)
        chkOverlap.text = "重叠词也补音标/释义（这些词已在单词本里）"
        chkOverlap.textSize = 13f
        chkOverlap.setTextColor(SkinManager.textSub(this))
        chkOverlap.visibility = View.GONE
        chkOverlap.setOnCheckedChangeListener { _, _ -> refreshImportButton(preview) }
        root.addView(chkOverlap)

        // --- 预览区 ---
        tvResult = TextView(this)
        tvResult.textSize = 14f
        tvResult.setTextColor(SkinManager.textMain(this))
        tvResult.setLineSpacing(dp(5).toFloat(), 1f)
        tvResult.setPadding(dp(2), dp(14), dp(2), 0)
        root.addView(tvResult)

        tvSample = TextView(this)
        tvSample.textSize = 13f
        tvSample.setTextColor(SkinManager.textSub(this))
        tvSample.setLineSpacing(dp(4).toFloat(), 1f)
        tvSample.setPadding(dp(2), dp(8), dp(2), 0)
        root.addView(tvSample)

        // --- 撤销区 ---
        tvUndo = TextView(this)
        tvUndo.textSize = 12.5f
        tvUndo.setTextColor(SkinManager.textTertiary(this))
        tvUndo.setPadding(dp(2), dp(18), dp(2), dp(4))
        root.addView(tvUndo)

        btnUndo = Button(this)
        btnUndo.text = "撤销上次导入"
        btnUndo.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        btnUndo.setOnClickListener { confirmUndo() }
        root.addView(btnUndo)

        val foot = TextView(this)
        foot.text = "导入只新增、不覆盖：本机已有记录（单词本 / 错词 / 收藏）的词会跳过；勾选「重叠词也补音标/释义」后，才会补全已有词缺失的音标或释义。"
        foot.textSize = 12f
        foot.setTextColor(SkinManager.textTertiary(this))
        foot.setPadding(dp(2), dp(16), dp(2), 0)
        root.addView(foot)

        setContentView(scroll)
        refreshHeader()
    }

    // ---------------- 方式一：抓「不背单词」的词书 ----------------

    private fun confirmHarvest() {
        val svc = CuociAccessibilityService.instance
        if (svc == null) {
            AlertDialog.Builder(this)
                .setTitle("先打开无障碍服务")
                .setMessage(
                    "抓词书靠无障碍服务读「不背单词」屏幕上的文字，得先在系统设置里把它打开" +
                        "（本 App 平时抓错词也是靠它）。"
                )
                .setPositiveButton("去打开") { _, _ ->
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    } catch (e: Exception) {
                        toast("打不开系统设置，手动去：设置 → 无障碍")
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("怎么抓")
            .setMessage(
                "1. 点「开始」，然后切到「不背单词」\n" +
                    "2. 进到 词书 → 当前词书 → 单词列表（能看到一整屏英文单词的那页）\n" +
                    "3. 停在那页别动，App 会自己一屏一屏往下翻\n" +
                    "4. 抓完（或到底）切回来，词会进下面的预览，确认后再导入\n\n" +
                    "抓的只是屏幕上显示的文字：不改「不背单词」里的任何数据，也不需要 root。"
            )
            .setPositiveButton("开始") { _, _ -> beginHarvest() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun beginHarvest() {
        val svc = CuociAccessibilityService.instance
        if (svc == null) {
            toast("无障碍服务没开启：去系统设置 → 无障碍打开后再抓")
            return
        }
        WordHarvest.reset()
        harvestConsumed = -1L
        svc.startHarvest()
        btnHarvestStop.visibility = View.VISIBLE
        toast("已开始：现在切到「不背单词」的单词列表页")
        main.removeCallbacks(tick)
        main.postDelayed(tick, 800L)
    }

    private fun refreshHarvest() {
        if (!::tvHarvest.isInitialized) return
        val n = WordHarvest.count()
        if (WordHarvest.running) {
            btnHarvestStop.visibility = View.VISIBLE
            tvHarvest.text = "抓取中：已抓 " + n + " 个词 · 滚动 " + WordHarvest.scrolls + " 次\n" + WordHarvest.hint
            return
        }
        btnHarvestStop.visibility = View.GONE
        if (WordHarvest.startedAt <= 0L) return

        if (n > 0) {
            val why = if (WordHarvest.finishReason.isBlank()) "已停止" else WordHarvest.finishReason
            tvHarvest.text = "抓取结束：共 " + n + " 个词（" + why + "）\n" +
                "已经按单词本去重做成预览，确认没问题就点下面的导入。"
            if (harvestConsumed != WordHarvest.startedAt) {
                harvestConsumed = WordHarvest.startedAt
                useHarvest()
            }
        } else {
            tvHarvest.text = zeroHarvestMessage()
        }
    }

    /** 抓词 0 个时分三种情况：无障碍没开 / 页面不对 / 页面在但读不到词，提示各不相同。 */
    private fun zeroHarvestMessage(): String {
        val why = if (WordHarvest.finishReason.isBlank()) "已停止" else WordHarvest.finishReason
        if (CuociAccessibilityService.instance == null) {
            return "无障碍服务没开启：去系统设置 → 无障碍，把本 App 的开关打开后再抓。"
        }
        if (why.contains("前台") || why.contains("没到前台")) {
            return "页面不对：先切到「不背单词」，进到能看到一整屏英文单词的单词列表页再抓。"
        }
        return "抓到 0 个词（" + why + "）：确认停在单词列表页，一屏全是英文单词、上下能滑动；" +
            "读不到的词可以截图后用「图片识别」导入。"
    }

    /** 把抓到的词做成预览，后面走和文件导入完全一样的落盘流程。 */
    private fun useHarvest() {
        val items = WordHarvest.items()
        if (items.isEmpty() || busy) return
        busy = true
        btnImport.isEnabled = false
        btnImport.text = "整理中…"
        Thread {
            var p: WordBookImport.Preview? = null
            var err: String? = null
            try {
                p = WordBookImport.previewOf(items, WordStore.existingWords(), "不背单词抓取")
            } catch (e: Exception) {
                err = e.message ?: e.toString()
                LogStore.add("HARVEST", "抓词整理失败：" + err)
            }
            val pp = p
            val pe = err
            main.post {
                busy = false
                if (pp == null) {
                    btnImport.isEnabled = false
                    btnImport.text = "整理失败，再抓一次"
                    tvResult.text = "整理抓到的词失败：" + (pe ?: "未知原因")
                    return@post
                }
                preview = pp
                renderPreview(pp, "不背单词抓取")
                refreshImportButton(pp)
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        refreshHeader()
        refreshHarvest()
        if (WordHarvest.running) {
            main.removeCallbacks(tick)
            main.postDelayed(tick, 800L)
        }
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(tick)
    }

    // ---------------- 入口：选文件 / 贴文本 ----------------

    private fun pickFile() {
        if (busy) return
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "*/*"
            i.putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("text/plain", "text/csv", "text/comma-separated-values", "application/json", "*/*")
            )
            startActivityForResult(i, REQ_FILE)
        } catch (e: Exception) {
            toast("打不开文件选择器：" + e.message)
        }
    }

    private fun pickImage() {
        if (busy) return
        try {
            val i = Intent(Intent.ACTION_PICK)
            i.type = "image/*"
            startActivityForResult(i, REQ_IMAGE)
        } catch (e: Exception) {
            toast("打不开相册：" + e.message)
        }
    }

    // ===== v3.26.1：识别手机里最新一张截图 =====
    // 自定义词书（App 内建的）没有任何网页接口：网页只暴露默认「生词本」，
    // /lexis/book/list 只列网页端建的书。所以走「截屏 → OCR」这条路，任意词书都覆盖。

    private fun useLatestScreenshot() {
        if (busy) return
        if (!hasImagePermission()) {
            requestPermissions(arrayOf(imagePermission()), REQ_PERM_IMAGE)
            return
        }
        tvResult.text = "正在找最新截图…"
        Thread {
            val found = try {
                latestScreenshot()
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (found == null) {
                    tvResult.text = ""
                    toast("相册里没找到截图。先在不背单词里截一张词表，再回来点这里")
                    return@runOnUiThread
                }
                toast("识别到这张：" + found.second)
                runOcr(found.first)
            }
        }.start()
    }

    private fun imagePermission(): String =
        if (android.os.Build.VERSION.SDK_INT >= 33)
            // compileSdk 31 里没有这个常量，直接写字面量
            "android.permission.READ_MEDIA_IMAGES"
        else
            android.Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasImagePermission(): Boolean =
        checkSelfPermission(imagePermission()) == android.content.pm.PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code != REQ_PERM_IMAGE) return
        if (res.isNotEmpty() && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            useLatestScreenshot()
        } else {
            toast("没给相册权限，读不到截图；也可以点上面「从图片识别单词」手动选")
        }
    }

    /** 优先找截图目录里最新的一张；没有就退到全库最新一张。返回 (uri, 文件名) */
    private fun latestScreenshot(): Pair<android.net.Uri, String>? {
        val cols = arrayOf(
            android.provider.MediaStore.Images.Media._ID,
            android.provider.MediaStore.Images.Media.DISPLAY_NAME,
            android.provider.MediaStore.Images.Media.DATE_ADDED
        )
        val order = android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC"
        val base = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI

        fun query(selection: String?): Pair<android.net.Uri, String>? {
            contentResolver.query(base, cols, selection, null, order)?.use { c ->
                if (!c.moveToFirst()) return null
                val id = c.getLong(0)
                val name = c.getString(1) ?: ""
                val uri = android.content.ContentUris.withAppendedId(base, id)
                return Pair(uri, name)
            }
            return null
        }

        val pathCol = android.provider.MediaStore.Images.Media.RELATIVE_PATH
        val shot = try {
            query("$pathCol LIKE '%creenshot%'")
        } catch (e: Exception) {
            null
        }
        return shot ?: query(null)
    }

    private fun runOcr(uri: android.net.Uri) {
        busy = true
        btnImport.isEnabled = false
        btnImport.text = "识别中…"
        tvResult.text = "正在识别图片文字…"
        tvSample.text = ""
        ImageOcr.recognize(this, uri, object : ImageOcr.Callback {
            override fun onSuccess(text: String, source: String) {
                busy = false
                // v3.30：把「谁识别的」摆在明面上。以前云端静默失败，
                // 用户只会觉得「有 VLM 跟没有差不多」，却没有依据判断。
                tvResult.text = "识别来源：$source"
                if (source.startsWith("离线")) toast("云端没用上，已回落离线引擎")
                // 来源随 from 一路带进预览，避免被 parseAsync 的「正在解析…」覆盖掉
                parseAsync(text, "图片识别 · " + source)
            }

            override fun onFailure(msg: String) {
                busy = false
                btnImport.isEnabled = false
                btnImport.text = "识别失败"
                tvResult.text = msg
                toast(msg)
            }
        })
    }

    private fun showPasteDialog() {
        val input = EditText(this)
        input.hint = "一行一个词，也可以 单词|释义，直接粘进来"
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.textSize = 14f
        input.minLines = 6
        input.gravity = Gravity.TOP
        input.setPadding(dp(20), dp(12), dp(20), dp(12))

        AlertDialog.Builder(this)
            .setTitle("粘贴单词本")
            .setView(input)
            .setPositiveButton("解析") { _, _ ->
                val t = input.text.toString()
                if (t.isBlank()) {
                    toast("内容是空的")
                    return@setPositiveButton
                }
                parseAsync(t, "粘贴的文本")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_IMAGE) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            runOcr(uri)
            return
        }
        if (requestCode != REQ_FILE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val name = displayName(uri) ?: (uri.lastPathSegment?.substringAfterLast('/') ?: "文件")
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw RuntimeException("打不开这个文件")
            if (bytes.isEmpty()) {
                toast("文件是空的")
                return
            }
            if (bytes.size > 8 * 1024 * 1024) {
                toast("文件太大（超过 8 MB），先拆小一点")
                return
            }
            parseAsync(decode(bytes), name)
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle("读不了这个文件")
                .setMessage("" + e.message + "\n\n确认是 txt / csv / json，不是压缩包或加密文件；也可以直接复制内容用「粘贴文本」。")
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    /** 系统选择器给的 uri 只有 id（msf:67），真实文件名要查 DISPLAY_NAME */
    private fun displayName(uri: android.net.Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) c.getString(i) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    /** UTF-8 读不了就按 GB18030（兼容 GBK）再读，Windows 导出的 txt 常见 */
    private fun decode(bytes: ByteArray): String {
        return try {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            dec.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            String(bytes, Charset.forName("GB18030"))
        }
    }

    // ---------------- 解析 ----------------

    private fun parseAsync(text: String, from: String) {
        val act = this
        busy = true
        btnImport.isEnabled = false
        btnImport.text = "解析中…"
        tvResult.text = "正在解析「" + from + "」…"
        tvSample.text = ""

        Thread {
            var p: WordBookImport.Preview? = null
            var err: String? = null
            try {
                p = WordBookImport.parse(text, WordStore.existingWords())
            } catch (e: Exception) {
                err = e.message ?: e.toString()
            }
            main.post {
                busy = false
                preview = p
                if (p == null) {
                    tvResult.text = "解析失败：" + (err ?: "未知原因")
                    chkOverlap.visibility = View.GONE
                    refreshHeader()
                    return@post
                }
                act.renderPreview(p, from)
                refreshImportButton(p)
            }
        }.start()
    }

    /** 按当前预览和「重叠词补全」勾选状态刷新导入按钮文案与可点状态。 */
    private fun refreshImportButton(p: WordBookImport.Preview?) {
        if (p == null) {
            btnImport.isEnabled = false
            return
        }
        val overlap = chkOverlap.isChecked
        when {
            p.items.isNotEmpty() -> {
                btnImport.isEnabled = true
                btnImport.text = "导入到 " + DayUtil.shortLabel(targetDay) + " 的单词本"
            }
            p.dupItems.isNotEmpty() && overlap -> {
                btnImport.isEnabled = true
                btnImport.text = "补全已有词音标/释义"
            }
            else -> {
                btnImport.isEnabled = false
                btnImport.text = "没有可导入的新词"
            }
        }
    }

    private fun renderPreview(p: WordBookImport.Preview, from: String) {
        val sb = StringBuilder()
        sb.append("来源：").append(from).append(" · ").append(p.format).append("\n")
        // 固定四行：识别行数 / 认不出行数 / 本机已有跳过数 / 本次可导入数，不再把 dup 和 invalid 混成一句
        sb.append("识别行数：").append(p.lines).append(" 行\n")
        sb.append("认不出：").append(p.invalid).append(" 行（已忽略）\n")
        sb.append("本机已有跳过：").append(p.dup).append(" 个\n")
        sb.append("本次可导入：").append(p.items.size).append(" 个新词\n\n")
        if (p.ok) {
            sb.append("✅ 可以导入 ").append(p.items.size).append(" 个新词")
        } else if (p.dup > 0) {
            sb.append("⚠️ 这些词在本机已有记录（可能来自错词/收藏，不一定已在单词本池），0 个可新增；勾选下面的选项可补全音标/释义。")
        } else {
            sb.append("⚠️ 没有可导入的新词")
        }
        if (p.repeatInFile > 0) sb.append("\n· 文件内重复 ").append(p.repeatInFile).append(" 个，已合并")
        chkOverlap.visibility = if (p.dup > 0) View.VISIBLE else View.GONE

        tvResult.text = sb.toString()

        if (p.sample.isEmpty()) {
            tvSample.text = ""
        } else {
            val s = StringBuilder("样例：")
            for ((i, item) in p.sample.withIndex()) {
                if (i > 0) s.append("　·　")
                s.append(item.word)
                if (item.meaning.isNotEmpty()) s.append(" ").append(item.meaning.take(18))
            }
            tvSample.text = s.toString()
        }
    }

    // ---------------- 落盘 / 撤销 ----------------

    private fun doImport() {
        val p = preview ?: return
        val overlap = chkOverlap.isChecked
        val chosen = ArrayList<WordBookImport.Item>(p.items)
        if (overlap) chosen.addAll(p.dupItems)
        if (chosen.isEmpty() || busy) return
        val act = this
        busy = true
        btnImport.isEnabled = false
        btnImport.text = "写入中…"
        val day = targetDay

        Thread {
            var res: WordStore.BatchResult? = null
            var err: String? = null
            try {
                val recs = ArrayList<WordStore.Rec>(chosen.size)
                for (it in chosen) recs.add(WordStore.Rec(it.word, "导入", 0L, it.phonetic, it.meaning))
                res = WordStore.addBatchWithResult(recs, day, "导入", overlap)
                if (res.addedWords.isNotEmpty()) Prefs.setLastImport(act, day, res.addedWords)
            } catch (e: Exception) {
                err = e.message ?: e.toString()
                LogStore.add("REC", "导入失败：" + err)
            }
            main.post {
                busy = false
                refreshHeader()

                if (err != null) {
                    tvResult.text = "写入失败：" + err + "\n\n文件没动，可以再点一次导入。"
                    btnImport.isEnabled = true
                    refreshImportButton(p)
                    return@post
                }

                val r = res
                if (r == null) {
                    tvResult.text = "写入失败：未知原因"
                    btnImport.isEnabled = true
                    return@post
                }

                val sb = StringBuilder()
                if (r.added > 0) {
                    sb.append("已把 ").append(r.added).append(" 个新词写进单词本（").append(day).append("）。\n")
                }
                if (r.updatedExisting > 0) {
                    sb.append("已补全 ").append(r.updatedExisting).append(" 个已有词的音标/释义。\n")
                }
                if (r.added == 0 && r.updatedExisting == 0) {
                    sb.append(r.failure.ifBlank { "全部已在单词本里，0 个新词" })
                } else {
                    sb.append("回到首页就能看到，也能直接拿去生成例句/短文。")
                }
                val skipped = StringBuilder()
                if (r.skippedExisting > 0) skipped.append("已有 ").append(r.skippedExisting).append(" 个")
                if (p.repeatInFile > 0) {
                    if (skipped.isNotEmpty()) skipped.append("、")
                    skipped.append("文件内重复 ").append(p.repeatInFile).append(" 个")
                }
                if (skipped.isNotEmpty()) sb.append("\n跳过：").append(skipped)
                if (p.invalid > 0) sb.append("\n忽略：").append(p.invalid).append(" 行认不出")

                tvResult.text = sb.toString()
                tvSample.text = ""
                preview = null
                chkOverlap.visibility = View.GONE
                btnImport.isEnabled = false
                btnImport.text = "已导入，可再选一个文件"

                AlertDialog.Builder(act)
                    .setTitle(if (r.added > 0) "导入完成" else "导入结果")
                    .setMessage(sb.toString())
                    .setPositiveButton("好", null)
                    .setNeutralButton(if (r.addedWords.isNotEmpty()) "撤销这次导入" else "关闭") { _, _ ->
                        if (r.addedWords.isNotEmpty()) act.undo(day)
                    }
                    .show()
            }
        }.start()
    }

    private fun confirmUndo() {
        val day = Prefs.lastImportDay(this)
        val words = Prefs.lastImportWords(this)
        if (day.isEmpty() || words.isEmpty()) {
            toast("没有可撤销的导入记录")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("撤销上次导入")
            .setMessage("会把 " + day + " 里由导入产生的 " + words.size + " 个词删掉。\n手动抓的错词不受影响。")
            .setPositiveButton("撤销") { _, _ -> undo(day) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun undo(day: String) {
        val words = Prefs.lastImportWords(this)
        if (words.isEmpty()) {
            toast("没有可撤销的记录")
            return
        }
        if (busy) return
        val act = this
        busy = true
        btnUndo.isEnabled = false
        Thread {
            var removed = 0
            try {
                removed = WordStore.rollback(day, words, "导入")
            } catch (e: Exception) {
                // 撤销失败不清记录，允许再试
                main.post {
                    busy = false
                    btnUndo.isEnabled = true
                    act.toast("撤销失败：" + e.message)
                }
                return@Thread
            }
            val n = removed
            main.post {
                busy = false
                btnUndo.isEnabled = true
                Prefs.clearLastImport(act)
                act.toast("已撤销 " + n + " 个词")
                tvResult.text = "已撤销 " + n + " 个词（" + day + "）。"
                refreshHeader()
            }
        }.start()
    }

    // ---------------- 日期 ----------------

    private fun pickDate() {
        val cal = Calendar.getInstance()
        try {
            cal.time = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).parse(targetDay) ?: cal.time
        } catch (e: Exception) {
            // 解析不了就用今天
        }
        DatePickerDialog(
            this,
            { _, y, m, d ->
                targetDay = String.format(Locale.getDefault(), "%04d-%02d-%02d", y, m + 1, d)
                refreshHeader()
                refreshImportButton(preview)
            },
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun refreshHeader() {
        val today = DayUtil.todayKey()
        tvTarget.text = "归到日期：" + targetDay + if (targetDay == today) "（今天）" else ""

        val day = Prefs.lastImportDay(this)
        val words = Prefs.lastImportWords(this)
        if (day.isEmpty() || words.isEmpty()) {
            tvUndo.text = "上次导入：无"
            btnUndo.isEnabled = false
        } else {
            tvUndo.text = "上次导入：" + day + " · " + words.size + " 个词（可撤销）"
            btnUndo.isEnabled = true
        }
    }

    // ---------------- 杂项 ----------------

    private fun showHelp() {
        val msg = "txt / csv / json 都认，UTF-8 或 GBK 都行。\n\n" +
            "① 一行一个词\ndiligent\n\n" +
            "② 单词 + 释义，用 | 或逗号隔开\ndiligent|adj. 勤奋的\ndiligent, adj. 勤奋的\n\n" +
            "③ 单词 后面直接跟中文（空格隔开也认）\ndiligent adj. 勤奋的\n\n" +
            "④ CSV 带表头（Excel 另存为 CSV 就是这种）\nword,meaning\n" +
            "diligent,adj. 勤奋的\n\n" +
            "⑤ JSON 数组\n" +
            "[{\"word\":\"diligent\",\"meaning\":\"adj. 勤奋的\",\"phonetic\":\"ˈdɪlɪdʒənt\"}]\n" +
            "也认 [\"diligent\",\"dutiful\"] 和 {\"diligent\":\"勤奋的\"}\n\n" +
            "规则：# 或 // 开头的行当注释跳过；1. 2) - • 这类序号会自动去掉；音标用 [ ] 或 / / 包住会被单独取出来；同一个词只留一条，单词本里已存在的会跳过。"
        AlertDialog.Builder(this)
            .setTitle("支持的格式")
            .setMessage(msg)
            .setPositiveButton("好", null)
            .show()
    }

    private fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_FILE = 3101
        private const val REQ_IMAGE = 3102
        private const val REQ_PERM_IMAGE = 3103
    }
}