package com.shilin.cuoci

import java.time.LocalDate

/**
 * 单词本页的档位过滤（v3.23）。
 *
 * 抽成纯函数是为了能跑单测：Activity 里没法验，但「近 7 天到底含不含今天」
 * 这种边界最容易被写错，单独放到这里用 JUnit 咬一遍。
 */
object WordBookFilter {

    const val ALL = 0
    const val TODAY = 1
    const val YESTERDAY = 2
    const val LAST_7 = 3
    const val LAST_30 = 4

    /**
     * 某一天（yyyy-MM-dd）是否落在档位里。
     * 近 N 天含今天：LAST_7 = 今天 + 前 6 天，LAST_30 = 今天 + 前 29 天。
     */
    fun inRange(day: String, range: Int, today: String): Boolean {
        if (range == ALL) return true
        if (day > today) return false          // 时钟回拨产生的未来日期不参与「今天/近 N 天」
        val d = parse(day) ?: return false
        val t = parse(today) ?: return false
        return when (range) {
            TODAY -> d == t
            YESTERDAY -> d == t.minusDays(1)
            LAST_7 -> !d.isBefore(t.minusDays(6))
            LAST_30 -> !d.isBefore(t.minusDays(29))
            else -> true
        }
    }

    private fun parse(key: String): LocalDate? = try {
        LocalDate.parse(key)
    } catch (e: Exception) {
        null
    }
}
