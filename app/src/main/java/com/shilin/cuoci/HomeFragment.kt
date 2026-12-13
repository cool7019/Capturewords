package com.shilin.cuoci

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper

import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment


class HomeFragment : Fragment() {

    private var tvStatus: TextView? = null
    private var tvHealth: TextView? = null
    private var statusDot: View? = null
    private var tvToday: TextView? = null
    private var tvStatTotal: TextView? = null
    private var tvStatUnique: TextView? = null
    private var tvStatHigh: TextView? = null
    private var container: LinearLayout? = null
    private var btnGenerate: Button? = null
    private var tvPetEmoji: TextView? = null
    private var tvPetName: TextView? = null
    private var tvPetInfo: TextView? = null
    private var tvPetTip: TextView? = null

    private var btnSelect: TextView? = null
    private var selectBar: LinearLayout? = null
    private var tvSelectedCount: TextView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var lastKey = ""

    private var running = false

    private var selectMode = false
    private val selectedWords = HashSet<String>()

    private val refreshTask = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        parent: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_home, parent, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        tvStatus = view.findViewById(R.id.tvStatus)
        tvHealth = view.findViewById(R.id.tvHealth)
        statusDot = view.findViewById(R.id.statusDot)
        tvToday = view.findViewById(R.id.tvToday)
        tvStatTotal = view.findViewById(R.id.tvStatTotal)
        tvStatUnique = view.findViewById(R.id.tvStatUnique)
        tvStatHigh = view.findViewById(R.id.tvStatHigh)
        container = view.findViewById(R.id.listContainer)
        btnGenerate = view.findViewById(R.id.btnGenerate)
        tvPetEmoji = view.findViewById(R.id.tvPetEmoji)
        tvPetName = view.findViewById(R.id.tvPetName)
        tvPetInfo = view.findViewById(R.id.tvPetInfo)
        tvPetTip = view.findViewById(R.id.tvPetTip)
        btnSelect = view.findViewById(R.id.btnSelect)
        selectBar = view.findViewById(R.id.selectBar)
        tvSelectedCount = view.findViewById(R.id.tvSelectedCount)

