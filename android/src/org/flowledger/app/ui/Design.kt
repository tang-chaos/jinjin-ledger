package org.flowledger.app.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/** 全应用的纸色、文字、品牌和语义色。 */
object C {
    val paper = 0xFFF8F5ED.toInt()
    val surface = 0xFFFFFEFA.toInt()
    val surfaceAlt = 0xFFF1EEE3.toInt()
    val ink = 0xFF1C2822.toInt()
    val ink2 = 0xFF435449.toInt()
    val ink3 = 0xFF57675D.toInt()
    val line = 0xFFE7E1D3.toInt()
    val brand = 0xFF21634C.toInt()
    val brandDeep = 0xFF123B31.toInt()
    val brandHighlight = 0xFF267055.toInt()
    val brandSoft = 0xFFE4EEDF.toInt()
    val onBrandMuted = 0xFFD6EFE0.toInt()
    val connected = 0xFF278249.toInt()
    val accent = 0xFFAA362D.toInt()
    val accentSoft = 0xFFFCEBE6.toInt()
    val gold = 0xFF80541B.toInt()
    val goldSoft = 0xFFFFEBC4.toInt()
    val systemGray = 0xFF5F6D65.toInt()
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** 新版 Android 的内容延伸到系统栏，留白由应用自身绘制。 */
fun Activity.applyLedgerInsets(root: View) {
    if (Build.VERSION.SDK_INT < 30) return
    @Suppress("DEPRECATION")
    window.setDecorFitsSystemWindows(false)
    val lightStatus = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
    val lightNavigation = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    root.setOnApplyWindowInsetsListener { _, insets ->
        // Android 15+ ignores the navigation bar background when using gestures.
        val buttons = insets.getInsetsIgnoringVisibility(WindowInsets.Type.tappableElement())
        val gestureBar = Build.VERSION.SDK_INT >= 35 &&
            buttons.left == 0 && buttons.right == 0 && buttons.bottom == 0
        val appearance = if (gestureBar) lightStatus or lightNavigation else lightStatus
        root.windowInsetsController?.setSystemBarsAppearance(appearance, lightStatus or lightNavigation)
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        WindowInsets.CONSUMED
    }
}

private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
private val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

fun Context.rrect(color: Int, radiusDp: Int = 18, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(strokeDp).coerceAtLeast(1), strokeColor)
    }

fun Context.tv(
    text: CharSequence,
    sizeSp: Float = 14f,
    color: Int = C.ink,
    bold: Boolean = false,
    gravity: Int = Gravity.START
): TextView = TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color)
    this.gravity = gravity
    includeFontPadding = false
    typeface = if (bold) medium else regular
    // 字距随字号变化：大字收紧、正文归零、小字略放——固定一个字距在某个尺寸上一定不对
    letterSpacing = when {
        sizeSp >= 26f -> -0.022f
        sizeSp >= 17f -> -0.012f
        sizeSp >= 13f -> 0f
        else -> 0.012f
    }
}

/**
 * 1dp 分隔线。
 *
 * **不要用 `put(hairline())` 添加它**——`put` 会把高度重建成 WRAP_CONTENT，
 * 而裸 View 在 AT_MOST 测量下会被撑满父容器剩余空间（`View.getDefaultSize` 对 AT_MOST
 * 直接返回 specSize），于是 1dp 的细线会变成占满下半屏的色块。
 * 一律用 [rule]。
 */
fun LinearLayout.rule(color: Int = C.line) {
    addView(
        View(context).apply { setBackgroundColor(color) },
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1))
    )
}

fun Context.gap(heightDp: Int): View = View(this).apply {
    layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
}

/**
 * 插入一段竖向留白。
 *
 * 必须用这个而不是 `put(gap(n))`：`put` 会重建 LayoutParams，
 * 把 gap 自身的高度冲成 WRAP_CONTENT（即 0），结果所有间距都消失。
 */
fun LinearLayout.space(heightDp: Int) {
    addView(View(context), LinearLayout.LayoutParams(1, context.dp(heightDp)))
}

fun Context.column(block: LinearLayout.() -> Unit): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        block()
    }

fun Context.row(block: LinearLayout.() -> Unit): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        block()
    }

/**
 * 往 LinearLayout 里放一个子视图。
 *
 * 关键点：[width] 留空时按容器方向决定默认值——
 * 竖容器默认铺满（MATCH_PARENT），横容器默认包住内容（WRAP_CONTENT）。
 * 之前一律用 MATCH_PARENT 当默认值，结果横排里的第二个元素会把整行吃掉：
 * 提示条的「去设置」占满整行、标题被挤成 0 宽（所以看不见），
 * 列表行的文字同理被推到屏幕外。这类问题不会崩，只会「东西不见了」，最难查。
 */
