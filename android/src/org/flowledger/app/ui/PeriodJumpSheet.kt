package org.flowledger.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.NumberPicker
import android.widget.TextView
import org.flowledger.ledger.PeriodRanges
import org.flowledger.ledger.StatPeriod
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 周期跳转选择器（底部滚轮）。
 *
 * 箭头一期一期翻适合微调；跨月、跨年时太慢，所以点区间标签弹出这个选择器直接跳。
 *   - 按周：单列，列出最近 120 周；
 *   - 按月：年 + 月 两列；
 *   - 按年：单列年。
 * 不允许跳到未来，与箭头置灰的规则一致。
 */
class PeriodJumpSheet(
    private val activity: Activity,
    private val period: StatPeriod,
    private val today: LocalDate,
    private val anchor: LocalDate,
    private val onJump: (LocalDate) -> Unit
) {

    private val weekFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd")

    fun show() {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.45f)
            setGravity(Gravity.BOTTOM)
        }

        val sheet = activity.column {
            setBackground(topRounded())
            setPadding(0, activity.dp(6), 0, activity.dp(16))
        }
        sheet.put(activity.sheetGrabber())

        val title = when (period) {
            StatPeriod.WEEK -> "选择周"
            StatPeriod.MONTH -> "选择月份"
            StatPeriod.YEAR -> "选择年份"
            StatPeriod.CUSTOM -> "选择区间"
        }

        // 完成按钮的回调在滚轮建好之后才赋值，避免依赖子视图顺序
        var onDone: () -> Unit = {}

        val topBar = activity.row {
            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(4))
        }
        topBar.put(
            activity.tv("取消", 14f, C.ink3).apply {
                setPadding(activity.dp(8), activity.dp(6), activity.dp(8), activity.dp(6))
                pressFeedback()
                setOnClickListener { dialog.dismiss() }
            }
        )
        topBar.put(
            activity.tv(title, 15f, C.ink, true, Gravity.CENTER),
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        topBar.put(
            activity.tv("完成", 14f, C.brand, true).apply {
                setPadding(activity.dp(8), activity.dp(6), activity.dp(8), activity.dp(6))
                pressFeedback()
                setOnClickListener { onDone() }
            }
        )
        sheet.put(topBar)

        val pickers = activity.row {
            gravity = Gravity.CENTER
            setPadding(activity.dp(24), activity.dp(8), activity.dp(24), 0)
        }
        sheet.put(pickers)

        when (period) {
            StatPeriod.WEEK -> {
                val todayMonday = PeriodRanges.mondayOf(today)
                val weeks = (0..120).map { todayMonday.minusWeeks(it.toLong()) }.reversed()
                val labels = weeks.map {
                    "%s 至 %s".format(it.format(weekFmt), it.plusDays(6).format(weekFmt))
                }.toTypedArray()
                val targetMonday = PeriodRanges.mondayOf(anchor)
                val picker = numberPicker(0, weeks.lastIndex).apply {
                    // 必须关掉回绕：否则滚到最后一项会跳回最早的 120 周前，看起来像“后面还有未来的日期”
                    wrapSelectorWheel = false
                    displayedValues = labels
                    value = weeks.indexOf(targetMonday).coerceAtLeast(0)
                }
                pickers.put(picker, 0, activity.dp(168), 1.6f)
                onDone = {
                    onJump(weeks[picker.value])
                    dialog.dismiss()
                }
            }

            StatPeriod.MONTH, StatPeriod.YEAR -> {
                val maxYear = today.year
                val yearPicker = numberPicker(2000, maxYear).apply {
                    wrapSelectorWheel = false
                    value = anchor.year.coerceIn(2000, maxYear)
                }
                pickers.put(yearPicker, 0, activity.dp(168), 1.2f)

                var monthPicker: NumberPicker? = null
                if (period == StatPeriod.MONTH) {
                    val mp = numberPicker(1, 12).apply {
                        wrapSelectorWheel = false
                        setFormatter { "%02d".format(it) }
                        value = anchor.monthValue
                    }
                    monthPicker = mp
                    pickers.put(mp, 0, activity.dp(168), 1f)
                }

                onDone = {
                    val year = yearPicker.value
                    val month = monthPicker?.value ?: 1
                    val target = if (period == StatPeriod.MONTH) {
                        LocalDate.of(year, month, 1)
                    } else {
                        LocalDate.of(year, 1, 1)
                    }
                    val limit = if (period == StatPeriod.MONTH) {
                        today.withDayOfMonth(1)
                    } else {
                        LocalDate.of(today.year, 1, 1)
                    }
                    if (target.isAfter(limit)) {
                        Snack.showInDialog(dialog, activity, "不能选择未来的日期")
                    } else {
                        onJump(target)
                        dialog.dismiss()
                    }
                }
            }

            StatPeriod.CUSTOM -> Unit
        }

        dialog.setContentView(sheet)
        dialog.setOnShowListener {
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    private fun topRounded(): GradientDrawable = GradientDrawable().apply {
        setColor(C.surface)
        val r = activity.dp(20).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }

    private fun numberPicker(min: Int, max: Int): NumberPicker =
        NumberPicker(activity).apply {
            minValue = min
            maxValue = max
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
        }
}