        PetStore.init(requireContext())
        view.findViewById<LinearLayout>(R.id.petCard).setOnClickListener {
            startActivity(Intent(requireContext(), PetActivity::class.java))
        }
        view.findViewById<LinearLayout>(R.id.statsBar).setOnClickListener {
            startActivity(Intent(requireContext(), StatisticsActivity::class.java))
        }
        // v3.23：单词本独立页——第三格直接点进去，不用再翻抽屉菜单
        view.findViewById<LinearLayout>(R.id.cellDict).setOnClickListener {
            startActivity(Intent(requireContext(), WordBookActivity::class.java))
        }
        view.findViewById<LinearLayout>(R.id.statusChip).setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }

        btnGenerate?.setOnClickListener { startGenerate() }
        view.findViewById<Button>(R.id.btnConfuse).setOnClickListener {
            if (WordStore.today().isEmpty()) {
                Toast.makeText(requireContext(), "今天还没有错词", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(requireContext(), ConfuseActivity::class.java))
            }
        }

        view.findViewById<Button>(R.id.btnExam).setOnClickListener {
            startActivity(Intent(requireContext(), ExamActivity::class.java))
        }

        // v3.6 语境辨义：拿今天的错词造一段英文，考「这里到底是哪个意思」
        view.findViewById<Button>(R.id.btnSense).setOnClickListener {
            if (WordStore.allStats().isEmpty()) {
                Toast.makeText(requireContext(), "错词本还是空的，先导入或抓几个词", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(requireContext(), SenseDrillActivity::class.java))
            }
        }

        btnSelect?.setOnClickListener { setSelectMode(true) }
        view.findViewById<TextView>(R.id.btnAdd).setOnClickListener { showAddDialog() }
        view.findViewById<TextView>(R.id.btnCancelSelect).setOnClickListener { setSelectMode(false) }
        view.findViewById<TextView>(R.id.btnSelectAll).setOnClickListener { selectAll() }
        view.findViewById<TextView>(R.id.btnDeleteSelected).setOnClickListener { deleteSelected() }



        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) startRefresh()
    }

    override fun onPause() {
        super.onPause()
        stopRefresh()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) stopRefresh() else {
            startRefresh()
            lastKey = ""
            refresh()
        }
    }

    override fun onDestroyView() {
        stopRefresh()
        Speaker.stop()
        super.onDestroyView()
    }

    private fun startRefresh() {
        if (running) return
        running = true
        handler.post(refreshTask)
    }

    private fun stopRefresh() {
        running = false
        handler.removeCallbacks(refreshTask)
    }

    // ===== 多选 =====

    private fun setSelectMode(on: Boolean) {
        selectMode = on
        if (!on) selectedWords.clear()
        selectBar?.visibility = if (on) View.VISIBLE else View.GONE
        btnSelect?.visibility = if (on) View.GONE else View.VISIBLE
        lastKey = ""
        refresh()
    }

    private fun selectAll() {
        val all = WordStore.today().map { it.word }
        if (selectedWords.size == all.size && all.isNotEmpty()) {
            selectedWords.clear()
        } else {
            selectedWords.clear()
            selectedWords.addAll(all)
        }
        lastKey = ""
        refresh()
    }

    private fun toggleWord(word: String) {
        if (selectedWords.contains(word)) selectedWords.remove(word) else selectedWords.add(word)
        lastKey = ""
        refresh()
    }

    private fun deleteSelected() {
        if (selectedWords.isEmpty()) {
            Toast.makeText(requireContext(), "还没选中任何词", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle("删除 " + selectedWords.size + " 个错词？")
            .setMessage("只删掉本 App 的记录，不影响你在「不背单词」里的进度。")
            .setPositiveButton("删除") { _, _ ->
                val day = WordStore.todayKey()
                for (w in selectedWords) WordStore.remove(day, w)
                selectedWords.clear()
                setSelectMode(false)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAddDialog() {
        val input = EditText(requireContext())
        input.hint = "比如：aggravate，多个用空格或逗号分隔"
        input.textSize = 15f
        input.setPadding(dp(20), dp(12), dp(20), dp(12))

        AlertDialog.Builder(requireContext())
            .setTitle("手动添加错词")
            .setView(input)
            .setPositiveButton("添加") { _, _ ->
                val raw = input.text.toString()
                val words = raw.split(Regex("[,，\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }
                if (words.isEmpty()) return@setPositiveButton
                for (w in words) WordStore.add(w, "手动添加")
                lastKey = ""
                refresh()
                Toast.makeText(requireContext(), "已添加 " + words.size + " 个词", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ===== 列表 =====

    private fun refresh() {
        val status = tvStatus ?: return
        // v3.19：三态。以前只看无障碍开关，开关开着但服务被系统解绑时仍然显示绿色，看不出问题。
        val ctx = requireContext()
        when (ServiceHealth.state(ctx)) {
            ServiceHealth.OK -> {
                status.text = "正在监听「不背单词」"
                status.setTextColor(SkinManager.textSub(ctx))
                statusDot?.background?.setTint(0xFF17864A.toInt())
            }
            ServiceHealth.DEAD -> {
                status.text = "监听已断开，点这里重新连接"
                status.setTextColor(0xFFC0392B.toInt())
                statusDot?.background?.setTint(0xFFC0392B.toInt())
            }
            else -> {
                status.text = "无障碍服务未开启，点这里去打开"
                status.setTextColor(0xFFC0392B.toInt())
                statusDot?.background?.setTint(0xFFC0392B.toInt())
            }
        }

        // 补充说明：断开时间/原因、最近休眠停顿。没有内容就整行隐藏，不占版面。
        val detail = ServiceHealth.detail(ctx)
        tvHealth?.text = detail
        tvHealth?.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
        if (detail.isNotEmpty()) {
            val warn = ServiceHealth.state(ctx) != ServiceHealth.OK
            tvHealth?.setTextColor(if (warn) 0xFFC0392B.toInt() else 0xFFB26A00.toInt())
        }

        val list = WordStore.today()
        tvToday?.text = "今天 " + DayUtil.shortLabel(WordStore.todayKey()) + " · " + list.size + " 个错词"

        // 累计 / 去重 / 高频（WordStore 内部有缓存，每秒刷新也不会重算）
        tvStatTotal?.text = "" + WordStore.totalRecords()
        tvStatUnique?.text = "" + WordStore.uniqueCount()
        tvStatHigh?.text = "" + WordStore.dictCount()   // v3.7：第三格改成单词本数量，和历史错词数分开

        tvPetEmoji?.text = PetStore.emoji()
        tvPetName?.text = PetStore.displayName() + " · Lv." + PetStore.level()
        tvPetInfo?.text = "经验 " + PetStore.progressInLevel() + " / " + PetStore.progressNeed() +
            " · 今天 +" + PetStore.todayGain()
        tvPetTip?.text = "💭 " + PetTips.todayTip()

        tvSelectedCount?.text = "已选 " + selectedWords.size + " 个"

        val key = "L:" + selectMode + ":" + selectedWords.joinToString(",") + ":" +
            list.joinToString("|") { it.word + it.reason + it.time }
        if (key == lastKey) return
        lastKey = key
        renderList(list)
    }

    private fun renderList(list: List<WordStore.Rec>) {
        val box = container ?: return
        box.removeAllViews()
        if (list.isEmpty()) {
            val tv = TextView(requireContext())
            tv.text = "🌱 还没有记录\n\n去「不背单词」背几个词，\n答错或点「不认识 / 模糊」的词\n会自动出现在这里\n\n也可以点上方「+ 添加」手动加"
            tv.setTextColor(SkinManager.textSub(requireContext()))
            tv.textSize = 14f
            tv.gravity = Gravity.CENTER
            tv.setPadding(dp(12), dp(60), dp(12), dp(40))
            box.addView(tv)
            return
        }

        for ((index, r) in list.withIndex()) {
            val row = LinearLayout(requireContext())
            row.orientation = LinearLayout.HORIZONTAL
            row.setPadding(dp(8), dp(13), dp(8), dp(13))
            row.gravity = Gravity.CENTER_VERTICAL

            if (selectMode) {
                val cb = TextView(requireContext())
                cb.text = if (selectedWords.contains(r.word)) "☑" else "☐"
                cb.textSize = 20f
                cb.setTextColor(SkinManager.brand(requireContext()))
                cb.setPadding(0, 0, dp(10), 0)
                row.addView(cb)
            }

            val left = LinearLayout(requireContext())
            left.orientation = LinearLayout.VERTICAL
            left.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

            val tw = TextView(requireContext())
            tw.text = if (r.phonetic.isEmpty()) r.word else r.word + "  " + r.phonetic
            tw.textSize = 19f
            tw.setTextColor(SkinManager.textMain(requireContext()))
            tw.setTypeface(null, android.graphics.Typeface.BOLD)
            left.addView(tw)

            if (r.meaning.isNotEmpty()) {
                val tm = TextView(requireContext())
                tm.text = r.meaning
                tm.textSize = 13f
                tm.setTextColor(SkinManager.textSub(requireContext()))
                tm.maxLines = 1
                tm.ellipsize = android.text.TextUtils.TruncateAt.END
                left.addView(tm)
            }

            val ts = TextView(requireContext())
            ts.text = r.reason + " · " + WordStore.timeText(r.time)
            ts.textSize = 11f
            ts.setTextColor(SkinManager.textTertiary(requireContext()))
            left.addView(ts)

            row.addView(left)

            row.setOnClickListener {
                if (selectMode) {
                    toggleWord(r.word)
                } else {
                    WordCard.show(
                        requireContext(), r,
                        { w -> Speaker.speak(requireContext(), w) }
                    ) {
                        WordStore.remove(WordStore.todayKey(), r.word)
                        lastKey = ""
                        refresh()
                    }
                }
            }

            row.setOnLongClickListener {
                if (!selectMode) {
                    setSelectMode(true)
                    selectedWords.add(r.word)
                    lastKey = ""
                    refresh()
                }
                true
            }

            box.addView(row)

            // 逐条滑入
            if (index < 12) {
                row.alpha = 0f
                row.translationY = dp(18).toFloat()
                row.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(index * 28L)
                    .setDuration(240L)
                    .start()
            }

            val divider = View(requireContext())
            divider.setBackgroundColor(SkinManager.line(requireContext()))
            divider.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1
            )
            box.addView(divider)
        }
    }

    // ===== 生成短文 =====

    private fun startGenerate() {
        val words = WordStore.today().map { it.word }
        if (words.isEmpty()) {
            Toast.makeText(requireContext(), "今天还没有错词，先去背几个吧", Toast.LENGTH_SHORT).show()
            return
        }
        if (!Ai.available(requireContext())) {
            Toast.makeText(
                requireContext(),
                "还没配置 AI：去设置里选「DeepSeek / 腾讯混元」并填 Key",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
            return
        }

        // 先问要哪一档：四档分别缓存，互不覆盖
        val day = WordStore.todayKey()
        val labels = arrayOf(
            "普通 · 60–90 词，简单句",
            "四级 · 90–130 词，带从句",
            "六级 · 130–180 词，复杂句式",
            "长难句 · 180–260 词，通篇 35–55 词长句"
        )
        val shown = labels.mapIndexed { i, s ->
            if (EssayStore.has(day, i)) s + "（已生成）" else s
        }
        val cur = Prefs.essayLevel(requireContext())
        AlertDialog.Builder(requireContext())
            .setTitle("生成哪种短文？四档分开缓存")
            .setSingleChoiceItems(shown.toTypedArray(), cur) { d, which ->
                d.dismiss()
                Prefs.setEssayLevel(requireContext(), which)
                pickLevel(which, words, day)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickLevel(level: Int, words: List<String>, day: String) {
        val cached = EssayStore.get(day, level)
        if (cached != null && cached.parts.isNotEmpty()) {
            askCached(cached, words, day, level)
        } else {
            doGenerate(words, day, level)
        }
    }

    private fun askCached(
        entry: EssayStore.Entry,
        words: List<String>,
        day: String,
        level: Int
    ) {
        val lv = EssayGenerator.levelName(level)
        val added = words.filter { w -> entry.words.none { it.equals(w, ignoreCase = true) } }
        val msg: String = if (added.isEmpty()) {
            "今天已经生成过" + lv + "短文（" + entry.parts.size + " 组）。\n要看之前的，还是重新生成一篇新的？"
        } else {
            "今天又新抓到 " + added.size + " 个错词：" +
                added.take(6).joinToString(", ") +
                (if (added.size > 6) " 等" else "") +
                "\n\n要看之前的短文，还是用全部 " + words.size + " 个错词重新生成" + lv + "短文？"
        }

        AlertDialog.Builder(requireContext())
            .setTitle("今日短文 · " + lv)
            .setMessage(msg)
            .setPositiveButton("看之前的") { _, _ ->
                ResultActivity.parts = entry.parts
                ResultActivity.levelLabel = lv
                startActivity(Intent(requireContext(), ResultActivity::class.java))
            }
            .setNegativeButton("重新生成") { _, _ -> doGenerate(words, day, level) }
            .setNeutralButton("取消", null)
            .show()
    }

    private fun doGenerate(words: List<String>, day: String, level: Int) {
        val btn = btnGenerate ?: return
        val lv = EssayGenerator.levelName(level)
        btn.isEnabled = false
        val groups = (words.size + EssayGenerator.GROUP_SIZE - 1) / EssayGenerator.GROUP_SIZE
        btn.text = "生成中…（" + lv + "，共 " + groups + " 组）"

        Thread {
            try {
                val parts = EssayGenerator.generateAll(requireContext(), words, level) { done, total ->
                    handler.post { btn.text = "生成中… " + lv + " " + done + "/" + total + " 组" }
                }
                EssayStore.save(day, level, words, parts)
                handler.post {
                    if (!isAdded) return@post
                    btn.isEnabled = true
                    btn.text = "用这些错词生成短文"
                    ResultActivity.parts = parts
                    ResultActivity.levelLabel = lv
                    startActivity(Intent(requireContext(), ResultActivity::class.java))
                }
            } catch (e: Exception) {
                handler.post {
                    if (!isAdded) return@post
                    btn.isEnabled = true
                    btn.text = "用这些错词生成短文"
                    Toast.makeText(requireContext(), "生成失败：" + e.message, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun isServiceEnabled(): Boolean {
        val ctx = context ?: return false
        return ServiceHealth.enabled(ctx)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