fun LinearLayout.put(
    v: View,
    width: Int? = null,
    height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
    weight: Float = 0f
) {
    val w = width ?: if (orientation == LinearLayout.HORIZONTAL) {
        ViewGroup.LayoutParams.WRAP_CONTENT
    } else {
        ViewGroup.LayoutParams.MATCH_PARENT
    }
    addView(v, LinearLayout.LayoutParams(w, height, weight))
}

/** 横向留白。必须显式给宽度，不能用 [put] 的默认值。 */
fun LinearLayout.hspace(widthDp: Int) {
    addView(View(context), LinearLayout.LayoutParams(context.dp(widthDp), 1))
}

/** 放一张卡片，并把外边距一起设好——[put] 会重建 LayoutParams，直接用它会把边距冲掉。 */
fun LinearLayout.putCard(v: View, topDp: Int = 0, bottomDp: Int = 12, sideDp: Int = 0) {
    addView(
        v,
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = context.dp(topDp)
            bottomMargin = context.dp(bottomDp)
            leftMargin = context.dp(sideDp)
            rightMargin = context.dp(sideDp)
        }
    )
}

/** 通用内容卡片。 */
fun Context.card(padH: Int = 16, padV: Int = 14, block: LinearLayout.() -> Unit): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackground(rrect(C.surface, 20, C.line))
        setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
        block()
    }

/** 圆形字标：用分类首字当图标，不依赖任何图片资源。 */
fun Context.glyph(ch: String, sizeDp: Int = 38, fg: Int = C.brand, bg: Int = C.brandSoft): TextView =
    TextView(this).apply {
        text = ch.take(1)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(fg)
        gravity = Gravity.CENTER
        includeFontPadding = false
        typeface = medium
        setBackground(rrect(bg, sizeDp / 2))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

/** 金额用等宽数字（tnum）：列表里数字不会因为字形宽度不同而左右跳。 */
fun TextView.tabular(): TextView = apply {
    fontFeatureSettings = "tnum"
}

fun Context.moneyTv(
    text: CharSequence,
    sizeSp: Float,
    color: Int,
    bold: Boolean = true,
    gravity: Int = Gravity.END
): TextView = tv(text, sizeSp, color, bold, gravity).tabular()

/**
 * 按压反馈：按下瞬间立即缩小 + 稍微变淡，抬手用弹簧回位。
 *
 * 不用水波纹：水波纹是 Material 的语言，且在深色卡片上会像蒙了一层灰。
 * 苹果的做法是「按下立刻有反馈，抬手有回弹」——缩放最小、最不抢眼。
 */
fun View.pressFeedback(@Suppress("UNUSED_PARAMETER") color: Int = 0) {
    setOnTouchListener { v, event ->
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> v.animate()
                .scaleX(0.965f).scaleY(0.965f).alpha(0.75f)
                .setDuration(90).start()

            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> v.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
                .setDuration(220).start()
        }
        false
    }
}

fun money(cents: Long): String {
    val neg = cents < 0
    val v = abs(cents)
    return (if (neg) "-" else "") + "%,d.%02d".format(v / 100, v % 100)
}

fun moneyWithSign(cents: Long): String = "¥" + money(cents)

fun Context.categoryBadge(category: String): View = categoryArt(category)

/**
 * 环形图。用长度和角度表达占比，中心放总额——数字永远是主角。
 */
class DonutChartView(context: Context) : View(context) {

    private data class Slice(val label: String, val value: Long, val color: Int)

    private var slices: List<Slice> = emptyList()
    private var totalText: String = ""
    private var caption: String = ""

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFF0EDE3.toInt()
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.ink
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.ink3
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val palette = intArrayOf(
        0xFF14584F.toInt(), 0xFF2E7D6B.toInt(), 0xFF8FA9A0.toInt(),
        0xFFC0553C.toInt(), 0xFFD9906F.toInt(), 0xFFB0812A.toInt(),
        0xFF6B7C93.toInt(), 0xFFA9A29B.toInt()
    )

    private fun dp(v: Int): Int = context.dp(v)

