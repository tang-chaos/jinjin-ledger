package org.flowledger.parse

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 交易时间解析。
 *
 * 原则：**系统投递时间优先，正文时间只做修正**。
 * 通知正文里的「12月8日 15:32」可能是补发通知里的旧交易，
 * 也可能是跨年（12月看到1月的记录），直接用会错到离谱。
 *
 * 修正条件（三条同时满足才采纳正文时间）：
 *   1. 能解析出合法日期；
 *   2. 与投递时间相差不超过 3 天；
 *   3. 不晚于投递时间 3 小时以上（晚于说明是预告，不是已发生）。
 */
internal object TimeResolver {

    private val MONTH_DAY = Regex("([0-9]{1,2})月([0-9]{1,2})日(?:\\s*([0-9]{1,2})[:：]([0-9]{2}))?")
    private val CLOCK = Regex("([0-9]{1,2})[:：]([0-9]{2})(?:[:：]([0-9]{2}))?")

    fun resolve(text: String, postedAt: Instant, zone: ZoneId): Instant {
        val match = MONTH_DAY.find(text) ?: return postedAt
        val month = match.groupValues[1].toIntOrNull() ?: return postedAt
        val day = match.groupValues[2].toIntOrNull() ?: return postedAt

        var hour = 0
        var minute = 0
        var second = 0
        if (match.groupValues[3].isNotEmpty()) {
            hour = match.groupValues[3].toIntOrNull() ?: 0
            minute = match.groupValues[4].toIntOrNull() ?: 0
        } else {
            val clock = CLOCK.find(text)
            if (clock != null) {
                hour = clock.groupValues[1].toIntOrNull() ?: 0
                minute = clock.groupValues[2].toIntOrNull() ?: 0
                second = clock.groupValues[3].toIntOrNull() ?: 0
            }
        }
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return postedAt

        val baseYear = postedAt.atZone(zone).year
        val candidate = runCatching {
            LocalDate.of(baseYear, month, day).atTime(LocalTime.of(hour, minute, second)).atZone(zone).toInstant()
        }.getOrNull() ?: return postedAt

        val adjusted = if (candidate.isAfter(postedAt.plusSeconds(3 * 3600))) {
            // 跨年：1 月看到「12月31日」的通知，应理解为去年
            runCatching {
                LocalDate.of(baseYear - 1, month, day)
                    .atTime(LocalTime.of(hour, minute, second)).atZone(zone).toInstant()
            }.getOrNull() ?: candidate
        } else candidate

        val gap = Duration.between(adjusted, postedAt).abs()
        return if (gap.toDays() > 3) postedAt else adjusted
    }
}
