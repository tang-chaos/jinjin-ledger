package org.flowledger.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.max

/**
 * 圆滑折线图。
 *
 * 用 Catmull-Rom 转三次贝塞尔，曲线经过每个数据点但不在点之间折线化。
 * 控制点会被夹在绘图区内，避免曲线冲出上下边界——这是折线“圆滑”最常翻车的地方。
 */
class LineChartView(context: Context) : View(context) {

    private var values: List<Long> = emptyList()
    private var labels: List<String> = emptyList()

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = C.brand
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.surface
        style = Paint.Style.FILL
    }
    private val baseline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.line
        strokeWidth = dp(1f)
    }
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.ink3
        textSize = sp(9.5f)
    }
    private val peakText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.ink2
        textSize = sp(10f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.ink3
        textSize = sp(11f)
        textAlign = Paint.Align.CENTER
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity

    fun setSeries(values: List<Long>, labels: List<String>) {
        this.values = values
        this.labels = labels
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(148f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val padLeft = dp(4f)
        val padRight = dp(4f)
        val padTop = dp(18f)
        val padBottom = dp(18f)
        val left = padLeft
        val right = width - padRight
        val top = padTop
        val bottom = height - padBottom
        val w = right - left
        val h = bottom - top

        canvas.drawLine(left, bottom, right, bottom, baseline)

        if (values.isEmpty() || values.all { it == 0L }) {
            canvas.drawText("这段时间没有记录", width / 2f, top + h / 2f, empty)
            return
        }

        val maxValue = values.max().coerceAtLeast(1L)
        val n = values.size
        val stepX = if (n > 1) w / (n - 1) else 0f

        fun px(i: Int) = if (n > 1) left + stepX * i else left + w / 2f
        fun py(v: Long) = bottom - (v.toFloat() / maxValue) * h

        val points = values.mapIndexed { i, v -> px(i) to py(v) }

        // 曲线
        val curve = Path()
        curve.moveTo(points[0].first, points[0].second)
        for (i in 0 until n - 1) {
            val p0 = points[max(0, i - 1)]
            val p1 = points[i]
            val p2 = points[i + 1]
            val p3 = points[minOf(n - 1, i + 2)]
            val c1x = p1.first + (p2.first - p0.first) / 6f
            val c1y = (p1.second + (p2.second - p0.second) / 6f).coerceIn(top, bottom)
            val c2x = p2.first - (p3.first - p1.first) / 6f
            val c2y = (p2.second - (p3.second - p1.second) / 6f).coerceIn(top, bottom)
            curve.cubicTo(c1x, c1y, c2x, c2y, p2.first, p2.second)
        }

        // 面积
        val area = Path(curve)
        area.lineTo(points.last().first, bottom)
        area.lineTo(points.first().first, bottom)
        area.close()
        fill.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(0x3314584F, 0x0014584F),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawPath(area, fill)

        canvas.drawPath(curve, line)

        // 峰值点
        val peakIndex = values.indexOf(maxValue)
        if (n <= 12) {
            points.forEach { (x, y) ->
                canvas.drawCircle(x, y, dp(3.2f), dot)
                canvas.drawCircle(x, y, dp(3.2f), line)
            }
        } else {
            val (x, y) = points[peakIndex]
            canvas.drawCircle(x, y, dp(3.4f), dot)
            canvas.drawCircle(x, y, dp(3.4f), line)
        }

        // 轴标签：首、中、尾
        axis.textAlign = Paint.Align.LEFT
        if (labels.isNotEmpty()) canvas.drawText(labels.first(), left, bottom + dp(13f), axis)
        axis.textAlign = Paint.Align.RIGHT
        if (labels.isNotEmpty()) canvas.drawText(labels.last(), right, bottom + dp(13f), axis)
        if (labels.size > 2) {
            axis.textAlign = Paint.Align.CENTER
            canvas.drawText(labels[labels.size / 2], left + w / 2f, bottom + dp(13f), axis)
        }

        // 峰值金额
        axis.textAlign = Paint.Align.LEFT
        canvas.drawText("最高 ¥" + money(maxValue), left, dp(11f), peakText)
    }
}

/**
 * 日历。
 *
 * 两种模式：
 *   - 月视图：7 列日期格，颜色越深花得越多，点某一天看当天明细；
 *   - 年视图：3 列 × 4 行的月份格，点某个月看该月明细。
 *
 * 点击不做“跳到别的页面”，而是就地弹明细——用户点日历的意图是「这天/这月花了什么」，
 * 不是「换一个统计口径」。
 */
class CalendarHeatView(context: Context) : View(context) {

    private companion object {
        const val MODE_MONTH = 0
        const val MODE_YEAR = 1
    }

    private var mode = MODE_MONTH
    private var month: YearMonth = YearMonth.now()
    private var year: Int = LocalDate.now().year
    private var daily: Map<LocalDate, Long> = emptyMap()
    private var monthly: Map<Int, Long> = emptyMap()
    private var maxValue: Long = 1

    var onDayClick: (LocalDate) -> Unit = {}
    var onMonthClick: (Int) -> Unit = {}

    private val cellBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dayText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = sp(10.5f)
    }
    private val monthText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = sp(12f)
    }
    private val weekText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = sp(9.5f)
        color = C.ink3
    }
    private val todayRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = C.brand
        strokeWidth = dp(1.5f)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity

    private val weekNames = arrayOf("一", "二", "三", "四", "五", "六", "日")

    fun setMonth(month: YearMonth, daily: Map<LocalDate, Long>) {
        this.mode = MODE_MONTH
        this.month = month
        this.daily = daily
        this.maxValue = (daily.values.maxOrNull() ?: 0L).coerceAtLeast(1L)
        requestLayout()
        invalidate()
    }

    fun setYear(year: Int, monthly: Map<Int, Long>) {
        this.mode = MODE_YEAR
        this.year = year
        this.monthly = monthly
        this.maxValue = (monthly.values.maxOrNull() ?: 0L).coerceAtLeast(1L)
        requestLayout()
        invalidate()
    }

    private fun monthRowCount(): Int {
        val offset = month.atDay(1).dayOfWeek.value - 1
        return ((offset + month.lengthOfMonth()) + 6) / 7
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (mode == MODE_YEAR) {
            setMeasuredDimension(w, (dp(52f) * 4).toInt() + dp(4f).toInt())
        } else {
            val cell = (w - dp(2f)) / 7f
            setMeasuredDimension(w, (dp(16f) + monthRowCount() * cell).toInt())
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == MODE_YEAR) drawYear(canvas) else drawMonth(canvas)
    }

    // ——— 年视图：12 个月份格 ———
    private fun drawYear(canvas: Canvas) {
        val cellW = width / 3f
        val cellH = dp(52f)
        for (index in 0..11) {
            val row = index / 3
            val col = index % 3
            val rect = RectF(
                col * cellW + dp(3f),
                row * cellH + dp(2f),
                (col + 1) * cellW - dp(3f),
                (row + 1) * cellH - dp(3f)
            )
            val value = monthly[index + 1] ?: 0L
            val ratio = (value.toFloat() / maxValue).coerceIn(0f, 1f)
            paintShade(rect, value, ratio, canvas)
            monthText.color = if (ratio > 0.45f) Color.WHITE else C.ink2
            canvas.drawText(
                "%d月".format(index + 1),
                rect.centerX(),
                rect.centerY() + dp(4.5f),
                monthText
            )
            if (value > 0) {
                weekText.let {
                    it.color = if (ratio > 0.45f) 0xCCFFFFFF.toInt() else C.ink3
                    canvas.drawText(
                        "¥" + shortMoney(value),
                        rect.centerX(),
                        rect.centerY() + dp(16f),
                        it
                    )
                    it.color = C.ink3
                }
            }
            if (year == LocalDate.now().year && index + 1 == LocalDate.now().monthValue) {
                canvas.drawRoundRect(rect, dp(8f), dp(8f), todayRing)
            }
        }
    }

    // ——— 月视图：日期格 ———
    private fun drawMonth(canvas: Canvas) {
        val cell = (width - dp(2f)) / 7f
        val startY = dp(16f)

        for (i in 0..6) {
            canvas.drawText(weekNames[i], cell * i + cell / 2f, dp(10f), weekText)
        }

        val offset = month.atDay(1).dayOfWeek.value - 1
        val today = LocalDate.now()

        for (day in 1..month.lengthOfMonth()) {
            val index = offset + day - 1
            val col = index % 7
            val row = index / 7
            val cx = col * cell
            val cy = startY + row * cell
            val rect = RectF(cx + dp(1.5f), cy + dp(1.5f), cx + cell - dp(1.5f), cy + cell - dp(1.5f))

            val date = month.atDay(day)
            val value = daily[date] ?: 0L
            val ratio = (value.toFloat() / maxValue).coerceIn(0f, 1f)

            paintShade(rect, value, ratio, canvas)

            dayText.color = if (ratio > 0.45f) Color.WHITE else C.ink2
            canvas.drawText(day.toString(), rect.centerX(), rect.centerY() + dp(3.6f), dayText)

            if (date == today) canvas.drawRoundRect(rect, dp(6f), dp(6f), todayRing)
        }
    }

    private fun paintShade(rect: RectF, value: Long, ratio: Float, canvas: Canvas) {
        cellBg.color = if (value > 0) {
            val alpha = (40 + 190 * ratio).toInt()
            Color.argb(alpha, Color.red(C.brand), Color.green(C.brand), Color.blue(C.brand))
        } else {
            0xFFF1EFE8.toInt()
        }
        canvas.drawRoundRect(rect, dp(6f), dp(6f), cellBg)
    }

    private fun shortMoney(cents: Long): String {
        val yuan = cents / 100
        return if (yuan >= 10000) "%.1f万".format(yuan / 10000.0) else "%,d".format(yuan)
    }

    // ——— 点击 ———
    private var downX = 0f
    private var downY = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (kotlin.math.abs(event.x - downX) + kotlin.math.abs(event.y - downY) > dp(18f)) return true
                if (mode == MODE_YEAR) {
                    val cellW = width / 3f
                    val cellH = dp(52f)
                    val col = (event.x / cellW).toInt().coerceIn(0, 2)
                    val row = (event.y / cellH).toInt().coerceIn(0, 3)
                    val m = row * 3 + col + 1
                    if (m in 1..12) onMonthClick(m)
                } else {
                    val cell = (width - dp(2f)) / 7f
                    val startY = dp(16f)
                    if (event.y < startY) return true
                    val col = (event.x / cell).toInt().coerceIn(0, 6)
                    val row = ((event.y - startY) / cell).toInt()
                    val offset = month.atDay(1).dayOfWeek.value - 1
                    val day = row * 7 + col - offset + 1
                    if (day in 1..month.lengthOfMonth()) onDayClick(month.atDay(day))
                }
                performClick()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
