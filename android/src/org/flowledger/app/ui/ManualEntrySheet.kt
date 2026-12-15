package org.flowledger.app.ui

import android.app.Activity
import android.app.DatePickerDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.flowledger.app.App
import java.time.LocalDate
import java.time.ZoneId

internal class ManualEntrySheet(private val activity: Activity, private val onSaved: () -> Unit) {
    private val dialog = activity.frostedDialog()
    private val zone = ZoneId.systemDefault()
    private var date = LocalDate.now(zone)
    private var income = false
    private var category: String? = null
    private var digits = ""
    private var saving = false

    private val expenseCategories = listOf(
        "餐饮", "购物", "交通", "生活缴费", "居住", "娱乐",
        "医疗", "教育", "人情", "金融费用", "通讯", "其他支出"
    )
    private val incomeCategories = listOf("工资", "收款", "理财收益", "其他收入")
    private val grid = activity.column { }
    private val companionArt = activity.mascot()
    private val amount = activity.moneyTv("¥0.00", 33f, C.ink, true, Gravity.START).apply {
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(20, 33, 1, TypedValue.COMPLEX_UNIT_SP)
    }
    private val note = EditText(activity).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine(true)
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        filters = arrayOf(InputFilter.LengthFilter(120))
        hint = "商户或备注（选填）"
        contentDescription = "商户或备注"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(C.ink)
        setHintTextColor(C.ink3)
        background = null
        setPadding(0, 0, 0, 0)
        minimumHeight = activity.dp(48)
        setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
    }

    private val expenseTab = button("支出") { switchDirection(false) }
    private val incomeTab = button("收入") { switchDirection(true) }
    private val dateButton = button("今天") { chooseDate() }

    fun show() = with(activity) {
        val top = row { setPadding(dp(17), dp(12), dp(12), dp(6)) }
        top.put(tv("记一笔", 23f, C.ink, true).apply {
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, 0, weight = 1f)
        top.put(button("关闭") { dialog.dismiss() }.apply {
            setPadding(dp(10), 0, dp(10), 0)
        })

        val panel = column {
            isFocusableInTouchMode = true
            put(top)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val body = column {
            setPadding(dp(16), dp(3), dp(16), dp(8))
            put(row {
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = rrect(C.brandSoft, 18)
                put(expenseTab, 0, weight = 1f)
                hspace(5)
                put(incomeTab, 0, weight = 1f)
            })
            space(10)
            put(grid)
            space(10)
            put(amountCard())
            space(10)
            put(keypad())
        }
        scroll.addView(body)
        panel.put(scroll, MATCH_PARENT, WRAP_CONTENT, 1f)
        panel.put(row {
            setPadding(dp(16), dp(5), dp(16), dp(14))
            put(button("再记一笔") { save(again = true) }, 0, weight = 1f)
            hspace(8)
            put(button("保存", prominent = true) { save(again = false) }, 0, weight = 1.5f)
        })
        switchDirection(false)
        dialog.setContentView(panel)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        panel.requestFocus()
        dialog.show()
        val available = window.decorView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            setLayout(minOf(available - dp(16), dp(520)), WRAP_CONTENT)
        }
    }

    private fun amountCard(): View = with(activity) {
        column {
            setPadding(dp(13), dp(5), dp(13), 0)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(C.goldSoft, 0xFFFFFBF3.toInt())).apply {
                cornerRadius = dp(21).toFloat()
                setStroke(dp(1), 0xFFECDDBD.toInt())
            }
            put(row {
                put(dateButton.apply { setPadding(dp(9), 0, dp(9), 0) })
                hspace(9)
                put(amount, 0, weight = 1f)
                put(companionArt, dp(52), dp(52))
            })
            rule(0xFFE8DDBE.toInt())
            put(note)
        }
    }

    private fun keypad(): View = with(activity) {
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"),
            listOf("7", "8", "9"), listOf(".", "0", "⌫"))
        column {
            for ((index, keys) in rows.withIndex()) {
                if (index > 0) space(4)
                put(row {
                    for ((col, key) in keys.withIndex()) {
                        if (col > 0) hspace(6)
                        val keyView = button(key) { typeKey(key) }.apply {
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                            tapLabel(key)
                        }
                        put(keyView, 0, weight = 1f)
                    }
                })
            }
        }
    }

    private fun TextView.tapLabel(key: String) {
        if (key == "⌫") contentDescription = "删除一位"
        if (key == ".") contentDescription = "小数点"
    }

    private fun typeKey(key: String) {
        if (saving) return
        hideKeyboard()
        digits = when {
            key == "⌫" -> digits.dropLast(1)
            key == "." && '.' !in digits -> digits.ifEmpty { "0" } + "."
            key == "." -> digits
            '.' in digits && digits.substringAfter('.').length >= 2 -> digits
            '.' !in digits && digits.length >= 9 -> digits
            digits == "0" -> key
            else -> digits + key
        }
        amount.text = "¥" + digits.ifEmpty { "0.00" }
    }

    private fun switchDirection(value: Boolean) {
        if (saving) return
        if (income != value) category = null
        income = value
        paintTab(expenseTab, !income)
        paintTab(incomeTab, income)
        renderCategories()
    }

    private fun paintTab(tab: TextView, selected: Boolean) = with(activity) {
        tab.isSelected = selected
        tab.setTextColor(if (selected) Color.WHITE else C.brandDeep)
        tab.background = rrect(if (selected) C.brand else Color.TRANSPARENT, 14)
    }

    private fun renderCategories(): Unit = with(activity) {
        grid.removeAllViews()
        (if (income) incomeCategories else expenseCategories).chunked(4).forEachIndexed { index, names ->
            if (index > 0) grid.space(5)
            grid.put(row {
                names.forEachIndexed { col, name ->
                    if (col > 0) hspace(5)
                    val on = category == name
                    val tile = column {
                        gravity = Gravity.CENTER
                        minimumHeight = dp(66)
                        isSelected = on
                        contentDescription = name
                        background = rrect(if (on) C.brandSoft else C.surface, 15, if (on) C.brand else C.line)
                        setPadding(dp(2), dp(3), dp(2), dp(4))
                        put(categoryArt(name), dp(38), dp(38))
                        space(3)
                        put(tv(name, 12f, if (on) C.brandDeep else C.ink2, on, Gravity.CENTER).apply {
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        })
                        pressFeedback()
                        setOnClickListener {
                            if (!saving) {
                                category = name
                                renderCategories()
                            }
                        }
                    }
                    put(tile, 0, weight = 1f)
                }
            })
        }
    }

    private fun chooseDate() {
        if (saving) return
        hideKeyboard()
        DatePickerDialog(activity, { _, year, month, day ->
            date = LocalDate.of(year, month + 1, day)
            dateButton.text = if (date == LocalDate.now(zone)) "今天" else "${date.monthValue}月${date.dayOfMonth}日"
        }, date.year, date.monthValue - 1, date.dayOfMonth).show()
    }

    private fun hideKeyboard() {
        if (!note.hasFocus()) return
        activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(note.windowToken, 0)
        note.clearFocus()
    }

    private fun save(again: Boolean) {
        if (saving) return
        val cents = (digits.substringBefore('.').toLongOrNull() ?: 0L) * 100L +
            (digits.substringAfter('.', "").padEnd(2, '0').toLongOrNull() ?: 0L)
        if (cents <= 0L) {
            Snack.showInDialog(dialog, activity, "请输入大于 0 的金额")
            return
        }
        saving = true
        hideKeyboard()
        val description = note.text.toString().trim().ifBlank { null }
        val selected = category
        val isIncome = income
        val now = java.time.ZonedDateTime.now(zone)
        val at = if (date == now.toLocalDate()) now.toInstant() else date.atTime(12, 0).atZone(zone).toInstant()
        App.io.execute {
            val saved = runCatching {
                App.repo.addManual(cents, isIncome, description, selected, at)
            }.getOrNull() != null
            activity.runOnUiThread {
                saving = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (!saved) {
                    if (dialog.isShowing) Snack.showInDialog(dialog, activity, "保存失败，请重试")
                    else Snack.show(activity, "保存失败，请重试")
                    return@runOnUiThread
                }
                onSaved()
                if (dialog.isShowing && again) {
                    digits = ""
                    amount.text = "¥0.00"
                    note.text.clear()
                    if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                        companionArt.animate().translationY(-activity.dp(4).toFloat()).rotation(-6f)
                            .setDuration(135).withEndAction {
                                companionArt.animate().translationY(0f).rotation(0f).setDuration(200).start()
                            }.start()
                    }
                    Snack.showInDialog(dialog, activity, "已保存，可以再记一笔")
                } else dialog.dismiss()
            }
        }
    }

    private fun button(label: String, prominent: Boolean = false, action: () -> Unit): TextView =
        activity.tv(label, 14f, if (prominent) Color.WHITE else C.brandDeep, true, Gravity.CENTER).apply {
            minimumHeight = activity.dp(48)
            background = activity.rrect(if (prominent) C.brand else C.surface, 14, if (prominent) null else C.line)
            pressFeedback()
            setOnClickListener { action() }
        }
}
