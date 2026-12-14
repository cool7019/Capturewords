package com.shilin.cuoci

/**
 * 「从不背单词直接抓词书」的采集状态（v3.4）。
 *
 * 采集发生在无障碍服务里（那时前台是「不背单词」），界面进程只负责看结果。
 * 所以状态放成 object 单例：服务往里写，[ImportWordsActivity] 读出来做预览。
 *
 * 抓的是「屏幕上真实显示的文字」，不依赖任何私有数据库，也不需要 root。
 */
object WordHarvest {

    @Volatile
    var running = false
        private set

    @Volatile
    var scrolls = 0
        private set

    @Volatile
    var startedAt = 0L
        private set

    @Volatile
    var finishedAt = 0L
        private set

    @Volatile
    var hint = ""
        private set

    @Volatile
    var finishReason = ""
        private set

    /** 连续多少次滚动没有新词（用来判断「到底了」）。 */
    @Volatile
    var miss = 0

    /** v3.38：被判定成「不像单词」丢掉的文字条数（词性缩写、界面标题等）。 */
    @Volatile
    var skipped = 0
        private set

    private val map = LinkedHashMap<String, WordBookImport.Item>()

    @Synchronized
    fun begin() {
        map.clear()
        running = true
        scrolls = 0
        miss = 0
        skipped = 0
        startedAt = System.currentTimeMillis()
        finishedAt = 0L
        finishReason = ""
        hint = "等待「不背单词」在前台…"
        LogStore.add("HARVEST", "开始抓取词书")
    }

    @Synchronized
    fun count(): Int = map.size

    @Synchronized
    fun items(): List<WordBookImport.Item> = ArrayList(map.values)

    @Synchronized
    fun setHint(s: String) {
        hint = s
    }

    /**
     * 往采集结果里塞一个词。
     * @return true 表示这是新词（滚动判停要靠它）
     */
    @Synchronized
    fun add(word: String, meaning: String, phonetic: String): Boolean {
        val w = word.trim()
        if (w.isEmpty()) return false
        val k = w.lowercase()
        val old = map[k]
        if (old != null) {
            var merged = old
            if (merged.meaning.isEmpty() && meaning.isNotEmpty()) merged = merged.copy(meaning = meaning)
            if (merged.phonetic.isEmpty() && phonetic.isNotEmpty()) merged = merged.copy(phonetic = phonetic)
            map[k] = merged
            return false
        }
        map[k] = WordBookImport.Item(w, phonetic, meaning)
        return true
    }

    @Synchronized
    fun bumpScroll() {
        scrolls++
    }

    @Synchronized
    fun bumpSkipped() {
        skipped++
    }

    @Synchronized
    fun stop(reason: String) {
        if (!running && finishedAt > 0L) return
        running = false
        finishedAt = System.currentTimeMillis()
        finishReason = if (skipped > 0) reason + "；已跳过 " + skipped + " 条不像单词的文字" else reason
        hint = finishReason
        LogStore.add(
            "HARVEST",
            "抓取结束：" + reason + "，共 " + map.size + " 个词，" + scrolls + " 次滚动" +
                if (skipped > 0) "，跳过 " + skipped + " 条非单词文字" else ""
        )
    }

    @Synchronized
    fun reset() {
        map.clear()
        running = false
        scrolls = 0
        miss = 0
        skipped = 0
        startedAt = 0L
        finishedAt = 0L
        finishReason = ""
        hint = ""
    }
}