package org.flowledger.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.NumberPicker
import android.widget.TextView
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 自定义区间选择器（底部弹出）。
 *
 * 结构：顶栏（取消 · 选择时间 · 完成）→ 起止日期（点哪边编辑哪边）→ 年/月/日三列滚轮。
 *
 * 用框架自带的 `NumberPicker`：惯性滑动、吸附、无障碍都是现成的，
 * 自己画滚轮要处理手势与惯性边界，收益不大。
 */
class CustomRangeSheet(
    private val activity: Activity,
    start: LocalDate,
    end: LocalDate,
    private val onApply: (LocalDate, LocalDate) -> Unit,
    private val onDismiss: () -> Unit = {}
) {

    private var startDate: LocalDate = start
    private var endDate: LocalDate = end
    private var editingEnd = false

    private val fmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    private lateinit var startLabel: TextView
    private lateinit var endLabel: TextView
    private lateinit var startLine: View
    private lateinit var endLine: View

    private lateinit var yearPicker: NumberPicker
    private lateinit var monthPicker: NumberPicker
    private lateinit var dayPicker: NumberPicker

    private var syncing = false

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
            setPadding(0, activity.dp(6), 0, activity.dp(14))
        }
        sheet.put(activity.sheetGrabber())

        // ——— 顶栏 ———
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
            activity.tv("选择时间", 15f, C.ink, true, Gravity.CENTER),
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        topBar.put(
            activity.tv("完成", 14f, C.brand, true).apply {
                setPadding(activity.dp(8), activity.dp(6), activity.dp(8), activity.dp(6))
                pressFeedback()
                setOnClickListener {
                    when {
                        startDate.isAfter(endDate) ->
                            Snack.showInDialog(dialog, activity, "开始日期不能晚于结束")
                        ChronoUnit.DAYS.between(startDate, endDate) > 366 ->
                            Snack.showInDialog(dialog, activity, "最长可查一年")
                        else -> {
                            onApply(startDate, endDate)
                            dialog.dismiss()
                        }
                    }
                }
            }
        )
        sheet.put(topBar)

        // ——— 起止日期 ———
        val tabs = activity.row {
            gravity = Gravity.CENTER
            setPadding(activity.dp(24), activity.dp(8), activity.dp(24), activity.dp(2))
        }
        tabs.put(dateTab(true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        tabs.put(
            activity.tv("至", 13f, C.ink3, false, Gravity.CENTER),
            activity.dp(40), ViewGroup.LayoutParams.WRAP_CONTENT
        )
        tabs.put(dateTab(false), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        sheet.put(tabs)

        sheet.put(
            activity.tv("最长可查一年", 10.5f, C.ink3, false, Gravity.CENTER)
                .apply { setPadding(0, activity.dp(6), 0, activity.dp(6)) }
        )

        // ——— 三列滚轮 ———
        val pickers = activity.row { setPadding(activity.dp(16), 0, activity.dp(16), 0) }
        yearPicker = numberPicker(2000, LocalDate.now().year + 1).apply {
            wrapSelectorWheel = false
        }
        monthPicker = numberPicker(1, 12).apply {
            wrapSelectorWheel = false
            setFormatter { "%02d".format(it) }
        }
        dayPicker = numberPicker(1, 31).apply {
            wrapSelectorWheel = false
            setFormatter { "%02d".format(it) }
        }
        pickers.put(yearPicker, 0, activity.dp(160), 1.3f)
        pickers.put(monthPicker, 0, activity.dp(160), 1f)
        pickers.put(dayPicker, 0, activity.dp(160), 1f)
        sheet.put(pickers)

        val listener = NumberPicker.OnValueChangeListener { _, _, _ ->
            if (syncing) return@OnValueChangeListener
            val y = yearPicker.value
            val m = monthPicker.value.coerceIn(1, 12)
            val maxDay = YearMonth.of(y, m).lengthOfMonth()
            if (dayPicker.maxValue != maxDay) {
                syncing = true
                val keep = dayPicker.value.coerceAtMost(maxDay)
                dayPicker.maxValue = maxDay
                dayPicker.value = keep
                syncing = false
            }
            val d = dayPicker.value.coerceIn(1, maxDay)
            val picked = LocalDate.of(y, m, d)
            if (editingEnd) endDate = picked else startDate = picked
            paintTabs()
        }
        yearPicker.setOnValueChangedListener(listener)
        monthPicker.setOnValueChangedListener(listener)
        dayPicker.setOnValueChangedListener(listener)

        syncFromActive()
        paintTabs()

        dialog.setContentView(sheet)
        dialog.setOnDismissListener { onDismiss() }
        dialog.setOnShowListener {
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    private fun dateTab(isStart: Boolean): View {
        val col = activity.column { pressFeedback(0x0F171B1E) }
        val label = activity.tv("", 15f, C.ink, true, Gravity.CENTER).apply {
            setPadding(0, activity.dp(4), 0, activity.dp(6))
        }
        val line = View(activity)
        col.put(label, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        col.put(line, ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(2))
        col.setOnClickListener {
            editingEnd = !isStart
            syncFromActive()
            paintTabs()
        }
        if (isStart) {
            startLabel = label
            startLine = line
        } else {
            endLabel = label
            endLine = line
        }
        return col
    }

    private fun paintTabs() {
        startLabel.text = startDate.format(fmt)
        endLabel.text = endDate.format(fmt)
        startLabel.setTextColor(if (editingEnd) C.ink3 else C.brand)
        endLabel.setTextColor(if (editingEnd) C.brand else C.ink3)
        startLine.setBackgroundColor(if (editingEnd) Color.TRANSPARENT else C.brand)
        endLine.setBackgroundColor(if (editingEnd) C.brand else Color.TRANSPARENT)
    }

    private fun topRounded(): GradientDrawable = GradientDrawable().apply {
        setColor(C.surface)
        val r = activity.dp(20).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }

    private fun numberPicker(min: Int, max: Int): NumberPicker =
        NumberPicker(activity).apply {
            this.minValue = min
            this.maxValue = max
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
        }

    private fun syncFromActive() {
        val target = if (editingEnd) endDate else startDate
        syncing = true
        yearPicker.value = target.year
        monthPicker.value = target.monthValue
        val maxDay = target.lengthOfMonth()
        dayPicker.maxValue = maxDay
        dayPicker.value = target.dayOfMonth
        syncing = false
    }
}