    fun setData(values: List<Pair<String, Long>>, total: String, caption: String) {
        slices = values.take(8).mapIndexed { i, (label, v) ->
            Slice(label, v, palette[i % palette.size])
        }
        totalText = total
        this.caption = caption
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w * 0.66f).toInt().coerceAtMost(dp(196)))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        // 横向居中：之前按 (0,0) 起画，宽屏上整个环会贴在左边
        val offsetX = (width - size) / 2f
        val offsetY = (height - size) / 2f
        val stroke = dp(20).toFloat()
        val pad = stroke / 2 + dp(2)
        val box = RectF(offsetX + pad, offsetY + pad, offsetX + size - pad, offsetY + size - pad)
        ring.strokeWidth = stroke
        track.strokeWidth = stroke

        canvas.drawArc(box, 0f, 360f, false, track)

        big.textSize = dp(23).toFloat()
        small.textSize = dp(11).toFloat()

        val total = slices.sumOf { it.value }.coerceAtLeast(1)
        val cx = offsetX + size / 2
        val cy = offsetY + size / 2
        if (slices.isEmpty()) {
            drawCenter(canvas, cx, cy)
            return
        }

        var start = -90f
        val gapDeg = if (slices.size > 1) 2.2f else 0f
        for (s in slices) {
            val sweep = 360f * s.value / total
            ring.color = s.color
            val gap = minOf(gapDeg, sweep * 0.3f)
            canvas.drawArc(box, start + gap / 2, sweep - gap, false, ring)
            start += sweep
        }
        drawCenter(canvas, cx, cy)
    }

    private fun drawCenter(canvas: Canvas, cx: Float, cy: Float) {
        canvas.drawText("¥$totalText", cx, cy + dp(4), big)
        canvas.drawText(caption, cx, cy + dp(20), small)
    }

    fun legendColors(): IntArray = palette
}

/**
 * 底部页签通过图标底色、字重和选中状态标记当前位置。
 */
class TabBar(context: Context, private val backdropSource: View) : FrameLayout(context) {

    private val titles = listOf("流水", "待处理", "统计", "我的")
    private data class Item(
        val holder: LinearLayout, val indicator: FrameLayout, val icon: TabIconView, val label: TextView
    )

    private val items = mutableListOf<Item>()
    private val blur = if (Build.VERSION.SDK_INT >= 31) GlassBackdrop(context) else null
    private val transparentGlass = context.glassSurface(27, translucent = true)
    private val solidGlass = context.glassSurface(27, translucent = false)
    private var selected = 0
    var onSelect: (Int) -> Unit = {}

