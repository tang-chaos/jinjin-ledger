package org.flowledger.app.capture

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// Main-thread only. Store observed intervals, never infer when a killed process went offline.
object Outages {
    private fun prefs(c: Context) = c.getSharedPreferences("guard_outages", Context.MODE_PRIVATE)
    private const val GRACE = 10_000L
    private fun day(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
    private fun recent() = (0L..6L).map { LocalDate.now().minusDays(it) }

    fun waiting(c: Context, disconnected: Boolean = false, observedAt: Long = System.currentTimeMillis()) {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val start = p.getLong("since", minOf(now, observedAt))
        if (!p.contains("since")) p.edit().putLong("since", start).apply()
        if (!p.getBoolean("counted", false) && (disconnected || now - start >= GRACE)) {
            val key = "lost.${day(start)}"
            p.edit().putBoolean("counted", true).putInt(key, p.getInt(key, 0) + 1).apply()
        }
    }

    fun connected(c: Context) = end(c, true)
    fun pause(c: Context) = end(c, false)

    private fun end(c: Context, recovered: Boolean) {
        val p = prefs(c)
        if (!p.contains("since")) return
        val now = System.currentTimeMillis()
        val start = p.getLong("since", now)
        waiting(c)
        val edit = p.edit().remove("since").remove("counted")
        if (p.getBoolean("counted", false)) {
            val days = recent()
            val zone = ZoneId.systemDefault()
            for (date in days) {
                val from = maxOf(start, date.atStartOfDay(zone).toInstant().toEpochMilli())
                val to = minOf(now, date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
                val key = "ms.$date"
                if (to > from) edit.putLong(key, p.getLong(key, 0) + to - from)
            }
            if (recovered) {
                val key = "ok.${day(now)}"
                edit.putInt(key, p.getInt(key, 0) + 1)
            }
            p.all.keys.filter { '.' in it && it.substringAfter('.') !in days.map(LocalDate::toString) }
                .forEach { edit.remove(it) }
        }
        edit.apply()
    }

    fun summary(c: Context): String = buildString {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val since = if (p.getBoolean("counted", false)) p.getLong("since", now) else now
        val zone = ZoneId.systemDefault()
        appendLine("最近 7 天 · 断线 / 恢复 / 等待时长")
        for ((index, date) in recent().withIndex()) {
            val from = maxOf(since, date.atStartOfDay(zone).toInstant().toEpochMilli())
            val to = minOf(now, date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            val seconds = (p.getLong("ms.$date", 0) + maxOf(0L, to - from)) / 1000
            val lost = p.getInt("lost.$date", 0)
            val ok = p.getInt("ok.$date", 0)
            if (index == 0 || lost + ok > 0 || seconds > 0) {
                appendLine("${if (index == 0) "今天" else date.toString().takeLast(5)}　$lost 次 / $ok 次 / ${seconds / 60}分${seconds % 60}秒")
            }
        }
        append("按监听或进程断开、等待满 10 秒统计，未观测到的断线无法计入。")
    }
}