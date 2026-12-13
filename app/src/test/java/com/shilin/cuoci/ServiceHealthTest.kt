package com.shilin.cuoci

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 监听健康度判定的单元测试（v3.19）。
 *
 * 这组用例只覆盖纯逻辑：三态判定、停顿时长换算、断开原因的人话解释。
 * 它们对应的真实故障是「过了 12 点一段时间不监听」——
 * 开关开着但服务被系统解绑、或设备休眠后 Handler 长时间没跑。
 */
class ServiceHealthTest {

    @Test
    fun 三态判定_开关关就是未开启() {
        assertEquals(ServiceHealth.OFF, ServiceHealth.statusOf(enabled = false, bound = false))
        // 开关关着但服务还挂着（刚关掉那一瞬）也算未开启，以开关为准
        assertEquals(ServiceHealth.OFF, ServiceHealth.statusOf(enabled = false, bound = true))
    }

    @Test
    fun 三态判定_开关开且实例在才是正常() {
        assertEquals(ServiceHealth.OK, ServiceHealth.statusOf(enabled = true, bound = true))
    }

    @Test
    fun 三态判定_开关开但没实例就是断开() {
        assertEquals(ServiceHealth.DEAD, ServiceHealth.statusOf(enabled = true, bound = false))
    }

    @Test
    fun 停顿不到阈值不算休眠() {
        assertNull(ServiceHealth.sleepLabel(0))
        assertNull(ServiceHealth.sleepLabel(20_000))   // 一次正常心跳
        assertNull(ServiceHealth.sleepLabel(88_000))   // 略超一次，不算
    }

    @Test
    fun 停顿超过阈值给出可读时长() {
        assertEquals("2 分钟", ServiceHealth.sleepLabel(120_000))
        assertEquals("15 分钟", ServiceHealth.sleepLabel(15 * 60_000L))
        assertEquals("1 小时 5 分钟", ServiceHealth.sleepLabel(65 * 60_000L))
    }

    @Test
    fun 时长换算的边界() {
        assertEquals("0 秒", ServiceHealth.durationLabel(0))
        assertEquals("59 秒", ServiceHealth.durationLabel(59_000))
        assertEquals("1 分钟", ServiceHealth.durationLabel(60_000))
        assertEquals("59 分钟", ServiceHealth.durationLabel(59 * 60_000L))
        assertEquals("1 小时 0 分钟", ServiceHealth.durationLabel(60 * 60_000L))
    }

    @Test
    fun 断开原因转成人话() {
        val unbind = ServiceHealth.deadHint("onUnbind：无障碍开关被关闭，或被系统解绑")
        assertTrue(unbind.contains("解绑"))

        val destroy = ServiceHealth.deadHint("onDestroy：进程被销毁")
        assertTrue(destroy.contains("销毁"))

        assertEquals("服务没绑上（刚开机、刚更新，或后台被清理）", ServiceHealth.deadHint(""))
    }

    @Test
    fun 分钟口径与界面一致() {
        // 179 秒按分钟截断是 2 分钟，180 秒正好 3 分钟
        assertEquals("2 分钟", ServiceHealth.sleepLabel(179_000))
        assertEquals("3 分钟", ServiceHealth.sleepLabel(180_000))
    }
}
