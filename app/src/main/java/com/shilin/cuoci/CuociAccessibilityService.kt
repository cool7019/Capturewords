package com.shilin.cuoci

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 「错词捕手」无障碍服务。
 *
 * 判定规则（基于实测的「不背单词」界面结构）：
 * 1) 选择题（看英文选中文）：答错时会有 2 个选项行处于 selected=true
 *    （你自己点错的那个 + 正确答案那个）；答对只有 1 个。
 * 2) 自评题（认识 / 模糊 / 忘记了）：这三个按钮不上报点击事件，
 *    改成看界面形态：
 *      - 三按钮界面         → 记下当前单词
 *      - 之后出现在同一个单词的「详情页」（底部有 #bt_nextWord 下一词）
 *        → 说明点了「模糊」或「忘记了」→ 记为错词
 *      - 换成了另一个单词   → 说明点了「认识」→ 不记录
 */
class CuociAccessibilityService : AccessibilityService() {

    companion object {
        const val TARGET_PKG = "cn.com.langeasy.LangEasyLexis"

        /** 纯英文单词（允许撇号/连字符），用于兜底收词和窗口打分 */
        private val WORD_RE = Regex("^[A-Za-z][A-Za-z'\\-]{1,30}$")

        /** v3.36 兜底用：详情页「下一词」类按钮的文案（id 对不上时按文字认页型） */
        private val NEXT_TEXTS = listOf("下一个", "下一词", "下个词", "继续", "返回", "下一题")

        /** v3.36 兜底用：「认识 / 已掌握」的勾选态文字或描述 */
        private val TICK_TEXTS = listOf("已完成", "已掌握", "已认识", "已完成学习", "✓", "√")

        /** v3.43：结果页明确答对文案；只匹配短标签，避免释义例句里的普通单词误命中。 */
        private val CORRECT_RESULT_TEXTS = listOf(
            "回答正确", "答对了", "答对啦", "回答正确！", "回答正确。", "正确！"
        )

        /** v3.43：结果页明确答错文案。 */
        private val WRONG_RESULT_TEXTS = listOf(
            "回答错误", "答错了", "答错啦", "回答不正确", "不正确", "正确答案"
        )

        /** v3.43：自评题弱记忆按钮/结果文案。 */
        private val WEAK_TEXTS = listOf("模糊", "忘记了", "不认识", "记错了")

        @Volatile
        var instance: CuociAccessibilityService? = null
            private set

        /** 心跳间隔：20 秒。它同时也是「停顿检测」的基准 */
        private const val BEAT_MS = 20000L

        /** 最近一次收到「不背单词」事件的墙钟时间（跨进程可读，供外部判断是否在正常工作） */
        @Volatile
        var lastEventAt: Long = 0L
            private set

        @Volatile
        var boundAt: Long = 0L
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val checkRunnable = Runnable { checkState() }
    private val dumpRunnable = Runnable { dumpToLog() }
    private val pollRunnable = object : Runnable {
        override fun run() {
            checkState()
            mainHandler.postDelayed(this, 350L)
        }
    }
    private var lastElapsed = 0L
    private var lastUptime = 0L

    private val heartbeat = object : Runnable {
        override fun run() {
            val el = SystemClock.elapsedRealtime()
            val up = SystemClock.uptimeMillis()

            // v3.19 停顿检测：
            //  - elapsedRealtime 把「设备睡过去」的时间也算上，uptimeMillis 不算；
            //    两者差值 ≈ 真休眠时长。
            //  - uptimeMillis 自己多出来的部分 ≈ 进程被系统冻结（Handler 排不上队）。
            // 这两种都是「界面上什么都没发生」的原因，以前只表现为「突然不记词」。
            if (lastElapsed > 0L) {
                val gapEl = el - lastElapsed
                val gapUp = up - lastUptime
                val sleptMs = (gapEl - gapUp).coerceAtLeast(0L)
                val frozeMs = gapUp - BEAT_MS
                val slept = ServiceHealth.sleepLabel(sleptMs)
                if (slept != null) {
                    LogStore.add("SLEEP", "设备休眠 " + slept + "（这段时间系统不派发无障碍事件）")
                    ServiceHealth.noteSleep(this@CuociAccessibilityService, sleptMs, "sleep")
                }
                val froze = ServiceHealth.sleepLabel(frozeMs)
                if (froze != null) {
                    LogStore.add("SLEEP", "进程被冻结 " + froze + "（后台被系统挂起）")
                    ServiceHealth.noteSleep(this@CuociAccessibilityService, frozeMs, "freeze")
                }
            }
            lastElapsed = el
            lastUptime = up

            android.util.Log.i(
                "Cuoci",
                "[HB] 服务存活 事件 " + eventCount + " 条 / 忽略 " + ignoredEventCount +
                    "(" + lastIgnoredPkg + ") / 轮询 " + pollCount + " 次 / root=" + lastRootPkg
            )
            eventCount = 0
            ignoredEventCount = 0
            pollCount = 0
            checkpointUsage()
            mainHandler.postDelayed(this, BEAT_MS)
        }
    }

    private var eventCount = 0
    private var pollCount = 0
    private var lastSig = ""

    /** v3.43：当前单词的答题判定状态，替代原来的 correctWord/detailHit 两个零散标记。 */
    private var answerState = AnswerJudge.State()
    private var lastWord = ""
    private var lastWordAt = 0L
    private var lastPhonetic = ""
    private var lastMeaning = ""
    /** 最近一次读到「这些音标释义属于哪个词」，避免把上一个词的释义安到新词上 */
    private var infoWord = ""
    /** v3.7.1 多步收藏：看到「将单词收藏至」弹窗后记住待确认的词 */
    private var favPendingWord = ""
    private var favPendingAt = 0L
    private var favDoneWord = ""
    private var favDoneAt = 0L
    /** 本轮收藏弹窗是否已转过一次树，避免反复转储刷屏 */
    private var favDumped = false
    private var studyStartAt = 0L
    private var lastSeenAt = 0L
    /** 上一次确实收到「不背单词」事件的时间。用于让轮询在别的 App 里彻底空转退出。 */
    private var lastTargetAt = 0L
    /** v3.40：rootInActiveWindow 为 null 时，节流枚举所有窗口找目标层。 */
    private var lastWindowScanAt = 0L
    /** v3.40：无目标窗口时的诊断日志节流，避免被 logSig 永久去重后看不到现场。 */
    private var lastGateLogAt = 0L
    private var lastGateSig = ""
    /** v3.40：事件包名不在目标包时计数（部分 ROM/互联投屏会改写或置空 packageName）。 */
    private var ignoredEventCount = 0
    private var lastIgnoredPkg = "-"
    private var lastRootPkg = "-"

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        WordStore.init(this)
        UsageStore.init(this)
        PetStore.init(this)
        WordBank.init(this)
        LogStore.add("SVC", "无障碍服务已连接")
        boundAt = System.currentTimeMillis()
        ServiceHealth.noteBind(this)
        Notifier.clear(this)
        KeeperService.start(this)
        // 重置停顿检测的基准，避免把「上次运行残留的时间」算成一次休眠
        lastElapsed = SystemClock.elapsedRealtime()
        lastUptime = SystemClock.uptimeMillis()
        mainHandler.removeCallbacks(heartbeat)
        mainHandler.postDelayed(heartbeat, BEAT_MS)
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.postDelayed(pollRunnable, 800L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString()
        if (pkg == null || pkg != TARGET_PKG) {
            // v3.40：真机 Android 16 + 互联环境下曾出现服务 Bound 但目标事件计数恒为 0，
            // 这里保留被包名过滤掉的事件来源，区分「系统没派事件」和「包名被改写/置空」。
            ignoredEventCount++
            lastIgnoredPkg = pkg ?: "null"
            val now = SystemClock.uptimeMillis()
            if (now - lastGateLogAt > 5000L) {
                lastGateLogAt = now
                LogStore.add(
                    "EVT",
                    "忽略非目标事件 pkg=" + lastIgnoredPkg +
                        " type=" + typeName(event.eventType) + "（累计 " + ignoredEventCount + "）"
                )
            }
            return
        }
        eventCount++
        lastTargetAt = SystemClock.uptimeMillis()
        lastEventAt = System.currentTimeMillis()
        try {
            val texts = ArrayList<String>()
            event.text?.forEach { s -> if (s != null && s.isNotEmpty()) texts.add(s.toString()) }
            if (texts.isNotEmpty()) ProgressSync.scan(this, texts)
        } catch (e: Exception) {
            // 抓不到就抓不到，不影响主流程
        }

        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            scheduleCheck(500)
            return
        }

        val sb = StringBuilder()
        sb.append(typeName(type))
        sb.append(' ').append(shortClass(event.className))
        val txt = event.text?.joinToString(" | ") ?: ""
        if (txt.isNotEmpty()) sb.append("  text=\"").append(cut(txt, 60)).append('"')
        LogStore.add("EVT", sb.toString())

        // v3.7.1：多步收藏（星标 → 选词书弹窗 → 已收藏至 X）
        // 这三步里活动窗口会被弹窗接管，rootInActiveWindow 常常返回 null，
        // 原来那套「盯详情页星标状态」的判定根本走不到，所以直接按事件文字判。
        if (txt.isNotEmpty()) {
            try {
                when {
                    FavRule.isFavDialog(txt) -> onFavDialog(txt)
                    FavRule.isFavDone(txt) -> onFavDone(txt)
                }
            } catch (e: Exception) {
                LogStore.add("FAV", "多步收藏判定异常 " + e.message)
            }
        }

        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            // 收藏按钮常常只有图标、没有文字，contentDescription 里才有「收藏」
            var desc = ""
            var src: AccessibilityNodeInfo? = null
            try {
                src = event.source
                if (src != null) desc = src.contentDescription?.toString() ?: ""
            } catch (e: Exception) {
                // 拿不到就算了，不影响其它判定
            } finally {
                if (src != null) src.recycle()
            }
            handleClick(txt, desc)
        }

