package org.flowledger.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** 各页共用标题栏，流水页另外显示当月收支。 */
class HeaderView(context: Context) : LinearLayout(context) {
    var onAddClick: () -> Unit = {}
    var onDiagnostics: () -> Unit = {}

    private val title = context.tv("斤斤计账", 24f, C.ink, true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        setOnLongClickListener { onDiagnostics(); true }
    }
    private val month = context.tv("", 13f, C.onBrandMuted, true)
    private val balance = context.moneyTv("", 35f, Color.WHITE, true, Gravity.START).apply {
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(19, 35, 1, TypedValue.COMPLEX_UNIT_SP)
        minimumHeight = context.dp(40)
    }
    private val metrics = mutableListOf<TextView>()
    private val summary = FrameLayout(context)

    init {
        orientation = VERTICAL

        val bar = context.row {
            setPadding(context.dp(18), context.dp(8), context.dp(18), context.dp(10))
        }
        bar.put(title, 0, weight = 1f)
        bar.hspace(12)
        bar.put(context.tv("＋ 记一笔", 14f, C.brandDeep, true, Gravity.CENTER).apply {
            setPadding(context.dp(14), context.dp(9), context.dp(14), context.dp(9))
            minimumHeight = context.dp(48)
            setBackground(context.rrect(C.goldSoft, 19, 0xFFEBD9B2.toInt()))
            pressFeedback()
            setOnClickListener { onAddClick() }
        })
        put(bar)

        summary.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR, intArrayOf(C.brandDeep, 0xFF2A6C52.toInt(), 0xFF488064.toInt())
        ).apply { cornerRadius = context.dp(24).toFloat() }
        summary.clipToOutline = true
        summary.setOnLongClickListener { onDiagnostics(); true }
        summary.addView(CoverLines(context), FrameLayout.LayoutParams(
            context.dp(143), context.dp(111), Gravity.TOP or Gravity.END
        ))

        val info = context.column {
            setPadding(context.dp(18), context.dp(16), context.dp(18), context.dp(16))
        }
        val badge = context.mascot()
        info.put(context.row {
            put(context.column {
                put(month)
                space(5)
                put(balance)
            }, 0, weight = 1f)
            hspace(6)
            put(badge, context.dp(92), context.dp(83))
        })
        info.space(7)

        val strip = context.row {
            gravity = Gravity.TOP
            setPadding(context.dp(12), context.dp(9), context.dp(10), context.dp(9))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(0x23FFFFFF, 0x0BFFFFFF)
            ).apply {
                cornerRadius = context.dp(14).toFloat()
                setStroke(context.dp(1), 0x3BFFFFFF)
            }
        }
        listOf("收入", "支出", "日均支出").forEachIndexed { i, label ->
            if (i > 0) strip.hspace(8)
            val value = context.moneyTv("", 14f, Color.WHITE, true, Gravity.START).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            metrics += value
            strip.put(context.column {
                put(context.tv(label, 11f, C.onBrandMuted))
                space(4)
                put(value)
            }, 0, weight = 1f)
        }
        info.put(strip)
        summary.addView(info, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        putCard(summary, sideDp = 16, bottomDp = 4)
    }

    fun selectTab(index: Int) {
        title.text = when (index) {
            0 -> "斤斤计账"
            1 -> "待处理"
            2 -> "统计"
            else -> "我的"
        }
        summary.visibility = if (index == 0) View.VISIBLE else View.GONE
    }

    fun setSummary(monthText: String, net: Long, income: Long, expense: Long, dailyAverage: Long) {
        month.text = "$monthText · 本月结余"
        balance.text = "¥${money(net)}"
        metrics[0].text = "¥${money(income)}"
        metrics[1].text = "¥${money(expense)}"
        metrics[2].text = "¥${money(dailyAverage)}"
    }

    private class CoverLines(context: Context) : View(context) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x28BDE7BE
            strokeWidth = context.dp(1).toFloat()
            style = Paint.Style.STROKE
        }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onDraw(canvas: Canvas) {
            for (ring in 0..3) {
                canvas.drawCircle(width - context.dp(36).toFloat(), -context.dp(16).toFloat(),
                    context.dp(49 + ring * 17).toFloat(), line)
            }
        }
    }
}