    init {
        background = context.rrect(C.surface, 27)
        clipToOutline = true
        elevation = context.dp(6).toFloat()
        setWillNotDraw(false)

        val rowView = context.row { setPadding(context.dp(6), context.dp(5), context.dp(6), context.dp(5)) }
        titles.forEachIndexed { index, title ->
            val icon = TabIconView(context, index)
            val label = context.tv(title, 11f, C.systemGray, false, Gravity.CENTER)
            val indicator = FrameLayout(context).apply {
                addView(icon, FrameLayout.LayoutParams(context.dp(23), context.dp(23), Gravity.CENTER))
            }

            val holder = context.column {
                gravity = Gravity.CENTER
                minimumHeight = context.dp(52)
                contentDescription = title
                indicator.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                label.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                put(indicator, context.dp(52), context.dp(28))
                space(4)
                put(label, LayoutParams.WRAP_CONTENT)
                pressFeedback()
                setOnClickListener {
                    if (index != selected) {
                        selected = index
                        paint()
                    }
                    onSelect(index)
                }
            }
            rowView.put(holder, 0, LayoutParams.WRAP_CONTENT, 1f)
            items += Item(holder, indicator, icon, label)
        }
        addView(
            rowView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        paint()
    }

    fun select(index: Int) {
        selected = index
        paint()
    }

    private fun paint() {
        items.forEachIndexed { i, item ->
            val on = i == selected
            item.holder.isSelected = on
            item.indicator.setBackground(
                if (on) context.rrect(0xE6E3EDDB.toInt(), 15, 0xA0FFFFFF.toInt()) else null
            )
            item.icon.setTint(if (on) C.brand else C.systemGray)
            item.label.setTextColor(if (on) C.brand else C.systemGray)
            item.label.typeface = Typeface.create(
                "sans-serif", if (on) Typeface.BOLD else Typeface.NORMAL
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        transparentGlass.setBounds(0, 0, w, h)
        solidGlass.setBounds(0, 0, w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val film = if (Build.VERSION.SDK_INT >= 31 && blur?.draw(canvas, backdropSource, this) == true) {
            transparentGlass
        } else {
            solidGlass
        }
        film.draw(canvas)
    }
}

/** 四个极简图标：列表 / 待处理 / 图表 / 人。24dp 内用 2px 线宽画，缩小后依然清楚。 */
class TabIconView(context: Context, private val type: Int) : View(context) {

    private var tint = C.systemGray
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1.6f).coerceAtLeast(2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun setTint(color: Int) {
        tint = color
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val s = minOf(w, h)
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = minOf(width, height).toFloat()
        val u = s / 24f
        stroke.color = tint
        fill.color = tint

        when (type) {
            // 流水：三条横线 + 左侧圆点
            0 -> {
                val ys = floatArrayOf(7f, 12f, 17f)
                for (y in ys) {
                    canvas.drawCircle(5f * u, y * u, 1.6f * u, fill)
                    canvas.drawLine(9f * u, y * u, 19f * u, y * u, stroke)
                }
            }
            // 待处理：时钟轮廓
            1 -> {
                canvas.drawCircle(12f * u, 12f * u, 8f * u, stroke)
                canvas.drawLine(12f * u, 8f * u, 12f * u, 12.5f * u, stroke)
                canvas.drawLine(12f * u, 12.5f * u, 15f * u, 14f * u, stroke)
            }
            // 统计：三根柱子
            2 -> {
                val heights = floatArrayOf(6f, 10f, 7.5f)
                val xs = floatArrayOf(5.5f, 12f, 18.5f)
                for (i in 0..2) {
                    val bottom = 19f
                    val top = bottom - heights[i]
                    canvas.drawLine(xs[i] * u, top * u, xs[i] * u, bottom * u, stroke)
                }
            }
            // 我的：头 + 肩
            else -> {
                canvas.drawCircle(12f * u, 8.5f * u, 3.6f * u, stroke)
                canvas.drawArc(
                    5.5f * u, 13.5f * u, 18.5f * u, 24f * u,
                    200f, 140f, false, stroke
                )
            }
        }
    }

    private fun Context.dp(v: Float): Float = v * resources.displayMetrics.density
}

/**
 * 收支、排序等互斥选项的分段控件。
 */
class SegmentedBar(
    context: Context,
    private val items: List<String>
) : LinearLayout(context) {

    private val labels = mutableListOf<TextView>()
    private var current = 0
    var onSelect: (Int) -> Unit = {}

    init {
        orientation = HORIZONTAL
        setBackground(context.rrect(C.surfaceAlt, 13))
        setPadding(context.dp(3), context.dp(3), context.dp(3), context.dp(3))
        items.forEachIndexed { index, title ->
            val label = context.tv(title, 12f, C.ink3, false, Gravity.CENTER).apply {
                setPadding(0, context.dp(6), 0, context.dp(6))
                pressFeedback()
                setOnClickListener {
                    if (index != current) {
                        current = index
                        paint()
                        onSelect(index)
                    }
                }
            }
            addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            labels += label
        }
        paint()
    }

    fun select(index: Int) {
        if (index == current) return
        current = index
        paint()
    }

    private fun paint() {
        labels.forEachIndexed { i, label ->
            val on = i == current
            label.isSelected = on
            label.setBackground(if (on) context.rrect(C.brand, 10) else null)
            label.setTextColor(if (on) Color.WHITE else C.ink3)
            label.typeface = Typeface.create("sans-serif", if (on) Typeface.BOLD else Typeface.NORMAL)
        }
    }
}

/**
 * 药丸式选择器（周期）。
 *
 * 独立药丸：选中项浅绿底，未选中项白底。
 */
class ChipSelector(
    context: Context,
    items: List<String>,
    private val compact: Boolean = false
) : LinearLayout(context) {

    private val chips = mutableListOf<TextView>()
    var onSelect: (Int) -> Unit = {}
    private var current = 0

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        items.forEachIndexed { index, title ->
            val chip = context.tv(
                title,
                if (compact) 11.5f else 12.5f,
                C.ink3,
                false,
                Gravity.CENTER
            ).apply {
                setPadding(context.dp(6), context.dp(7), context.dp(6), context.dp(7))
                minimumHeight = context.dp(40)
                pressFeedback()
                setOnClickListener {
                    current = index
                    paint()
                    onSelect(index)
                }
            }
            addView(
                chip,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index != items.lastIndex) rightMargin = context.dp(7)
                }
            )
            chips += chip
        }
        paint()
    }

    fun select(index: Int) {
        if (index == current) return
        current = index
        paint()
    }

    private fun paint() {
        chips.forEachIndexed { i, chip ->
            val on = i == current
            chip.isSelected = on
            chip.setBackground(
                context.rrect(
                    if (on) C.brandSoft else C.surface,
                    if (compact) 14 else 16,
                    if (on) C.brand else C.line
                )
            )
            chip.setTextColor(if (on) C.brand else C.ink3)
            chip.typeface = Typeface.create("sans-serif", if (on) Typeface.BOLD else Typeface.NORMAL)
        }
    }
}

/** 底部弹层的顶部抓手。 */
fun Context.sheetGrabber(): View {
    val holder = FrameLayout(this)
    holder.addView(
        View(this).apply { setBackground(rrect(C.line, 3)) },
        FrameLayout.LayoutParams(dp(36), dp(5), Gravity.CENTER).apply { topMargin = dp(2) }
    )
    holder.layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(14)
    )
    return holder
}