        scheduleCheck(350)
    }

    /** 点击事件：处理「看答案」、收藏和自评按钮。 */
    private fun handleClick(clicked: String, desc: String = "") {
        val all = if (desc.isEmpty()) clicked else clicked + " " + desc
        if (all.trim().isEmpty()) return
        val t = all.replace("\n", " ")

        // 选择题点「看答案」：仅在尚未明确答对时记录；答对后查看解析不算放弃。
        if (t.contains("看答案")) {
            val w = readCurrentWord()
            if (w.isNotEmpty() && AnswerJudge.shouldRecordViewAnswer(answerState, w)) {
                WordStore.add(w, AnswerJudge.REASON_VIEW_ANSWER)
            }
            return
        }

        // 「收藏」：按钮文案可能是「收藏」也可能是「取消收藏」，光看文案分不清方向，
        // 所以这里只安排一次快速复查，真正的判定交给点完之后按钮的状态（watchFavorite）。
        if (FavRule.isFavRelated(t)) {
            scheduleCheck(250)
            return
        }

        if (lastWord.isEmpty()) return
        val reason = when {
            t.contains("不认识") || t.contains("忘记了") -> "自评·不认识"
            t.contains("模糊") -> "自评·模糊"
            t.contains("记错了") -> "详情页·记错了"
            else -> null
        }
        if (reason != null) {
            WordStore.add(lastWord, reason)
            answerState = AnswerJudge.onWeakClick(
                answerState,
                lastWord,
                System.currentTimeMillis()
            )
        }
    }

    // ======== 收藏（v3.5）：把「不背单词」里点的收藏也记进错词本 ========
    // 不硬编码控件 id（不同版本可能不一样）：id 里带 collect/star/fav 的，
    // 或者文字、无障碍描述里写「收藏 / 星标」的，都算收藏控件；
    // 再靠 selected / checked / 「已收藏」这类状态字判断它是不是已经点亮了。
    // 判定规则本身在 FavRule / FavTracker 里（纯逻辑，有单元测试）。

    private val fav = FavTracker()
    private var favDiagWord = ""

    /** 收藏控件当前长什么样：ctl = 收藏类 id 的控件，txt = 可点击且带收藏文字的控件。 */
    private fun favSnapshot(root: AccessibilityNodeInfo): Array<String> {
        val ctl = StringBuilder()
        val txt = StringBuilder()
        favScan(root, 0, ctl, txt, intArrayOf(0))
        return arrayOf(ctl.toString(), txt.toString())
    }

    private fun favScan(n: AccessibilityNodeInfo, depth: Int, ctl: StringBuilder, txt: StringBuilder, counter: IntArray) {
        if (depth > 22 || counter[0] > 220 || ctl.length > 240 || txt.length > 240) return
        counter[0]++
        val id = (n.viewIdResourceName ?: "").substringAfterLast('/')
        val t = (n.text?.toString() ?: "").trim()
        val d = (n.contentDescription?.toString() ?: "").trim()
        val hasFavId = FavRule.matches(id, "", "")
        val hasFavText = FavRule.matches("", t, d)
        if (hasFavId) {
            appendFav(ctl, id, n, t, d)
        } else if (hasFavText && n.isClickable) {
            // 没 id 的按钮才看文字，而且得真能点，避免把提示语当成按钮
            appendFav(txt, id, n, t, d)
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            try {
                favScan(c, depth + 1, ctl, txt, counter)
            } catch (e: Exception) {
                // 单个节点读不到就跳过
            } finally {
                c.recycle()
            }
        }
    }

    private fun appendFav(sb: StringBuilder, id: String, n: AccessibilityNodeInfo, t: String, d: String) {
        if (sb.isNotEmpty()) sb.append(" ; ")
        sb.append(if (id.isEmpty()) "-" else id)
        if (n.isSelected) sb.append("|sel")
        if (n.isChecked) sb.append("|chk")
        if (t.isNotEmpty()) sb.append("|t=").append(cut(t, 12))
        if (d.isNotEmpty()) sb.append("|d=").append(cut(d, 12))
    }

    /** 详情页轮询：先记下这个词的初始状态，等它从「未收藏」变成「已收藏」才记词。 */
    private fun watchFavorite(root: AccessibilityNodeInfo, word: String, phonetic: String, meaning: String) {
        if (word.isEmpty()) return
        val snap = favSnapshot(root)
        val sig = FavRule.effectiveSignature(snap[0], snap[1])
        if (sig.isEmpty()) {
            if (favDiagWord != word) {
                favDiagWord = word
                LogStore.add("FAV", "详情页没认出收藏控件（词=" + word + "），可在调试日志里「记录界面控件」把树发我")
            }
            return
        }
        val on = FavRule.looksOn(sig)
        if (fav.observe(word, on)) {
            WordStore.add(word, "收藏", phonetic, meaning)
            LogStore.add("FAV", "收藏动作 → 记入错词本：" + word + "  " + sig)
        }
    }

    
    /** 立即读当前界面的单词（不依赖轮询缓存）。 */
    private fun readCurrentWord(): String {
        val root = rootInActiveWindow ?: return ""
        return try {
            if (root.packageName?.toString() != TARGET_PKG) return ""
            val byId = normWord(textOfId(root, "tv_word"))
            if (byId.isNotEmpty()) return byId
            normWord(pickDetailWord(root))
        } catch (e: Exception) {
            ""
        } finally {
            root.recycle()
        }
    }

    /**
     * 「将单词收藏至」弹窗出现：把待确认的词先记下来。
     * 此时弹窗是活动窗口，从任意窗口里找不背单词那层读 tv_word；读不到再退回上一次轮询的词，
     * 但要求它是 3 分钟内读到的，免得把十分钟前那个词记成刚收藏的。
     */
    private fun onFavDialog(text: String) {
        val now = System.currentTimeMillis()
        // 本轮弹窗只转储一次树，把真实节点 id / 文字写进日志供对齐
        if (!favDumped) {
            favDumped = true
            dumpAllTargetWindows()
        }
        var w = wordFromAnyWindow()
        var src = "窗口现读"
        if (w.isEmpty() && now - lastWordAt < 3 * 60 * 1000L) {
            w = lastWord
            src = "轮询缓存"
        }
        if (w.isEmpty()) {
            LogStore.add("FAV", "收藏弹窗没读到单词（弹窗：" + cut(text, 20) + "，缓存词=" + lastWord.ifEmpty { "空" } + "）；树见 DUMP 段")
            return
        }
        favPendingWord = w
        favPendingAt = now
        LogStore.add("FAV", "收藏弹窗：待确认 " + w + "（来源=" + src + "）")
    }

    /**
     * 「已收藏至 X | 修改」出现：判定收藏成功，记进错词本。
     * 词优先用弹窗那一步记住的，其次再读一次界面；同一个词的确认条反复刷新只记一次。
     */
    private fun onFavDone(text: String) {
        val now = System.currentTimeMillis()
        var w = favPendingWord
        var src = "弹窗待确认"
        if (w.isEmpty() && now - lastWordAt < 3 * 60 * 1000L) {
            w = lastWord
            src = "轮询缓存"
        }
        if (w.isEmpty()) {
            w = wordFromAnyWindow()
            src = "窗口现读"
        }
        if (w.isEmpty()) {
            LogStore.add("FAV", "已收藏确认条出现，但没对上单词（条=" + cut(text, 20) + "）；树见 DUMP 段")
            dumpAllTargetWindows()
            return
        }

        if (w == favDoneWord && now - favDoneAt < 60_000L) return

        val folder = FavRule.folderOf(text)
        // 释义只在这个词自己读到的前提下才带上，避免安错
        val ph = if (infoWord == w) lastPhonetic else ""
        val mn = if (infoWord == w) lastMeaning else ""
        WordStore.add(w, "收藏", ph, mn)

        favDoneWord = w
        favDoneAt = now
        favPendingWord = ""
        favPendingAt = 0L
        favDumped = false
        LogStore.add("FAV", "收藏成功 → 记入错词本：" + w + "（来源=" + src + (if (folder.isEmpty()) "" else "  词书=" + folder) + "）")
    }

    /** 从所有窗口里找不背单词那一层，读 tv_word（弹窗盖在上面时 rootInActiveWindow 是空的） */
    private fun wordFromAnyWindow(): String {
        try {
            for (w in windows) {
                val r = w.root ?: continue
                try {
                    if (r.packageName?.toString() != TARGET_PKG) continue
                    val v = normWord(textOfId(r, "tv_word"))
                    if (v.isNotEmpty()) return v
                    val f = normWord(pickDetailWord(r))
                    if (f.isNotEmpty()) return f
                } finally {
                    r.recycle()
                }
            }
        } catch (e: Exception) {
            LogStore.add("FAV", "枚举窗口读词失败 " + e.message)
        }
        return ""
    }

    private fun scheduleCheck(delayMs: Long) {
        mainHandler.removeCallbacks(checkRunnable)
        mainHandler.postDelayed(checkRunnable, delayMs)
    }

    /** 轻量判定：只精确读几个控件，不遍历整棵树。由轮询调用，不依赖事件到达时机。 */
    private fun checkState() {
        if (CuociAccessibilityService.instance !== this) return
        // 抓词书期间关掉自动判定：页面上到处是 tv_word，会把整本书都误记成错词
        if (harvesting) return
        pollCount++

        var root: AccessibilityNodeInfo? = try {
            rootInActiveWindow
        } catch (e: Exception) {
            null
        }
        var activePkg = root?.packageName?.toString()
        lastRootPkg = activePkg ?: "null"
        val nowUptime = SystemClock.uptimeMillis()

        fun gateLog(msg: String) {
            // logSig 对完全相同的签名永久去重，root=null 时反而会丢掉后续现场；
            // 这里同签名最多 5 秒打一条，窗口构成变化时立即打。
            if (msg != lastGateSig || nowUptime - lastGateLogAt > 5000L) {
                lastGateSig = msg
                lastGateLogAt = nowUptime
                LogStore.add("POLL", msg)
            }
        }

        if (root == null || activePkg != TARGET_PKG) {
            val recentTarget = nowUptime - lastTargetAt <= 3000L
            // 性能闸门：别的 App 在前台且近期没有目标事件时，不频繁枚举 windows。
            // 但 rootInActiveWindow=null 在部分 ROM/互联投屏上会长期持续，此时必须节流扫描
            // 所有窗口，否则服务看似 Bound、轮询也在跑，却永远拿不到不背单词的节点。
            val shouldScan = (root == null || recentTarget) &&
                nowUptime - lastWindowScanAt > 1000L
            if (shouldScan) {
                lastWindowScanAt = nowUptime
                var found: AccessibilityNodeInfo? = null
                var winCount = 0
                val winInfo = ArrayList<String>()
                try {
                    val wins = windows
                    winCount = wins?.size ?: 0
                    if (wins != null) {
                        for (w in wins) {
                            val r = try {
                                w.root
                            } catch (e: Exception) {
                                if (winInfo.size < 5) winInfo.add("t" + w.type + ":err")
                                null
                            }
                            if (r == null) {
                                if (winInfo.size < 5) {
                                    winInfo.add("id" + w.id + "/t" + w.type + "/nullRoot")
                                }
                                continue
                            }
                            val p = r.packageName?.toString() ?: "null"
                            if (winInfo.size < 5) {
                                winInfo.add(p.substringAfterLast('.') + "/t" + w.type)
                            }
                            if (p == TARGET_PKG) {
                                found = r
                                break
                            }
                            try { r.recycle() } catch (e: Exception) {}
                        }
                    }
                } catch (e: Exception) {
                    gateLog("windows 枚举失败 " + e.message)
                }
                if (found != null) {
                    if (root != null) {
                        try { root!!.recycle() } catch (e: Exception) {}
                    }
                    root = found
                    activePkg = TARGET_PKG
                    lastTargetAt = nowUptime
                } else if (root == null) {
                    tickUsage(null)
                    gateLog("root=null wins=" + winCount + " [" + winInfo.joinToString(",") + "]")
                    return
                }
            } else if (root == null) {
                tickUsage(null)
                gateLog("root=null（等待窗口扫描）")
                return
            }
        }
        if (root == null) {
            tickUsage(null)
            gateLog("root=null")
            return
        }
        try {
            val pkg = root.packageName?.toString() ?: "-"
            if (pkg != TARGET_PKG) {
                tickUsage(pkg)
                logSig("前台是 " + pkg)
                return
            }
            // 轮询确实读到了目标窗口：即使系统没有派发 accessibility 事件，也更新活跃时间，
            // 避免下一轮被「3 秒无事件」的性能闸门挡在 windows 扫描之外。
            lastTargetAt = SystemClock.uptimeMillis()
            tickUsage(TARGET_PKG)
            val rawWord = textOfId(root, "tv_word")
            // id 读不到时按文字长相兜底：详情页大标题是纯英文词
            val word = normWord(if (rawWord.isNotEmpty()) rawWord else pickDetailWord(root))
            if (word.isNotEmpty()) {
                lastWord = word
                lastWordAt = System.currentTimeMillis()
            }
            var phonetic = textOfId(root, "prononce_display")
            if (phonetic.isEmpty()) phonetic = pickPhonetic(root)
            val meaning = pickMeaning(root)
            if (word.isNotEmpty()) {
                infoWord = word
                lastPhonetic = phonetic
                lastMeaning = meaning
            }

            // v3.25：弹窗/确认条的事件文字常常为空（文字挂在节点上），轮询时直接扫节点树判定
            val favBlob = favTreeBlob(root)
            if (favBlob.isNotEmpty()) {
                when {
                    FavRule.isFavDone(favBlob) -> onFavDone(favBlob)
                    FavRule.isFavDialog(favBlob) -> onFavDialog(favBlob)
                }
            }

            // 宠物经验：读「不背单词」顶部的今日进度（如 42/173）
            val learnStatus = textOfId(root, "tv_learn_status")
            val learned = learnStatus.substringBefore('/').trim().toIntOrNull()
            if (learned != null) PetStore.onLearnedCount(learned)
            try {
                ProgressSync.scan(this, listOf(learnStatus))
            } catch (e: Exception) {
            }
            val hasOptions = nodeById(root, "ll_selectItem_1") != null ||
                anyById(root, "tv_selectItem") || anyById(root, "ll_selectItem")
            // 选中数：先按原来那套 id 数；id 全都对不上（不背单词改版后常见）就退化为
            // 「整棵树里处于 selected/checked 的可点节点」，否则一版改了 id 就永远记不到词。
            val selCount = run {
                val byId = countSelectedRows(root)
                if (byId > 0) byId else genericSelectedCount(root)
            }
            val hasNext = nodeById(root, "bt_nextWord") != null ||
                existsClickableTextLike(root, NEXT_TEXTS)
            // 绿勾 = 认定为「认识」；id 没了就按文字/描述兜（勾、完成、已掌握）
            val hasTick = nodeById(root, "word_finish_tick") != null ||
                existsTextLike(root, TICK_TEXTS)

            // v3.43：优先相信结果页短文案；选中行数只作为没有文案时的兜底。
            val explicitCorrect = hasResultPhrase(root, CORRECT_RESULT_TEXTS)
            val explicitWrong = hasResultPhrase(root, WRONG_RESULT_TEXTS)
            val selfEvalVisible = !hasOptions && !hasNext && (
                nodeById(root, "ll_isknow") != null ||
                    nodeById(root, "tv_know") != null ||
                    nodeById(root, "tv_dim") != null ||
                    nodeById(root, "tv_unknow") != null ||
                    existsClickableTextLike(root, WEAK_TEXTS + "认识")
                )
            val weakResultVisible = existsSelectedTextLike(root, WEAK_TEXTS)

            val signals = AnswerJudge.Signals(
                word = word,
                hasOptions = hasOptions,
                selectedRows = selCount,
                explicitCorrect = explicitCorrect,
                explicitWrong = explicitWrong,
                hasNext = hasNext,
                hasTick = hasTick,
                selfEvalVisible = selfEvalVisible,
                weakResultVisible = weakResultVisible,
                now = System.currentTimeMillis()
            )
            val (newAnswerState, decision) = AnswerJudge.evaluate(answerState, signals)
            answerState = newAnswerState

            val verdictText = when (decision) {
                is AnswerJudge.Decision.Record -> "记录:" + decision.reason
                AnswerJudge.Decision.None -> when {
                    explicitCorrect -> "明确答对"
                    explicitWrong -> "明确答错"
                    selfEvalVisible -> "自评题"
                    weakResultVisible -> "弱记忆态"
                    else -> "-"
                }
            }
            logSig(
                "词=" + word + " 选项=" + (if (hasOptions) "Y" else "N") +
                    " 选中=" + selCount + " 详情=" + (if (hasNext) "Y" else "N") +
                    " 勾=" + (if (hasTick) "Y" else "N") +
                    " 自评=" + (if (selfEvalVisible) "Y" else "N") +
                    " 判=" + verdictText
            )

            // 收藏（v3.5）：详情页上盯着收藏按钮，从「未收藏」点亮就记这个词
            if (hasNext) {
                try {
                    if (Prefs.favCapture(this)) watchFavorite(root, word, phonetic, meaning)
                } catch (e: Exception) {
                    LogStore.add("FAV", "收藏判定异常 " + e.message)
                }
            }

            if (word.isNotEmpty() && decision is AnswerJudge.Decision.Record) {
                WordStore.add(decision.word, decision.reason, phonetic, meaning)
            }
        } catch (e: Exception) {
            LogStore.add("ERR", "checkState " + e.message)
        } finally {
            root?.recycle()
        }
    }

    // ======== 抓词书（v3.4）：把「不背单词」单词列表页上的词整屏整屏抄下来 ========

    /** 从界面文字里抓词，不碰任何私有数据库，也不需要 root。 */
    @Volatile
    private var harvesting = false
    private var harvestRunnable: Runnable? = null
    private var harvestIdleNotTarget = 0L
    private var lastHarvestScreenSig = ""

    /** 开始抓取。前台不是「不背单词」时会原地等，用户切过去就自动开抓。 */
    fun startHarvest() {
        if (CuociAccessibilityService.instance !== this) return
        stopHarvestRunnable()
        WordHarvest.begin()
        harvesting = true
        harvestIdleNotTarget = 0L
        lastHarvestScreenSig = ""
        val step = object : Runnable {
            override fun run() {
                if (!harvesting) return
                val elapsed = System.currentTimeMillis() - WordHarvest.startedAt
                if (elapsed > 20 * 60 * 1000L) {
                    finishHarvest("超过 20 分钟，先停下")
                    return
                }
                if (WordHarvest.count() >= 20000) {
                    finishHarvest("已经抓了 20000 个词，先停下")
                    return
                }

                // v3.44：后台保留的不背单词窗口也可能被 pickTargetRoot 选中。
                // 用户还在错词捕手弹窗/正在切本时，不能拿旧页面滚动并提前判停。
                val foregroundRoot = try { rootInActiveWindow } catch (e: Exception) { null }
                val foregroundPkg = foregroundRoot?.packageName?.toString()
                foregroundRoot?.recycle()
                if (foregroundPkg != TARGET_PKG) {
                    if (harvestIdleNotTarget == 0L) harvestIdleNotTarget = System.currentTimeMillis()
                    if (System.currentTimeMillis() - harvestIdleNotTarget > 5 * 60 * 1000L) {
                        finishHarvest("「不背单词」一直没到前台，先停下")
                        return
                    }
                    WordHarvest.setHint("等你切到「不背单词」词表…")
                    mainHandler.postDelayed(this, 800L)
                    return
                }
                harvestIdleNotTarget = 0L

                // 活动窗口可能是弹窗/菜单（如「批量编辑」），rootInActiveWindow 只给这层；
                // 必须枚举所有目标窗口，按单词节点打分选出真正的词书列表根节点。
                var root = pickTargetRoot()
                if (root == null) {
                    if (harvestIdleNotTarget == 0L) harvestIdleNotTarget = System.currentTimeMillis()
                    // 用户还在切 App：等最多 5 分钟
                    if (System.currentTimeMillis() - harvestIdleNotTarget > 5 * 60 * 1000L) {
                        finishHarvest("「不背单词」一直没到前台，先停下")
                        return
                    }
                    WordHarvest.setHint("等「不背单词」到前台（现在不在）…")
                    mainHandler.postDelayed(this, 800L)
                    return
                }

                val before = WordHarvest.count()
                val screenSig = visibleWordSignature(root)
                var scrollNode: AccessibilityNodeInfo? = null
                try {
                    scrollNode = harvestTree(root, 0)
                } catch (e: Exception) {
                    LogStore.add("HARVEST", "抓取异常：" + e.message)
                } finally {
                    root.recycle()
                }

                val grew = WordHarvest.count() - before
                // 切到另一本时，词可能已在总采集表中（grew=0），但可见词集合确实变了；
                // 这种情况不能按“连续空屏”判停，否则自动化/手动切本慢一点就只抓到上一本。
                val screenChanged = screenSig != lastHarvestScreenSig
                lastHarvestScreenSig = screenSig
                if (grew > 0 || screenChanged) WordHarvest.miss = 0 else WordHarvest.miss++
                WordHarvest.setHint("已抓 " + WordHarvest.count() + " 个词，滚动 " + WordHarvest.scrolls + " 次")

                // 连着 6 屏没有新词，基本就是到底了 / 或这页本来就不是列表
                if (WordHarvest.miss >= 6) {
                    if (scrollNode != null) scrollNode.recycle()
                    finishHarvest(if (WordHarvest.count() == 0) "这页没抓到英文单词（是不是没在单词列表页？）" else "到底了，没有更多新词")
                    return
                }

                if (scrollNode == null) {
                    finishHarvest(if (WordHarvest.count() == 0) "这页翻不动，也不像单词列表" else "这页翻不动了，先收下这些")
                    return
                }
                try {
                    scrollNode.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                } catch (e: Exception) {
                    // 滚动失败也算一次空转，靠 miss 计数收尾
                } finally {
                    scrollNode.recycle()
                }
                WordHarvest.bumpScroll()
                mainHandler.postDelayed(this, 750L)
            }
        }
        harvestRunnable = step
        mainHandler.postDelayed(step, 1500L)
        LogStore.add("HARVEST", "进入抓取循环")
    }

    fun stopHarvest(reason: String) {
        finishHarvest(reason)
    }

    private fun finishHarvest(reason: String) {
        harvesting = false
        stopHarvestRunnable()
        // 一个词都没抓到：把所有目标窗口的控件树转储到日志，便于回头看单词挂在哪个控件 / 有没有 text
        if (WordHarvest.count() == 0) {
            dumpAllTargetWindows()
        }
        WordHarvest.stop(reason)
        val hint = if (WordHarvest.count() == 0) "；读不到的词行可截图后用「图片识别」导入" else ""
        try {
            mainHandler.post {
                android.widget.Toast.makeText(
                    this,
                    "抓词结束：" + WordHarvest.count() + " 个词（" + reason + "）" + hint,
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        } catch (e: Exception) {
            // 后台不能弹 Toast 就算了
        }
    }

    private fun stopHarvestRunnable() {
        val r = harvestRunnable
        if (r != null) mainHandler.removeCallbacks(r)
        harvestRunnable = null
    }

    /**
     * 遍历当前界面，把「像单词的行」抄进 [WordHarvest]。
     * 优先拿带 tv_word 的节点；拿不到就靠「纯英文字符串 + 附近中文」兜底。
     * @return 页面上第一个可滚动的节点（调用方负责 recycle），没有则 null
     */
    /** 把一行界面文字收进抓词结果；先按带释义解析，纯英文单词再按严格兜底策略收。 */
    private fun harvestAddLine(raw: String, n: AccessibilityNodeInfo) {
        val line = raw.trim()
        if (line.isEmpty()) return
        val item = WordBookImport.fromLine(line)
        val candidate = (item?.word ?: line).trim()
        val byWordId = n.viewIdResourceName?.endsWith("/tv_word") == true

        // 列表页通常只显示英文，中文释义可能在兄弟节点；先把释义找出来，作为通用节点的接受依据。
        var meaning = item?.meaning ?: ""
        if (meaning.isEmpty()) meaning = nearbyMeaning(n)
        val knownByBank = !byWordId && meaning.isEmpty() && WordBank.lookup(candidate) != null

        if (!HarvestPolicy.acceptCandidate(candidate, byWordId, meaning.isNotEmpty(), knownByBank)) {
            WordHarvest.bumpSkipped()
            return
        }

        if (item != null) {
            WordHarvest.add(item.word, meaning, item.phonetic)
            return
        }
        // 兜底：单词行里 text 只挂了英文、释义在兄弟节点时，也先把词收下
        if (line.matches(WORD_RE)) {
            WordHarvest.add(line, meaning, "")
        }
    }

    /** 读取当前屏专用词行，生成切本/翻页签名；节点只用于读取，调用方仍负责回收 root。 */
    private fun visibleWordSignature(root: AccessibilityNodeInfo): String {
        return try {
            val nodes = root.findAccessibilityNodeInfosByViewId(TARGET_PKG + ":id/tv_word")
                ?: return ""
            val words = ArrayList<String>(nodes.size)
            for (n in nodes) {
                try {
                    words.add(n.text?.toString() ?: n.contentDescription?.toString() ?: "")
                } finally {
                    n.recycle()
                }
            }
            HarvestPolicy.screenSignature(words)
        } catch (e: Exception) {
            ""
        }
    }

    private fun harvestTree(root: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 30) return null
        // v3.44：真机词表存在 tv_word 时，只信专用词行。
        // 旧实现收完 id 后仍递归整棵树，切页/搜索残留/底部按钮会被通用兜底再次误收。
        if (depth == 0) {
            val explicitCount = harvestExplicitWords(root)
            if (explicitCount > 0) {
                return findBestScrollable(root)
            }
        }
        var scrollable: AccessibilityNodeInfo? = null
        if (root.isScrollable && scrollable == null) {
            scrollable = root
        }

        harvestAddLine(root.text?.toString() ?: "", root)
        val desc = root.contentDescription?.toString() ?: ""
        if (desc.isNotEmpty()) harvestAddLine(desc, root)

        for (i in 0 until root.childCount) {
            val c = root.getChild(i) ?: continue
            try {
                val sub = harvestTree(c, depth + 1)
                if (scrollable == null && sub != null) {
                    scrollable = sub
                } else if (sub != null && sub !== scrollable) {
                    sub.recycle()
                }
            } finally {
                c.recycle()
            }
        }
        return scrollable
    }

    /** 只处理不背单词专用词行；返回找到的节点数（即使文本为空，也代表当前是词表结构）。 */
    private fun harvestExplicitWords(root: AccessibilityNodeInfo): Int {
        val nodes = try {
            root.findAccessibilityNodeInfosByViewId(TARGET_PKG + ":id/tv_word")
        } catch (e: Exception) {
            null
        } ?: return 0

        for (n in nodes) {
            try {
                val text = n.text?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    harvestAddLine(text, n)
                } else {
                    val desc = n.contentDescription?.toString()?.trim().orEmpty()
                    if (desc.isNotEmpty()) harvestAddLine(desc, n)
                }
            } finally {
                n.recycle()
            }
        }
        return nodes.size
    }

    /**
     * 专用词表模式下选择最可能是单词列表的滚动容器。
     * 词表顶部的分类 Tab 也可能横向滚动，不能像旧实现那样取 DFS 遇到的第一个 scrollable。
     */
    private fun findBestScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val candidates = ArrayList<AccessibilityNodeInfo>()
        collectScrollables(root, 0, candidates)
        if (candidates.isEmpty()) return null

        var best: AccessibilityNodeInfo? = null
        var bestScore = -1L
        for (n in candidates) {
            val r = Rect()
            n.getBoundsInScreen(r)
            val w = r.width().coerceAtLeast(1)
            val h = r.height().coerceAtLeast(1)
            var score = w.toLong() * h.toLong()
            // 单词列表是纵向长区域；横向 Tab/工具条高度小，降权。
            if (h >= w) score *= 3L else score /= 4L

            val id = n.viewIdResourceName?.lowercase().orEmpty()
            if (id.contains("word_list") || id.contains("tab1_list") ||
                id.contains("recycler") || id.contains("list_view") ||
                id.endsWith("/listview") || id.endsWith("/scrollview")
            ) {
                score += 5_000_000L
            }
            if (score > bestScore) {
                bestScore = score
                best = n
            }
        }

        for (n in candidates) {
            if (n !== best) {
                try { n.recycle() } catch (e: Exception) {}
            }
        }
        return best
    }

    private fun collectScrollables(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: ArrayList<AccessibilityNodeInfo>
    ) {
        if (depth > 30) return
        if (node.isScrollable) out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val before = out.size
            try {
                collectScrollables(child, depth + 1, out)
            } catch (e: Exception) {
                // 单个子树失败不影响其它滚动容器
            }
            // child 自身被加入 out 时由 findBestScrollable 统一回收；否则这层包装可以释放。
            if (out.size == before) {
                try { child.recycle() } catch (e: Exception) {}
            }
        }
    }

    /** 在兄弟节点里找一条短中文当释义（单词列表页一般是「英文 + 中文」两行）。 */
    private fun nearbyMeaning(n: AccessibilityNodeInfo): String {
        return try {
            val p = n.parent ?: return ""
            try {
                for (i in 0 until p.childCount) {
                    val c = p.getChild(i) ?: continue
                    try {
                        if (c === n) continue
                        val t = (c.text?.toString() ?: "").trim()
                        if (t.isEmpty() || t.length > 60) continue
                        if (t.any { it.code in 0x4E00..0x9FFF } && !t.contains("认识") && !t.contains("模糊")) {
                            return t
                        }
                    } finally {
                        c.recycle()
                    }
                }
            } finally {
                p.recycle()
            }
            ""
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * 枚举活动窗口 + 所有目标应用窗口，按单词节点数打分，返回最可能是词书列表的根节点。
     * 弹窗/菜单窗口通常只有一两个节点，打分会被列表窗口压过。返回的 root 由调用方 recycle。
     */
    private fun pickTargetRoot(): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestScore = -1

        val active = try { rootInActiveWindow } catch (e: Exception) { null }
        if (active != null) {
            if (active.packageName?.toString() == TARGET_PKG) {
                val s = rootScore(active)
                if (s > bestScore) {
                    best = active
                    bestScore = s
                } else {
                    active.recycle()
                }
            } else {
                active.recycle()
            }
        }

        try {
            for (w in windows) {
                val r = w.root ?: continue
                if (r.packageName?.toString() != TARGET_PKG) {
                    r.recycle()
                    continue
                }
                val s = rootScore(r)
                if (s > bestScore) {
                    best?.recycle()
                    best = r
                    bestScore = s
                } else {
                    r.recycle()
                }
            }
        } catch (e: Exception) {
            LogStore.add("HARVEST", "枚举目标窗口失败：" + e.message)
        }
        return best
    }

    /** 轻量打分：tv_word 节点 +10，纯英文词节点 +2/+1，最多扫 300 个节点。 */
    private fun rootScore(root: AccessibilityNodeInfo): Int {
        var score = 0
        var counter = 0
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 20 || counter > 300) return
            counter++
            val t = n.text?.toString()?.trim() ?: ""
            val d = n.contentDescription?.toString()?.trim() ?: ""
            if (n.viewIdResourceName?.endsWith("/tv_word") == true) score += 10
            if (t.matches(WORD_RE)) score += 2
            if (d.matches(WORD_RE)) score += 1
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
                c.recycle()
            }
        }
        walk(root, 0)
        return score
    }

    /** 0 词转储：活动窗口 + 每个目标窗口各走一遍，标记窗口序号，避免只看到弹窗那层。 */
    private fun dumpAllTargetWindows() {
        val seen = HashSet<AccessibilityNodeInfo>()
        val active = try { rootInActiveWindow } catch (e: Exception) { null }
        var index = 0
        if (active != null) {
            // v3.36：非目标包的窗口也转储（标出包名），否则界面对不上时看不到真正的那一层
            LogStore.add(
                "TREE",
                "===== 窗口#" + index + "（活动窗口 pkg=" + (active.packageName?.toString() ?: "?") + "）====="
            )
            walk(active, 0, intArrayOf(0))
            seen.add(active)
            index++
        }
        try {
            for (w in windows) {
                val r = w.root ?: continue
                if (seen.contains(r)) {
                    r.recycle()
                    continue
                }
                LogStore.add(
                    "TREE",
                    "===== 窗口#" + index + " pkg=" + (r.packageName?.toString() ?: "?") + " ====="
                )
                walk(r, 0, intArrayOf(0))
                seen.add(r)
                index++
            }
        } catch (e: Exception) {
            LogStore.add("HARVEST", "窗口树转储失败：" + e.message)
        }
        for (r in seen) r.recycle()
    }

    private fun sameWord(a: String, b: String): Boolean {
        return normWord(a) == normWord(b)
    }

    private fun normWord(s: String): String {
        return s.replace("·", "").replace("-", "").replace(" ", "").trim()
    }

    private fun logSig(sig: String) {
        if (sig == lastSig) return
        lastSig = sig
        LogStore.add("POLL", sig)
    }

    override fun onInterrupt() {
        LogStore.add("SVC", "onInterrupt")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        LogStore.add("SVC", "服务已断开（系统关闭了无障碍开关？）")
        ServiceHealth.noteUnbind(this, "onUnbind：无障碍开关被关闭，或被系统解绑")
        if (harvesting) finishHarvest("服务被断开，先停下")
        flushUsage()
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.removeCallbacks(heartbeat)
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            ServiceHealth.noteUnbind(this, "onDestroy：进程被销毁")
        }
        flushUsage()
        stopHarvestRunnable()
        mainHandler.removeCallbacks(checkRunnable)
        mainHandler.removeCallbacks(dumpRunnable)
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.removeCallbacks(heartbeat)
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ======== 下面是调试用（只在「调试日志」页手动触发，不参与自动判定） ========

    /**
     * 抓词自检（v3.36）：把「现在这一帧到底被认成什么页、哪些 id 命中了、词读到了没有」一次写进日志。
     * 用户答错了却没记上时，先看这段就能分清是不背单词改版改掉了 id（全 N），还是页型没切到。
     */
    fun selfCheck() {
        val root = try { rootInActiveWindow } catch (e: Exception) { null }
        if (root == null) {
            LogStore.add("SELF", "自检：root=null（前台窗口读不到，可能被弹窗接管或没开无障碍）")
            return
        }
        try {
            val pkg = root.packageName?.toString() ?: "-"
            val rawWord = textOfId(root, "tv_word")
            val fallbackWord = normWord(pickDetailWord(root))
            val word = normWord(if (rawWord.isNotEmpty()) rawWord else fallbackWord)
            val byIdOptions = nodeById(root, "ll_selectItem_1") != null || anyById(root, "tv_selectItem") || anyById(root, "ll_selectItem")
            val byIdSel = countSelectedRows(root)
            val genericSel = genericSelectedCount(root)
            val byIdNext = nodeById(root, "bt_nextWord") != null
            val textNext = existsClickableTextLike(root, NEXT_TEXTS)
            val byIdTick = nodeById(root, "word_finish_tick") != null
            val textTick = existsTextLike(root, TICK_TEXTS)
            val meaning = pickMeaning(root)

            val pageType = when {
                byIdOptions || genericSel > 0 -> "选项页（选择题）"
                byIdNext || textNext -> "详情页（释义/操作）"
                else -> "未识别"
            }
            val sb = StringBuilder()
            sb.append("包名=").append(pkg)
            sb.append(" 页型=").append(pageType)
            sb.append(" 词=").append(if (word.isEmpty()) "（读不到）" else word)
            sb.append(" 释义=").append(if (meaning.isEmpty()) "（空）" else cut(meaning, 16))
            sb.append("\n  id 命中：tv_word=").append(rawWord.isNotEmpty())
            sb.append(" 选项行=").append(byIdOptions)
            sb.append(" bt_nextWord=").append(byIdNext)
            sb.append(" word_finish_tick=").append(byIdTick)
            sb.append("\n  兜底命中：文字下一词=").append(textNext)
            sb.append(" 文字勾选=").append(textTick)
            sb.append(" 描述词=").append(fallbackWord.isNotEmpty())
            sb.append("\n  选中数：按id=").append(byIdSel).append(" 通用=").append(genericSel)
            sb.append(" → 判定「选错」需要 ≥2")
            LogStore.add("SELF", sb.toString())
        } catch (e: Exception) {
            LogStore.add("SELF", "自检异常：" + e.message)
        } finally {
            root.recycle()
        }
    }

    fun dumpToLog() {
        val best = pickTargetRoot()
        if (best == null) {
            LogStore.add("DUMP", "拿不到界面（root=null，窗口枚举里也没有目标应用）")
            return
        }
        try {
            val pkg = best.packageName?.toString() ?: "?"
            LogStore.add("DUMP", "===== 快照开始 pkg=" + pkg + " =====")
            logState(best)
        } catch (e: Exception) {
            LogStore.add("DUMP", "快照读取异常：" + e.message)
        }
        dumpAllTargetWindows()
        best.recycle()
    }

    private fun logState(root: AccessibilityNodeInfo) {
        val word = textOfId(root, "tv_word")
        val status = textOfId(root, "tv_learn_status")
        val accept = textOfId(root, "tv_acceptation")
        val know = nodeById(root, "tv_know")
        val dim = nodeById(root, "tv_dim")
        val unk = nodeById(root, "tv_unknow")
        val next = nodeById(root, "bt_nextWord")

        val sb = StringBuilder()
        sb.append("词=").append(word)
        sb.append(" 进度=").append(status)
        sb.append(" 认识=").append(know != null)
        sb.append(" 模糊=").append(dim != null)
        sb.append(" 忘=").append(unk != null)
        sb.append(" 详情页=").append(next != null)
        sb.append(" 选中行=").append(countSelectedRows(root))
        if (accept.isNotEmpty()) sb.append(" 释义=").append(cut(accept, 30))
        LogStore.add("STATE", sb.toString())
    }

    /** 前台包名变化时累计学习时长。 */
    private fun tickUsage(frontPkg: String?) {
        val now = System.currentTimeMillis()
        if (frontPkg == TARGET_PKG) {
            // 打开「不背单词」时自动确保常驻服务在跑
            if (!KeeperService.running) KeeperService.start(this)
            if (studyStartAt == 0L) studyStartAt = now
            lastSeenAt = now
        } else if (frontPkg != null && studyStartAt > 0L) {
            // 离开目标应用，超过 3 秒没回来就算一段
            if (now - lastSeenAt > 3000) flushUsage()
        }
    }

    /** 结束当前一段计时并写入。 */
    private fun flushUsage() {
        if (studyStartAt <= 0L) return
        val dur = lastSeenAt - studyStartAt
        if (dur > 3000) UsageStore.add(dur)
        studyStartAt = 0L
        lastSeenAt = 0L
    }

    /** 定时把已累计的部分落盘，避免进程被杀时丢太多。 */
    private fun checkpointUsage() {
        if (studyStartAt <= 0L) return
        val dur = lastSeenAt - studyStartAt
        if (dur > 3000) {
            UsageStore.add(dur)
            studyStartAt = lastSeenAt
        }
    }

    /** 优先取中文释义，没有就用英文释义。 */
    private fun pickMeaning(root: AccessibilityNodeInfo): String {
        val cn = textOfId(root, "tv_interpretItem_meaning")
        if (cn.isNotEmpty()) return cn
        val en = textOfId(root, "tv_acceptation")
        if (en.isNotEmpty()) return en
        return ""
    }

    /**
     * 选项行 id 特征：不同版本分别是 ll_selectItem_1 / ll_selectItem，或其它含 selectitem 的行容器。
     * v3.39 真机（不背单词 5.11，Android 16）实测：selected 挂在 ll_selectItem_N 容器上，
     * 子节点 tv_selectItem 反而是 false，所以只数文字子节点会得到 0。
     */
    private fun isOptionRowId(id: String?): Boolean {
        val s = id?.substringAfterLast('/')?.lowercase() ?: return false
        return s.startsWith("ll_selectitem") ||
            s.startsWith("selectitem") ||
            s.contains("option_item") ||
            s.startsWith("item_option")
    }

    private fun nodeBoundsKey(n: AccessibilityNodeInfo, prefix: String): String {
        val r = Rect()
        n.getBoundsInScreen(r)
        return prefix + "|" + (n.viewIdResourceName?.substringAfterLast('/') ?: "") + "|" +
            r.left + "," + r.top + "," + r.right + "," + r.bottom
    }

    /**
     * 找到一个选中节点所属的「选项行」分组 key。
     * v3.39：不能直接用 immediate parent 当 key——真机上选中节点本身就是 ll_selectItem_N，
     * 而所有行的 parent 是同一个列表容器，取 parent 会把正确行和错误行合并成一行。
     * 这里向上最多 4 层找选项行容器 / 可点行，用「id + 屏幕坐标」作为同一行的稳定 key；
     * 同一行里的文字、释义、容器节点会爬到同一个祖先，因此一行仍只算一次。
     */
    private fun selectionGroupKey(start: AccessibilityNodeInfo): String {
        var cur: AccessibilityNodeInfo? = start
        var depth = 0
        val ancestors = ArrayList<AccessibilityNodeInfo>()
        try {
            while (cur != null && depth < 4) {
                val id = cur.viewIdResourceName
                if (isOptionRowId(id)) return nodeBoundsKey(cur, "row")
                if (depth > 0 && cur.isClickable) return nodeBoundsKey(cur, "click")
                val p = try {
                    cur.parent
                } catch (e: Exception) {
                    null
                }
                if (p != null) ancestors.add(p)
                cur = p
                depth++
            }
            return nodeBoundsKey(start, "self")
        } finally {
            // start 由遍历方持有，只回收我们向上取到的祖先
            for (a in ancestors) try { a.recycle() } catch (e: Exception) {}
        }
    }

    private fun hasSelectedDescendant(n: AccessibilityNodeInfo, depth: IntArray): Boolean {
        if (depth[0] > 8) return false
        depth[0]++
        if (n.isSelected || n.isChecked) return true
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            try {
                if (hasSelectedDescendant(c, depth)) return true
            } finally {
                c.recycle()
            }
        }
        return false
    }

    private fun collectOptionRows(
        n: AccessibilityNodeInfo,
        out: ArrayList<AccessibilityNodeInfo>,
        counter: IntArray
    ) {
        if (counter[0] > 400) return
        counter[0]++
        if (isOptionRowId(n.viewIdResourceName)) out.add(n)
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            // 只收集、不在递归中回收：避免回收父节点后仍持有命中的子行；
            // 命中的行由调用方统一 recycle，其余节点交给系统快照回收。
            collectOptionRows(c, out, counter)
        }
    }

    /**
     * v3.37 按行去重；v3.39 修正去重 key：优先按选项行容器（ll_selectItem_N）的坐标，
     * 兼容「选中态在容器」和「选中态在 tv_selectItem 文字上」两种版本。
     */
    private fun countSelectedRows(root: AccessibilityNodeInfo): Int {
        val keys = HashSet<String>()

        // ① 行容器：容器自身或其任意后代处于选中态，都算这一行被选中
        val rows = ArrayList<AccessibilityNodeInfo>()
        collectOptionRows(root, rows, IntArray(1))
        for (row in rows) {
            try {
                val hit = row.isSelected || row.isChecked ||
                    hasSelectedDescendant(row, IntArray(1))
                if (hit) keys.add(nodeBoundsKey(row, "row"))
            } finally {
                try { row.recycle() } catch (e: Exception) {}
            }
        }
        if (keys.isNotEmpty()) return keys.size

        // ② 没找到行 id 的旧/改版界面：按选中节点所属的可点行分组
        val ctr = IntArray(1)
        walkNodes(root, 0, ctr) { node, _ ->
            if (node.isSelected || node.isChecked) keys.add(selectionGroupKey(node))
        }
        return keys.size
    }

    private fun nodeById(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? {
        return try {
            val list = root.findAccessibilityNodeInfosByViewId(TARGET_PKG + ":id/" + id)
            if (list.isNullOrEmpty()) null else list[0]
        } catch (e: Exception) {
            null
        }
    }

    /** v3.36：只管「有没有」，不持有节点（避免调用方忘记 recycle）。 */
    private fun anyById(root: AccessibilityNodeInfo, id: String): Boolean {
        return try {
            val list = root.findAccessibilityNodeInfosByViewId(TARGET_PKG + ":id/" + id)
            !list.isNullOrEmpty()
        } catch (e: Exception) {
            false
        }
    }

    /**
     * v3.36 兜底：不认 id，直接数整棵树里处于 selected/checked 的可点节点。
     * 不背单词改版把选项行 id 换掉之后，原来那套按 id 数选中数就永远是 0，导致「选错」从来记不到。
     * v3.37 曾用 immediate parent 去重，但 v3.39 真机证明所有行的 parent 是同一个列表容器，
     * 会把两行合并成一行；改为 [selectionGroupKey]（选项行/最近可点祖先 + 坐标）分组。
     */
    private fun genericSelectedCount(root: AccessibilityNodeInfo): Int {
        val keys = HashSet<String>()
        val ctr = IntArray(1)
        walkNodes(root, 0, ctr) { node, _ ->
            if ((node.isSelected || node.isChecked) && (node.isClickable || node.childCount > 0)) {
                keys.add(selectionGroupKey(node))
            }
        }
        return keys.size
    }

    /** 整棵树里是否有「可点 + 文字/描述命中关键词」的节点。 */
    private fun existsClickableTextLike(root: AccessibilityNodeInfo, keys: List<String>): Boolean {
        var hit = false
        val ctr = IntArray(1)
        walkNodes(root, 0, ctr) { node, t ->
            if (hit) return@walkNodes
            if (!node.isClickable) return@walkNodes
            val d = node.contentDescription?.toString() ?: ""
            if (keys.any { t.contains(it) || d.contains(it) }) hit = true
        }
        return hit
    }

    /** 整棵树里是否有文字/描述命中关键词的节点（不要求可点）。 */
    private fun existsTextLike(root: AccessibilityNodeInfo, keys: List<String>): Boolean {
        var hit = false
        val ctr = IntArray(1)
        walkNodes(root, 0, ctr) { node, t ->
            if (hit) return@walkNodes
            val d = node.contentDescription?.toString() ?: ""
            if (keys.any { t.contains(it) || d.contains(it) }) hit = true
        }
        return hit
    }

    /** 遍历所有节点（包括只有 contentDescription、没有 text 的图标节点）。 */
    private fun walkAllNodes(
        n: AccessibilityNodeInfo,
        depth: Int,
        counter: IntArray,
        visit: (AccessibilityNodeInfo) -> Unit
    ) {
        if (depth > 24 || counter[0] > 300) return
        counter[0]++
        visit(n)
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            try {
                walkAllNodes(c, depth + 1, counter, visit)
            } finally {
                c.recycle()
            }
        }
    }

    private fun normalizeResultLabel(s: String): String =
        s.replace(Regex("[\\s\\p{Punct}，。！？、；：“”‘’（）()【】\\[\\]]+"), "")

    /**
     * 匹配“回答正确/答错了”等短结果标签。
     * 限制节点文本长度，避免释义例句中恰好出现“正确答案”等字样时被当成答题结果。
     */
    private fun hasResultPhrase(root: AccessibilityNodeInfo, phrases: List<String>): Boolean {
        val normalizedPhrases = phrases.map { normalizeResultLabel(it) }
        var hit = false
        walkAllNodes(root, 0, IntArray(1)) { node ->
            if (hit) return@walkAllNodes
            val labels = listOf(
                node.text?.toString() ?: "",
                node.contentDescription?.toString() ?: ""
            )
            for (raw in labels) {
                val label = raw.trim()
                if (label.isEmpty() || label.length > 32) continue
                val norm = normalizeResultLabel(label)
                if (normalizedPhrases.any { norm.contains(it) }) {
                    hit = true
                    return@walkAllNodes
                }
            }
        }
        return hit
    }

    /** 选中容器自身或其子树是否包含指定文字（选中态常挂在父容器，文字在子 TextView）。 */
    private fun existsSelectedTextLike(root: AccessibilityNodeInfo, keys: List<String>): Boolean {
        fun subtreeText(n: AccessibilityNodeInfo, depth: Int): String {
            if (depth > 6) return ""
            val sb = StringBuilder()
            n.text?.let { sb.append(it) }
            n.contentDescription?.let { sb.append(it) }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                try {
                    sb.append(subtreeText(c, depth + 1))
                } finally {
                    c.recycle()
                }
            }
            return sb.toString()
        }

        var hit = false
        walkAllNodes(root, 0, IntArray(1)) { node ->
            if (hit) return@walkAllNodes
            if (node.isSelected || node.isChecked) {
                val blob = subtreeText(node, 0)
                if (keys.any { blob.contains(it) }) hit = true
            }
        }
        return hit
    }

    private fun textOfId(root: AccessibilityNodeInfo, id: String): String {
        val n = nodeById(root, id) ?: return ""
        return n.text?.toString()?.trim() ?: ""
    }

    /** 通用树遍历：对每个带文字的节点回调一次。 */
    private fun walkNodes(n: AccessibilityNodeInfo, depth: Int, counter: IntArray, visit: (AccessibilityNodeInfo, String) -> Unit) {
        if (depth > 24 || counter[0] > 200) return
        counter[0]++
        val t = n.text?.toString()?.trim() ?: ""
        if (t.isNotEmpty()) visit(n, t)
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            try {
                walkNodes(c, depth + 1, counter, visit)
            } finally {
                c.recycle()
            }
        }
    }

    /**
     * id 读不到时按文字长相找详情页标题词：
     * 纯英文词里，长度优先、选中/点亮加分、位置越靠上越像标题。
     */
    private fun pickDetailWord(root: AccessibilityNodeInfo): String {
        var best = ""
        var bestScore = Int.MIN_VALUE
        val ctr = IntArray(1)
        walkNodes(root, 0, ctr) { n, t ->
            if (!WordText.isPlainWord(t)) return@walkNodes
            var score = t.length
            if (n.isSelected || n.isChecked) score += 4
            val r = Rect()
            n.getBoundsInScreen(r)
            score -= r.top / 300
            if (score > bestScore) {
                bestScore = score
                best = t
            }
        }
        return best
    }

    /** 按文字长相找音标行（/.../ 或 [...]）。 */
    private fun pickPhonetic(root: AccessibilityNodeInfo): String {
        val ctr = IntArray(1)
        var out = ""
        walkNodes(root, 0, ctr) { _, t ->
            if (WordText.isPhonetic(t)) out = t
        }
        return out
    }

    /** 把整棵树的文字/描述拼成一段，供收藏弹窗、确认条做纯文本判定（事件文字为空时用）。 */
    private fun favTreeBlob(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        val ctr = IntArray(1)
        walkNodes(root, 0, ctr) { n, t ->
            if (sb.length > 500) return@walkNodes
            if (sb.isNotEmpty()) sb.append(" | ")
            sb.append(t)
            val d = n.contentDescription?.toString()?.trim() ?: ""
            if (d.isNotEmpty()) sb.append(" ").append(d)
        }
        return sb.toString()
    }

    private fun walk(n: AccessibilityNodeInfo, depth: Int, counter: IntArray) {
        if (depth > 40 || counter[0] > 600) return
        counter[0]++

        val t = n.text?.toString()?.trim() ?: ""
        val d = n.contentDescription?.toString()?.trim() ?: ""
        if (t.isNotEmpty() || d.isNotEmpty() || n.isClickable) {
            val sb = StringBuilder()
            for (i in 0 until depth.coerceAtMost(24)) sb.append("  ")
            sb.append(shortClass(n.className))
            val id = n.viewIdResourceName
            if (!id.isNullOrEmpty()) sb.append(" #").append(id.substringAfterLast('/'))
            if (t.isNotEmpty()) sb.append(" t=\"").append(cut(t, 60)).append('"')
            if (d.isNotEmpty()) sb.append(" d=\"").append(cut(d, 60)).append('"')
            val r = Rect()
            n.getBoundsInScreen(r)
            sb.append(" @").append(r.top)
            if (n.isClickable) sb.append(" [可点]")
            if (n.isSelected) sb.append(" [已选]")
            LogStore.add("TREE", sb.toString())
        }

        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            walk(c, depth + 1, counter)
            c.recycle()
        }
    }

    private fun shortClass(cs: CharSequence?): String {
        val s = cs?.toString() ?: return "-"
        return s.substringAfterLast('.')
    }

    private fun cut(s: String, max: Int): String {
        val one = s.replace("\n", " ")
        return if (one.length <= max) one else one.substring(0, max) + "…"
    }

    private fun typeName(type: Int): String = when (type) {
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> "界面切换"
        AccessibilityEvent.TYPE_VIEW_CLICKED -> "点击"
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> "长按"
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> "文字输入"
        AccessibilityEvent.TYPE_VIEW_FOCUSED -> "获得焦点"
        AccessibilityEvent.TYPE_VIEW_SELECTED -> "选中"
        AccessibilityEvent.TYPE_VIEW_SCROLLED -> "滚动"
        else -> "type=" + type
    }
}
