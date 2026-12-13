package com.shilin.cuoci

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 开机 / 覆盖安装后把监听拉起来（v3.19）。
 *
 * 能做什么、不能做什么，先说清楚：
 *  - 能做：启动前台常驻服务（[KeeperService]），并在「无障碍开关没恢复」「服务没绑上」时发一条提醒。
 *  - 不能做：无障碍服务本身是系统权限，App 无法用代码打开，必须你自己在系统设置里点一次。
 *    好在 Android 一般会把已授权的无障碍服务在开机后自动绑回来，这里只负责确认它到底有没有绑上。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val app = context.applicationContext
        LogStore.add("BOOT", "收到 " + action)

        KeeperService.start(app)

        if (!ServiceHealth.enabled(app)) {
            Notifier.alert(
                app,
                "开机后无障碍没恢复",
                "「错词捕手」的无障碍开关现在是关着的，打不开就抓不到「不背单词」的错词。点这条通知，在设置里把开关打开。"
            )
            LogStore.add("BOOT", "无障碍开关未开启，已发提醒")
            return
        }

        // 系统通常是异步绑回来的，给它几秒再确认；goAsync 保证这段时间进程不被立刻回收
        val pending = goAsync()
        Thread {
            try {
                Thread.sleep(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) 6000L else 3000L)
                if (ServiceHealth.bound()) {
                    LogStore.add("BOOT", "无障碍服务已自动恢复")
                } else {
                    Notifier.alert(
                        app,
                        "监听没起来",
                        "无障碍开关是开着的，但服务没绑上（后台被清理或刚开机）。打开「错词捕手」看一眼首页状态条，或去设置把无障碍开关关掉再打开一次。"
                    )
                    LogStore.add("BOOT", "开机后仍无法绑定，已发提醒")
                }
            } catch (e: Exception) {
                LogStore.add("BOOT", "开机自检异常：" + e.message)
            } finally {
                try {
                    pending.finish()
                } catch (e: Exception) {
                    // 忽略
                }
            }
        }.start()
    }
}
