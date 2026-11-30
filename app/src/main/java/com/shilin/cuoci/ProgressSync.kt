package com.shilin.cuoci

import android.content.Context
import android.util.Log

/**
 * 「不背单词」侧的进度参考。
 *
 * 为什么不直接读它的数据库：Android 沙箱下别的 App 的 data 目录（含 Room/SQLite）
 * 只有 root 才能读，而不背单词也不对外导出学习数据。我们唯一合法拿到的，是它
 * **画在屏幕上的文字** —— 也就是本 App 无障碍服务已经能读到的那部分。
 * 所以这里做两件事：
 *   1) 在「不背单词」里出现「已学 / 已掌握 / 词汇量 + 数字」时顺手记下（自动，可能有漏）；
 *   2) 抓不到就让用户手动填一次（准）。
 * 这个数字只做参考展示，不参与 Leitner 队列，也不会改「已掌握」的判定。
 */
object ProgressSync {

    private const val K_EXT = "ext_learned"
    private const val K_DAY = "ext_day"
    private const val K_SRC = "ext_src"

    /** 只要 1~5 位数字，且必须挨着“已学/已掌握/词汇量”这类词，避免把日期、天数误存。 */
    private val RE = Regex("(已学|已掌握|学过的?|词汇量|单词量|学过)[^0-9]{0,8}(\\d{2,5})")

    fun learned(ctx: Context): Int = Prefs.extLearned(ctx)

    fun day(ctx: Context): String = Prefs.extDay(ctx)

    fun src(ctx: Context): String = Prefs.extSrc(ctx)

    fun setManual(ctx: Context, n: Int) {
        Prefs.setExt(ctx, n, WordStore.todayKey(), "手动填写")
    }

    /**
     * 从无障碍事件里捞数字。返回 true 表示本轮刷新了（用于日志）。
     */
    fun scan(ctx: Context, texts: List<String>): Boolean {
        if (texts.isEmpty()) return false
        var best = 0
        for (t in texts) {
            val one = t.replace("\n", " ")
            for (m in RE.findAll(one)) {
                val n = m.groupValues[2].toIntOrNull() ?: continue
                if (n in 20..99999 && n > best) best = n
            }
        }
        if (best <= 0) return false
        val old = learned(ctx)
        if (best == old) return false
        Prefs.setExt(ctx, best, WordStore.todayKey(), "屏幕自动")
        Log.i("Cuoci", "[EXT] 不背单词已学 " + best + " 词")
        return true
    }
}
