package com.shilin.cuoci

import android.content.Context
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 监听健康度（v3.19）。
 *
 * 为什么需要它：无障碍服务「开关是开的」和「服务真的在跑」是两件事。
 * 开关在系统设置里是持久化的，但进程被清理、被省电策略冻结之后服务会 onUnbind，
 * 开关仍然是「开」，界面却什么都抓不到 —— 以前这种情况只有一个绿点，看不出问题。
 *
 * 三态：
 *  - [OFF]  无障碍开关没开（用户从没开，或者自己去关掉了）
 *  - [OK]   开关开着 + 服务实例在
 *  - [DEAD] 开关开着 + 没有服务实例（被系统回收 / 冻结 / 绑定还没完成）
 */
object ServiceHealth {

    const val OFF = 0
    const val OK = 1
    const val DEAD = 2

    /** 心跳是 20 秒一次；停顿超过 90 秒才算「真的停了」，避开偶发的调度抖动 */
    const val SLEEP_MIN_GAP_MS = 90_000L

    /** 首页/设置里提示「上次休眠」的时间窗：12 小时内的才提 */
    private const val SLEEP_SHOW_WINDOW_MS = 12 * 3600 * 1000L

    /** 休眠提示的最小长度：3 分钟以下不值得占一行 */
    private const val SLEEP_SHOW_MIN_MS = 3 * 60 * 1000L

    private val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    // ---------------- 纯逻辑（可单测，不碰 Context） ----------------

    fun statusOf(enabled: Boolean, bound: Boolean): Int = when {
        !enabled -> OFF
        bound -> OK
        else -> DEAD
    }

    /** 停顿时长转人话；不到阈值返回 null。 */
    fun sleepLabel(gapMs: Long): String? {
        if (gapMs < SLEEP_MIN_GAP_MS) return null
        return durationLabel(gapMs)
    }

    fun durationLabel(ms: Long): String {
        val sec = ms / 1000L
        return when {
            sec < 60 -> sec.toString() + " 秒"
            sec < 3600 -> (sec / 60).toString() + " 分钟"
            else -> (sec / 3600).toString() + " 小时 " + ((sec % 3600) / 60) + " 分钟"
        }
    }

    /** DEAD 时首页那句要怎么解释：开关开着但服务没绑上 */
    fun deadHint(reason: String): String = when {
        reason.contains("onUnbind") || reason.contains("断开") ->
            "服务被系统解绑了（多半是后台被清理或省电策略冻结）"
        reason.contains("onDestroy") -> "进程被销毁了"
        reason.isNotEmpty() -> reason
        else -> "服务没绑上（刚开机、刚更新，或后台被清理）"
    }

    // ---------------- 带 Context 的读写 ----------------

    fun enabled(ctx: Context): Boolean {
        val flat = try {
            Settings.Secure.getString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        } catch (e: Exception) {
            null
        } ?: return false
        return flat.split(':').any { it.contains("CuociAccessibilityService") }
    }

    fun bound(): Boolean = CuociAccessibilityService.instance != null

    fun state(ctx: Context): Int = statusOf(enabled(ctx), bound())

    fun noteBind(ctx: Context) {
        Prefs.setSvcBoundAt(ctx, System.currentTimeMillis())
        Prefs.clearSvcUnbind(ctx)
    }

    fun noteUnbind(ctx: Context, reason: String) {
        Prefs.setSvcUnbind(ctx, System.currentTimeMillis(), reason)
    }

    /** kind: "sleep" = 设备真休眠（elapsedRealtime 走、uptime 不走）；"freeze" = 进程被冻结 */
    fun noteSleep(ctx: Context, gapMs: Long, kind: String) {
        Prefs.setSvcSleep(ctx, System.currentTimeMillis(), gapMs, kind)
    }

    /** 首页状态条那一行字 */
    fun chipText(ctx: Context): String = when (state(ctx)) {
        OFF -> "无障碍服务未开启，点这里去打开"
        DEAD -> "监听已断开，点这里重新连接"
        else -> "正在监听「不背单词」"
    }

    /** 状态条下面那行补充说明；没有要说的就返回空串（界面据此隐藏） */
    fun detail(ctx: Context): String {
        val st = state(ctx)
        val sb = StringBuilder()

        if (st == OFF || st == DEAD) {
            val at = Prefs.svcUnbindAt(ctx)
            if (at > 0) {
                sb.append("上次断开：").append(timeFmt.format(Date(at)))
                sb.append("（").append(deadHint(Prefs.svcUnbindReason(ctx))).append("）")
            }
            if (st == DEAD) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append("去设置把这个开关关掉再打开一次，就能重新绑上。")
            }
            return sb.toString()
        }

        // 已连接：只提「最近真的停过」，而且只提 12 小时内、3 分钟以上的
        val sleepAt = Prefs.svcSleepAt(ctx)
        val sleepMs = Prefs.svcSleepMs(ctx)
        if (sleepAt <= 0 || sleepMs < SLEEP_SHOW_MIN_MS) return ""
        if (System.currentTimeMillis() - sleepAt > SLEEP_SHOW_WINDOW_MS) return ""

        val what = if (Prefs.svcSleepKind(ctx) == "sleep")
            "手机休眠" else "后台被冻结"
        return "⚠ " + timeFmt.format(Date(sleepAt)) + " 起" + what + " " +
            durationLabel(sleepMs) + "，那段时间抓不到词（亮屏 / 切回前台会自动恢复）"
    }
}
