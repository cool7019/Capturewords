package com.shilin.cuoci

/**
 * 「收藏」判定的纯逻辑（v3.5）。
 *
 * 不碰任何 Android API，方便直接跑单元测试。
 * 判定分两层：
 *  1) 认控件：view id 里带 collect/star/fav/bookmark，或者文字、无障碍描述里写「收藏 / 星标」；
 *  2) 判状态：控件签名里出现「取消收藏 / 已收藏」这种反向文案，或者 selected / checked 被点亮。
 */
object FavRule {

    /** view id 片段（不区分大小写） */
    val IDS = arrayOf("collect", "star", "fav", "bookmark", "shoucang")

    /** 文字 / 无障碍描述关键词 */
    val TEXTS = arrayOf("收藏", "星标", "加星")

    /** 这个节点像不像收藏按钮。 */
    fun matches(viewId: String, text: String, desc: String): Boolean {
        if (viewId.isNotEmpty()) {
            val low = viewId.lowercase()
            for (k in IDS) if (low.contains(k)) return true
        }
        val blob = text + " " + desc
        for (k in TEXTS) if (blob.contains(k)) return true
        return false
    }

    /**
     * 这次点击跟收藏有没有关系。
     *
     * 只能当「需要复查一下」的信号，不能当判据：按钮上的字往往写的是「点它会发生什么」，
     * 已收藏时可能显示「取消收藏」，也可能只有图标、点完文案从「收藏」变「已收藏」。
     * 光看文案分不清是收藏还是取消收藏，所以方向一律交给点完之后的状态来判断。
     */
    fun isFavRelated(s: String): Boolean {
        if (s.isEmpty()) return false
        for (k in TEXTS) if (s.contains(k)) return true
        return false
    }

    /** 从控件签名判断是否已经点亮（已收藏）。 */
    fun looksOn(sig: String): Boolean {
        if (sig.isEmpty()) return false
        for (part in sig.split(" ; ")) {
            if (part.contains("取消收藏") || part.contains("取消星标")) return true
            if (part.contains("已收藏") || part.contains("已星标")) return true
            if (part.contains("|sel") || part.contains("|chk")) return true
        }
        return false
    }

    /**
     * 页面上同时有两种线索时以哪个为准。
     *
     * 有「收藏类 id」的控件（真正的星星按钮）就只认它 —— 页面上别的文字
     * （提示语、缓存没刷新的标签）也可能写着「已收藏」，拿它当判据会误判。
     * 页面上没有这种控件，才退回到「可点击 + 带收藏文字」的控件。
     */
    fun effectiveSignature(ctl: String, txt: String): String {
        return if (ctl.isNotEmpty()) ctl else txt
    }

    // ===== v3.7.1：多步收藏流程 =====
    //
    // 当前版本「不背单词」点星标不是直接收藏，而是弹「将单词收藏至」让你挑词书，
    // 成功后再出一条「已收藏至 四级备考（陌生单词） | 修改」。
    // 这中间活动窗口被弹窗接管，getRootInActiveWindow 返回 null，读不到 tv_word 和星标状态，
    // 所以 v3.5 那套「详情页星标从灭变亮」的判定根本走不到。这里补两个纯文本判据。

    /** 是不是「将单词收藏至 / 收藏到某词书」这类选择弹窗 */
    fun isFavDialog(s: String): Boolean {
        if (s.isEmpty()) return false
        if (s.contains("取消收藏")) return false
        // 「已收藏至 X | 修改」里也含「收藏至」，但那是完成态，不是选择弹窗
        if (s.contains("已收藏") || s.contains("收藏成功")) return false
        val pick = s.contains("收藏至") || s.contains("收藏到") || s.contains("加入词书") || s.contains("收藏夹")
        return pick
    }

    /** 是不是「已经收藏成功」的确认条；带「取消」的是反向文案，排除 */
    fun isFavDone(s: String): Boolean {
        if (s.isEmpty()) return false
        if (s.contains("取消")) return false
        return s.contains("已收藏") || s.contains("收藏成功") || s.contains("已加入")
    }

    /** 从「已收藏至 四级备考（陌生单词） | 修改」里抠出词书名，纯用来记日志 */
    fun folderOf(s: String): String {
        val m = Regex("已收藏至\\s*([^|｜]+)").find(s) ?: return ""
        return m.groupValues.getOrNull(1)?.trim() ?: ""
    }
}

/**
 * 每个词只在「未收藏 → 已收藏」这一下返回 true。
 *
 * 这样翻到以前就收藏过的旧词不会重复记，取消收藏也不会记，
 * 取消后再点回来算一次新的收藏动作。
 */
class FavTracker {

    private var word = ""
    private var on = false

    /** @return true 表示这一次观察是一次新的收藏动作 */
    fun observe(w: String, nowOn: Boolean): Boolean {
        if (w != word) {
            word = w
            on = nowOn
            return false
        }
        if (nowOn && !on) {
            on = true
            return true
        }
        if (!nowOn) on = false
        return false
    }

    fun reset() {
        word = ""
        on = false
    }
}