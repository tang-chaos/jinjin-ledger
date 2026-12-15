package org.flowledger.app.ui

import android.app.Activity
import android.os.Build
import org.flowledger.app.capture.LedgerProbe
import org.flowledger.app.capture.CaptureGuard
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.flowledger.app.App
import org.flowledger.app.capture.Channels
import org.flowledger.app.capture.NoticeListener
import org.flowledger.ledger.PeriodRanges
import org.flowledger.ledger.PeriodSummary
import org.flowledger.ledger.Review
import org.flowledger.ledger.ReviewReason
import org.flowledger.ledger.StatPeriod
import org.flowledger.merge.Flow
import org.flowledger.merge.FlowStatus
import org.flowledger.parse.Channel
import org.flowledger.parse.LegKind
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {

    private lateinit var root: LinearLayout
    private lateinit var header: HeaderView
    private lateinit var host: FrameLayout
    private lateinit var tabs: TabBar
    private var pageScroll: ViewGroup? = null
    private var pageBottomPadding = 0
    private var tab = 0
    private var captureStatus: TextView? = null
    private var latestNotification: TextView? = null
    private val captureRetry = Runnable { retryWaitingConnection() }
    private val captureConnectionChanged = {
        updateCaptureStatus()
        retryWaitingConnection()
    }
    private val captureResultChanged: (Boolean) -> Unit = { changed ->
        if (changed) refreshCapturedLedger()
        else latestNotification?.text = lastNotificationText()
    }

    private var statPeriod = StatPeriod.MONTH
    private var statIncome = false
    private var statOffset = 0
    private var customFrom: LocalDate? = null
    private var customTo: LocalDate? = null

    private val zone: ZoneId = ZoneId.systemDefault()
    private val clock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val dayFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildShell())
    }

    override fun onStart() {
        super.onStart()
        LedgerProbe.foreground()
        App.captureConnectionListeners.add(captureConnectionChanged)
        App.captureResultListeners.add(captureResultChanged)
    }

    override fun onResume() {
        super.onResume()
        NoticeListener.checkVisiblePayments()
        CaptureGuard.restore(this)
        refreshHealth?.invoke()
        retryWaitingConnection()
        render()
    }

    override fun onStop() {
        App.captureConnectionListeners.remove(captureConnectionChanged)
        App.captureResultListeners.remove(captureResultChanged)
        root.removeCallbacks(captureRetry)
        super.onStop()
    }

    private fun retryWaitingConnection() {
        root.removeCallbacks(captureRetry)
        if (App.captureConnected || !notificationAccessEnabled()) return
        NoticeListener.reconnectIfNeeded(this)
        root.postDelayed(captureRetry, 5_000L)
    }

    // ——————————————— 骨架 ———————————————

    private fun buildShell(): View {
        root = column { setBackgroundColor(C.paper) }

        header = HeaderView(this).apply {
            onAddClick = { showManualEntry() }
            onDiagnostics = { showDiagnostics() }
        }
        root.put(header, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        val pages = FrameLayout(this)
        host = object : FrameLayout(this) {
            override fun onDescendantInvalidated(child: View, target: View) {
                super.onDescendantInvalidated(child, target)
                if (::tabs.isInitialized) tabs.invalidate()
            }
        }.apply { setBackgroundColor(C.paper) }
        pages.addView(host, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        tabs = TabBar(this, host).apply {
            onSelect = { index ->
                tab = index
                renderBody()
            }
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) updateScrollPadding()
            }
        }
        pages.addView(tabs, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ).apply {
            marginStart = dp(14)
            marginEnd = dp(14)
            bottomMargin = dp(8)
        })
        root.put(pages, ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        applyLedgerInsets(root)
        return root
    }

    private fun render() {
        try {
            val fatal = App.initError
            if (fatal != null) {
                showError(fatal)
                return
            }
            renderHeader()
            tabs.select(tab)
            renderBody()
        } catch (e: Throwable) {
            showError(e)
        }
    }

    // ——————————————— 顶部封皮 ———————————————

    private fun renderHeader() {
        val now = LocalDate.now()
        val summary = runCatching { App.repo.monthlySummary(now.year, now.monthValue) }.getOrNull()
        val expense = summary?.expenseCents ?: 0
        val days = now.dayOfMonth.coerceAtLeast(1)
        header.setSummary("${now.monthValue} 月", summary?.netCents ?: 0, summary?.incomeCents ?: 0,
            expense, expense / days)
    }

    /** 长按封面 600ms：把各块的实际高度打出来，用来定位「谁把屏幕吃光了」。 */
    private fun showDiagnostics() {
        val legCount = runCatching { App.repo.legCount() }.getOrDefault(-1)
        val flowCount = runCatching { App.repo.flows().size }.getOrDefault(-1)
        val text = buildString {
            appendLine("root   ${root.width} x ${root.height}")
            appendLine("header ${header.width} x ${header.height}")
            appendLine("host   ${host.width} x ${host.height}")
            appendLine("tabs   ${tabs.width} x ${tabs.height}")
            appendLine()
            appendLine("凭证 $legCount · 流水 $flowCount")
            appendLine("通知监听 ${if (notificationAccessEnabled()) "已开启" else "未开启"}")
            appendLine("版本 " + runCatching {
                val info = packageManager.getPackageInfo(packageName, 0)
                "${info.versionName} (${info.longVersionCode})"
            }.getOrDefault("未知"))
            if (host.height <= 0) appendLine("内容区高度为 0")
        }
        Dialogs.show(this, title = "布局诊断", message = text, actions = listOf(Dialogs.Action("知道了", primary = true)))
    }

    private fun renderBody() {
        header.selectTab(tab)
        captureStatus = null
        latestNotification = null
        pageScroll = null
        host.removeAllViews()
        val view = when (tab) {
            0 -> flowsScreen()
            1 -> pendingScreen()
            2 -> statsScreen()
            else -> mineScreen()
        }
        host.addView(view)
        tabs.invalidate()
    }

    private fun showThroughTabs(scroll: ViewGroup) {
        pageScroll = scroll
        pageBottomPadding = scroll.paddingBottom
        scroll.clipToPadding = false
        updateScrollPadding()
    }

    private fun updateScrollPadding() {
        val scroll = pageScroll ?: return
        val reserved = tabs.height + (tabs.layoutParams as FrameLayout.LayoutParams).bottomMargin
        scroll.setPadding(scroll.paddingLeft, scroll.paddingTop, scroll.paddingRight, pageBottomPadding + reserved)
    }

    private fun refreshCapturedLedger() {
        val previous = pageScroll
        val first = (previous as? ListView)?.firstVisiblePosition ?: 0
        val top = (previous as? ListView)?.getChildAt(0)?.top ?: 0
        val y = previous?.scrollY ?: 0
        render()
        val current = pageScroll
        if (first > 0 && current is ListView) {
            current.setSelectionFromTop(first, top - current.paddingTop)
        }
        if (y > 0 && current is ScrollView) current.post { current.scrollTo(0, y) }
    }

    private fun flowsScreen(): View {
        val wrap = column { }
        if (!notificationAccessEnabled()) {
            wrap.put(banner("开启通知权限，记账全自动", "去设置") {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            })
        }
        if (runCatching { App.repo.hasDemoData() }.getOrDefault(false)) {
            wrap.put(demoStrip())
        }

        val flows = runCatching { App.repo.flowsBetween(startOfMonth(), endOfMonth()) }
            .getOrDefault(emptyList())

        if (flows.isEmpty()) {
            wrap.put(
                emptyBlock(
                    "这个月还没有记到任何一笔",
                    "开启通知使用权后自动记账，或点右上角手动补",
                    "去设置"
                ) { startActivity(Intent(this, SetupActivity::class.java)) },
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        } else {
            wrap.put(timeline(flows), ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        return wrap
    }

    private fun banner(title: String, action: String, onClick: () -> Unit): View {
        val holder = column { setPadding(dp(16), dp(10), dp(16), dp(2)) }
        val bar = row {
            setBackground(rrect(C.brandSoft, 16))
            setPadding(dp(14), dp(11), dp(14), dp(11))
            minimumHeight = dp(48)
            pressFeedback(0x1A14584F)
            setOnClickListener { onClick() }
        }
        bar.put(tv(title, 12.5f, C.brand, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        bar.put(tv("$action ›", 12f, C.brand))
        holder.put(bar)
        return holder
    }

    /**
     * 示例数据提示。
     *
     * 这里**不提供清除按钮**：之前是一枚整行宽的「清除」药丸，紧贴列表顶部，
     * 极容易被误触，一点就把示例数据删了而且不会再自动生成。清除入口统一收到「我的 → 数据」。
     */
    private fun demoStrip(): View =
        column { setPadding(dp(18), dp(10), dp(18), 0) }.apply {
            put(tv("账本含示例数据 · 可在「我的 → 数据」清除", 11f, C.ink3))
        }

    // ——————————————— 流水时间轴 ———————————————

    private sealed class Cell {
        data class Day(val date: LocalDate, val expense: Long, val income: Long) : Cell()
        data class Entry(val flow: Flow, val category: String) : Cell()
    }

    private fun timeline(flows: List<Flow>): View {
        val sorted = flows.sortedByDescending { it.occurredAt }
        val daily = HashMap<LocalDate, Pair<Long, Long>>()
        for (f in sorted) {
            val d = f.occurredAt.atZone(zone).toLocalDate()
            val cur = daily[d] ?: (0L to 0L)
            if (!f.countedInStats) {
                daily[d] = cur
                continue
            }
            daily[d] = when (f.kind) {
                LegKind.EXPENSE, LegKind.FEE -> (cur.first + f.amountCents) to cur.second
                LegKind.REFUND -> (cur.first - f.amountCents) to cur.second
                LegKind.INCOME -> cur.first to (cur.second + f.amountCents)
                else -> cur
            }
        }

        val cells = mutableListOf<Cell>()
        var lastDay: LocalDate? = null
        for (f in sorted) {
            val d = f.occurredAt.atZone(zone).toLocalDate()
            if (d != lastDay) {
                val (e, i) = daily[d] ?: (0L to 0L)
                cells += Cell.Day(d, e, i)
                lastDay = d
            }
            cells += Cell.Entry(f, runCatching { App.repo.categoryOf(f) }.getOrDefault(""))
        }

        val list = ListView(this)
        list.divider = null
        list.setPadding(0, dp(4), 0, dp(10))
        showThroughTabs(list)
        list.adapter = TimelineAdapter(cells)
        return list
    }

    private inner class TimelineAdapter(private val cells: List<Cell>) : BaseAdapter() {

        override fun getCount(): Int = cells.size
        override fun getItem(position: Int): Any = cells[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int = if (cells[position] is Cell.Day) 0 else 1

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
            when (val cell = cells[position]) {
                is Cell.Day -> dayView(cell)
                is Cell.Entry -> entryView(cell.flow, cell.category)
            }

        private fun dayView(cell: Cell.Day): View {
            val r = row { setPadding(dp(18), dp(13), dp(18), dp(8)) }
            r.put(tv(cell.date.format(dayFmt), 13f, C.ink, true))
            r.hspace(6)
            r.put(tv(weekdayOf(cell.date), 11f, C.ink3), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val parts = mutableListOf<String>()
            if (cell.expense != 0L) parts += "支出 ${money(cell.expense)}"
            if (cell.income != 0L) parts += "收入 ${money(cell.income)}"
            if (parts.isNotEmpty()) {
                r.put(moneyTv(parts.joinToString("   "), 10f, C.ink3, false, Gravity.END))
            }
            return r
        }

        private fun entryView(flow: Flow, category: String): View {
            val holder = column { setPadding(dp(16), 0, dp(16), dp(5)) }
            val r = row {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setBackground(rrect(C.surface, 16, C.line))
            }

            r.put(categoryBadge(category), dp(40), dp(40))
            r.hspace(10)

            val mid = column { }
            mid.put(tv(flow.displayTitle(), 14f, C.ink, true))
            mid.space(3)
            mid.put(tv(metaOf(flow, category), 11f, C.ink3))
            r.put(mid, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            r.hspace(8)

            val right = column { gravity = Gravity.END }
            right.put(moneyTv(flow.displayAmount(), 15f, amountColor(flow), true, Gravity.END),
                ViewGroup.LayoutParams.WRAP_CONTENT)
            if (flow.status == FlowStatus.PENDING) {
                right.space(3)
                right.put(tv("待确认", 11f, C.gold, true, Gravity.END), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            r.put(right, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

            r.pressFeedback()
            r.setOnClickListener { showFlowDetail(flow, category) }
            holder.put(r)
            return holder
        }
    }

    private fun metaOf(flow: Flow, category: String): String {
        val time = flow.occurredAt.atZone(zone).format(clock)
        val ch = flow.channels.joinToString("·") { channelName(it) }
        val extra = if (flow.legs.size > 1) " · ${flow.legs.size} 条凭证" else ""
        val cat = if (category.isNotEmpty()) " · $category" else ""
        return "$time  $ch$extra$cat"
    }

    private fun amountColor(flow: Flow): Int = when {
        flow.status == FlowStatus.PENDING -> C.ink3
        flow.kind == LegKind.INCOME || flow.kind == LegKind.REFUND -> C.brand
        flow.kind == LegKind.TRANSFER -> C.ink3
        else -> C.ink
    }

    // ——————————————— 待确认 ———————————————

    private fun pendingScreen(): View {
        val queue = runCatching { App.repo.reviewQueue() }.getOrDefault(emptyList())
        if (queue.isEmpty()) {
            return emptyBlock("暂时没有待处理记录", "需要核实的流水会集中显示在这里", "查看流水") {
                tab = 0
                tabs.select(tab)
                renderBody()
            }
        }

        val wrap = column { setPadding(0, dp(4), 0, 0) }
        wrap.putCard(
            column {
                setBackground(rrect(C.goldSoft, 20))
                setPadding(dp(16), dp(15), dp(16), dp(15))
                put(tv("${queue.size} 笔需要处理", 17f, C.gold, true))
                space(6)
                put(tv("点开记录，补充商户或确认收支", 13f, C.ink2))
            },
            bottomDp = 0, sideDp = 16
        )

        val list = ListView(this)
        list.divider = null
        list.setPadding(0, dp(12), 0, dp(10))
        showThroughTabs(list)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = queue.size
            override fun getItem(position: Int) = queue[position]
            override fun getItemId(position: Int) = queue[position].first.id

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val pair = queue[position]
                val flow = pair.first
                val reasons = pair.second
                val category = runCatching { App.repo.categoryOf(flow) }.getOrDefault("")
                val r = row {
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    setBackground(rrect(C.surface, 16, C.line))
                }
                r.put(categoryBadge(category), dp(40), dp(40))
                r.hspace(10)

                val mid = column { }
                mid.put(tv(flow.displayTitle(), 14f, C.ink, true))
                mid.space(3)
                mid.put(
                    moneyTv(
                        "${flow.occurredAt.atZone(zone).format(clock)}  " +
                            flow.channels.joinToString("·") { channelName(it) } +
                            if (category.isNotEmpty()) "  $category" else "",
                        11f, C.ink3, false, Gravity.START
                    )
                )
                r.put(mid, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

                mid.space(4)
                mid.put(tv(reasons.joinToString(" · ") { Review.label(it) }, 11f, C.gold, true).apply {
                    background = rrect(C.goldSoft, 8)
                    setPadding(dp(6), dp(3), dp(6), dp(3))
                }, ViewGroup.LayoutParams.WRAP_CONTENT)
                r.hspace(8)
                r.put(moneyTv(flow.displayAmount(), 15f, C.ink, true))

                r.pressFeedback()
                r.setOnClickListener { showFlowDetail(flow, category) }
                return column { setPadding(dp(16), 0, dp(16), dp(6)) }.apply {
                    put(r)
                }
            }
        }
        wrap.put(list, ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        return wrap
    }

    private fun statsScreen(): View {
        val (fromDate, toDate) = statRange()
        val from = fromDate.atStartOfDay(zone).toInstant()
        val to = toDate.atTime(23, 59, 59).atZone(zone).toInstant()

        val summary = runCatching { App.repo.summary(from, to) }.getOrNull()
        val (prevFrom, prevTo) = previousRange(fromDate, toDate)
        val prev = runCatching {
            App.repo.summary(
                prevFrom.atStartOfDay(zone).toInstant(),
                prevTo.atTime(23, 59, 59).atZone(zone).toInstant()
            )
        }.getOrNull()

        val cats = runCatching { App.repo.categoryRank(from, to, statIncome) }.getOrDefault(emptyList())
        val series = runCatching { App.repo.dailySeries(from, to, statIncome) }.getOrDefault(emptyList())
        val merchants = runCatching { App.repo.merchantRank(from, to, statIncome) }.getOrDefault(emptyList())
        val count = runCatching { App.repo.countInRange(from, to, statIncome) }.getOrDefault(0)
        val total = cats.sumOf { it.amountCents }

        val root = column { }

        val head = row {
            setPadding(dp(16), dp(4), dp(16), dp(10))
            gravity = Gravity.CENTER_VERTICAL
        }
        head.put(
            ChipSelector(this, listOf("按周", "按月", "按年", "自定义时间")).apply {
                select(statPeriod.ordinal)
                onSelect = { index ->
                    if (StatPeriod.values()[index] == StatPeriod.CUSTOM) {
                        openCustomSheet()
                    } else {
                        statPeriod = StatPeriod.values()[index]
                        statOffset = 0
                        renderBody()
                    }
                }
            },
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        root.put(head)

        val scroll = ScrollView(this).also(::showThroughTabs)
        val box = column { setPadding(dp(16), 0, dp(16), dp(28)) }

        val word = if (statIncome) "收入" else "支出"
        box.putCard(
            card {
                val periodBar = row { }
                periodBar.put(arrow("‹", statOffset > -MAX_OFFSET) { statOffset -= 1; renderBody() }, dp(44), dp(44))
                periodBar.hspace(6)
                periodBar.put(
                    tv(rangeLabel(statPeriod, fromDate, toDate) + " ▾", 14f, C.ink, true, Gravity.CENTER).apply {
                        minimumHeight = dp(44)
                        setPadding(dp(4), dp(4), dp(4), dp(4))
                        pressFeedback(0x0F171B1E)
                        setOnClickListener { openJumpSheet() }
                    },
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
                periodBar.hspace(6)
                periodBar.put(arrow("›", statOffset < 0) { statOffset += 1; renderBody() }, dp(44), dp(44))
                put(periodBar)

                if (statOffset != 0) {
                    space(4)
                    put(
                        tv("回到当期", 10.5f, C.brand).apply {
                            setPadding(0, dp(2), 0, 0)
                            setOnClickListener { statOffset = 0; renderBody() }
                        }
                    )
                }

                space(13)
                val modeBar = row { }
                modeBar.put(tv("总$word", 13f, C.brand, true), 0, weight = 1f)
                modeBar.put(SegmentedBar(this@MainActivity, listOf("支出", "收入")).apply {
                    select(if (statIncome) 1 else 0)
                    onSelect = { index -> statIncome = index == 1; renderBody() }
                }, dp(116))
                put(modeBar)
                space(3)
                put(
                    moneyTv(
                        "¥" + money(if (statIncome) summary?.incomeCents ?: 0 else summary?.expenseCents ?: 0),
                        34f, C.ink, true, Gravity.START
                    )
                )
                space(12)
                rule()
                space(10)

                val curTotal = if (statIncome) summary?.incomeCents ?: 0 else summary?.expenseCents ?: 0
                val prevTotal = if (statIncome) prev?.incomeCents ?: 0 else prev?.expenseCents ?: 0
                val curNet = (summary?.incomeCents ?: 0) - (summary?.expenseCents ?: 0)
                val prevNet = (prev?.incomeCents ?: 0) - (prev?.expenseCents ?: 0)
                put(
                    moneyTv(
                        "$word $count 笔 · 较${periodWord()}${deltaText(curTotal, prevTotal)}",
                        12f, C.ink3, false, Gravity.START
                    )
                )
                space(4)
                put(
                    moneyTv(
                        "结余 ¥${money(curNet)}，较${periodWord()}${deltaText(curNet, prevNet)}",
                        12f, C.ink3, false, Gravity.START
                    )
                )
                if ((summary?.transferCents ?: 0) > 0) {
                    space(4)
                    put(
                        moneyTv(
                            "内部转账 ¥${money(summary?.transferCents ?: 0)}（不计收支）",
                            12f, C.ink3, false, Gravity.START
                        )
                    )
                }
            }
        )

        // ——— 构成 ———
        box.putCard(
            card {
                put(tv(if (statIncome) "收入构成" else "支出构成", 16f, C.ink, true))
                if (cats.isEmpty()) {
                    space(14)
                    put(tv("这段时间没有记录", 12f, C.ink3, false, Gravity.CENTER))
                    space(6)
                } else {
                    val slices = cats.take(6).map { it.category to it.amountCents }
                    val rest = cats.drop(6).sumOf { it.amountCents }
                    val visible = if (rest > 0) slices + ("其他 ${cats.size - 6} 项" to rest) else slices
                    val donut = DonutChartView(this@MainActivity)
                    donut.setData(visible, money(total), if (statIncome) "总收入" else "总支出")
                    put(donut)
                    space(4)
                    visible.forEachIndexed { index, (name, amount) ->
                        put(legendRow(donut.legendColors()[index], name, amount, total))
                    }
                }
            }
        )

        // ——— 趋势 ———
        box.putCard(
            card {
                put(tv("趋势", 13f, C.ink, true))
                space(10)
                val chart = LineChartView(this@MainActivity)
                if (series.isEmpty()) {
                    chart.setSeries(emptyList(), emptyList())
                } else if (series.size > 62) {
                    val monthly = series.groupBy { java.time.YearMonth.from(it.first) }
                        .toSortedMap()
                        .map { (ym, list) -> "%d月".format(ym.monthValue) to list.sumOf { it.second } }
                    chart.setSeries(monthly.map { it.second }, monthly.map { it.first })
                } else {
                    chart.setSeries(
                        series.map { it.second },
                        series.map { "%d/%d".format(it.first.monthValue, it.first.dayOfMonth) }
                    )
                }
                put(chart)
            }
        )

        // ——— 日历：按月显示日历格，按年显示 12 个月份格 ———
        box.putCard(
            card {
                val line = row { }
                line.put(tv("日历", 13f, C.ink, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                line.put(
                    tv(
                        if (statPeriod == StatPeriod.YEAR) "%d年".format(fromDate.year)
                        else "%d年%d月".format(toDate.year, toDate.monthValue),
                        11f, C.ink3
                    )
                )
                put(line)
                space(10)
                val calendar = CalendarHeatView(this@MainActivity)
                if (statPeriod == StatPeriod.YEAR) {
                    val y = fromDate.year
                    val monthly = HashMap<Int, Long>()
                    for ((day, value) in series) monthly.merge(day.monthValue, value, Long::plus)
                    calendar.setYear(y, monthly)
                    calendar.onMonthClick = { m -> showMonthDetail(y, m) }
                } else {
                    val month = java.time.YearMonth.from(toDate)
                    val daily = series.filter { java.time.YearMonth.from(it.first) == month }
                        .associate { it.first to it.second }
                    calendar.setMonth(month, daily)
                    calendar.onDayClick = { d -> showDayDetail(d) }
                }
                put(calendar)
            }
        )

        // ——— Top5 ———
        if (merchants.isNotEmpty()) {
            box.putCard(
                card {
                    val line = row { }
                    line.put(tv("商户 Top5", 13f, C.ink, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    line.put(tv(if (statIncome) "按来源" else "按花费", 10f, C.ink3))
                    put(line)
                    space(10)
                    val max = merchants.first().amountCents.coerceAtLeast(1)
                    merchants.forEachIndexed { index, slice ->
                        val r = row { setPadding(0, dp(7), 0, dp(7)) }
                        r.put(
                            tv((index + 1).toString(), 11f, if (index == 0) C.brand else C.ink3, index == 0, Gravity.CENTER),
                            dp(16), ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                        r.hspace(8)
                        val mid = column { }
                        mid.put(tv(slice.category, 12f, C.ink, true))
                        topBar(mid, slice.amountCents, max, index)
                        r.put(mid, 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        r.hspace(12)
                        r.put(moneyTv("¥" + money(slice.amountCents), 12f, C.ink2, false, Gravity.END))
                        put(r)
                    }
                }
            )
        }

        scroll.addView(box)
        root.put(scroll, ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        return root
    }

    /** 翻页箭头：做成圆形按钮，有底色、有按压反馈，一眼看得出可以点。 */
    private fun arrow(glyph: String, enabled: Boolean, onClick: () -> Unit): View {
        val t = tv(glyph, 19f, if (enabled) C.brand else C.ink3, true, Gravity.CENTER).apply {
            setBackground(rrect(if (enabled) C.brandSoft else 0x00000000, 15))
            alpha = if (enabled) 1f else 0.35f
        }
        if (enabled) {
            t.pressFeedback(0x2214584F)
            t.setOnClickListener { onClick() }
        }
        return t
    }

    private fun periodWord(): String = when (statPeriod) {
        StatPeriod.WEEK -> "上周"
        StatPeriod.MONTH -> "上月"
        StatPeriod.YEAR -> "去年"
        StatPeriod.CUSTOM -> "上期"
    }

    private fun deltaText(current: Long, previous: Long): String {
        val diff = current - previous
        return when {
            diff == 0L -> "持平"
            diff > 0 -> "增加 ¥" + money(diff)
            else -> "减少 ¥" + money(-diff)
        }
    }

    private fun previousRange(from: LocalDate, to: LocalDate): Pair<LocalDate, LocalDate> =
        PeriodRanges.previous(statPeriod, from, to)

    /** 点区间标签 → 滚轮直接跳到目标周/月/年；自定义口径则回到区间选择器。 */
    private fun openJumpSheet() {
        if (statPeriod == StatPeriod.CUSTOM) {
            openCustomSheet()
            return
        }
        val (fromDate, _) = statRange()
        val now = LocalDate.now()
        PeriodJumpSheet(this, statPeriod, now, fromDate) { target ->
            statOffset = PeriodRanges.offsetFor(statPeriod, now, target).coerceIn(-MAX_OFFSET, 0)
            renderBody()
        }.show()
    }

    private fun openCustomSheet() {
        CustomRangeSheet(
            this,
            customFrom ?: LocalDate.now().withDayOfMonth(1),
            customTo ?: LocalDate.now(),
            onApply = { start, end ->
                customFrom = start
                customTo = end
                statPeriod = StatPeriod.CUSTOM
                statOffset = 0
            },
            onDismiss = { renderBody() }
        ).show()
    }

    private fun showDayDetail(date: LocalDate) {
        showRangeDetail(
            "%d月%d日".format(date.monthValue, date.dayOfMonth),
            date.atStartOfDay(zone).toInstant(),
            date.atTime(23, 59, 59).atZone(zone).toInstant()
        )
    }

    private fun showMonthDetail(year: Int, month: Int) {
        val ym = java.time.YearMonth.of(year, month)
        showRangeDetail(
            "%d年%d月".format(year, month),
            ym.atDay(1).atStartOfDay(zone).toInstant(),
            ym.atEndOfMonth().atTime(23, 59, 59).atZone(zone).toInstant()
        )
    }

    /** 某一段时间的全部收支明细（不含内部划转——它不是收支）。 */
    private fun showRangeDetail(title: String, from: Instant, to: Instant) {
        val flows = runCatching { App.repo.flowsBetween(from, to) }
            .getOrDefault(emptyList())
            .filter { it.kind != LegKind.TRANSFER }
            .sortedBy { it.occurredAt }

        var income = 0L
        var expense = 0L
        for (f in flows) {
            when (f.kind) {
                LegKind.INCOME -> income += f.amountCents
                LegKind.EXPENSE, LegKind.FEE -> expense += f.amountCents
                LegKind.REFUND -> expense -= f.amountCents
                else -> Unit
            }
        }

        FlowsSheet(
            this, title, flows, income, expense,
            categoryOf = { runCatching { App.repo.categoryOf(it) }.getOrDefault("") },
            onFlowClick = ::showFlowDetail
        ).show()
    }

    private fun legendRow(color: Int, name: String, amount: Long, total: Long): View {
        val pct = if (total <= 0) 0.0 else amount * 100.0 / total
        val pctText = if (pct < 1 && amount > 0) "<1%" else "%.0f%%".format(pct)
        val r = row { setPadding(0, dp(7), 0, dp(7)) }
        r.put(View(this).apply { setBackground(rrect(color, 4)) }, dp(9), dp(9))
        r.hspace(6)
        r.put(categoryArt(name), dp(28), dp(28))
        r.hspace(7)
        r.put(tv(name, 12f, C.ink), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        r.put(moneyTv(pctText, 11f, C.ink3, false, Gravity.END))
        r.hspace(10)
        r.put(moneyTv("¥" + money(amount), 12f, C.ink2, false, Gravity.END))
        return r
    }

    /** Top5 里的细进度条：用权重分宽度，比例一定准。 */
    private fun topBar(parent: LinearLayout, value: Long, max: Long, index: Int) {
        parent.space(6)
        val bar = row { }
        val ratio = (value.toFloat() / max).coerceIn(0.02f, 1f)
        val tint = TOP_TINTS[index % TOP_TINTS.size]
        bar.put(View(this).apply { setBackground(rrect(tint, 3)) }, 0, dp(5), ratio * 100)
        bar.put(View(this).apply { setBackground(rrect(C.line, 3)) }, 0, dp(5), (1f - ratio) * 100)
        parent.put(bar)
    }

    private fun rangeLabel(period: StatPeriod, from: LocalDate, to: LocalDate): String = when (period) {
        StatPeriod.MONTH -> "%d年%d月".format(from.year, from.monthValue)
        StatPeriod.YEAR -> "%d年".format(from.year)
        StatPeriod.WEEK, StatPeriod.CUSTOM -> {
            if (from.year == to.year) {
                "%02d-%02d 至 %02d-%02d".format(from.monthValue, from.dayOfMonth, to.monthValue, to.dayOfMonth)
            } else {
                "%d-%02d-%02d 至 %d-%02d-%02d".format(
                    from.year, from.monthValue, from.dayOfMonth,
                    to.year, to.monthValue, to.dayOfMonth
                )
            }
        }
    }

    private fun rangeLabelLegacy(from: LocalDate, to: LocalDate): String {
        val sameYear = from.year == to.year
        return if (sameYear) {
            "%02d-%02d 至 %02d-%02d".format(from.monthValue, from.dayOfMonth, to.monthValue, to.dayOfMonth)
        } else {
            "%d-%02d-%02d 至 %d-%02d-%02d".format(
                from.year, from.monthValue, from.dayOfMonth,
                to.year, to.monthValue, to.dayOfMonth
            )
        }
    }

    private fun statRange(): Pair<LocalDate, LocalDate> =
        PeriodRanges.range(statPeriod, statOffset, LocalDate.now(), customFrom, customTo)

    private fun kvLine(label: String, value: String): View = row { setPadding(0, dp(4), 0, dp(4)) }.apply {
        put(tv(label, 12f, C.ink2), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        put(moneyTv(value, 12f, C.ink, true, Gravity.END))
    }

    // ——————————————— 我的 ———————————————

    private fun mineScreen(): View {
        val scroll = ScrollView(this).also(::showThroughTabs)
        val box = column { setPadding(dp(16), 0, dp(16), dp(28)) }

        val legCount = runCatching { App.repo.legCount() }.getOrDefault(0)
        val flows = runCatching { App.repo.flows() }.getOrDefault(emptyList())
        val flowCount = flows.size
        val pending = flows.count { Review.needsAttention(it) }

        box.putCard(profileCard(flows))
        box.put(sectionHeader("采集状态"))
        box.putCard(
            groupedCard {
                val state = tv("", 12f, C.ink2, true, Gravity.CENTER).apply {
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    compoundDrawablePadding = dp(6)
                }
                captureStatus = state
                updateCaptureStatus()
                put(infoRow("通知监听", state).apply {
                    pressFeedback()
                    setOnClickListener { repairListener() }
                })
                inset()
                val recent = tv(lastNotificationText(), 13f, C.ink2, false, Gravity.END).apply {
                    maxWidth = dp(205)
                }
                latestNotification = recent
                put(infoRow("最近通知", recent))
                inset()
                put(infoRow("凭证 → 流水", "$legCount 条 → $flowCount 笔"))
                inset()
                put(navRow("待处理", "$pending 笔") {
                    tab = 1
                    tabs.select(tab)
                    renderBody()
                })
                inset()
                put(navRow("自动记账健康中心", "检测与测试") { showHealth() })
                inset()
                put(navRow("后台守护", if (CaptureGuard.enabled(this@MainActivity)) "已开启" else "未开启") {
                    val active = CaptureGuard.enabled(this@MainActivity)
                    Dialogs.show(this@MainActivity, title = "后台守护",
                        message = "开启后独立进程显示常驻通知，检查监听并自动重连。系统会安排定期巡检，重启后尝试恢复。可能增加耗电，系统仍可延迟或停止服务。关闭守护后，已授权的通知监听仍会工作。",
                        actions = listOf(Dialogs.Action("取消"), Dialogs.Action(if (active) "关闭守护" else "开启守护", primary = true) {
                            if (active) {
                                CaptureGuard.setEnabled(this@MainActivity, false)
                                render()
                            } else enableGuard()
                        }))
                })
                inset()
                put(navRow("监听诊断", "连接与电池") {
                    Dialogs.show(this@MainActivity, title = "监听诊断",
                        message = CaptureGuard.diagnostics(this@MainActivity),
                        actions = listOf(Dialogs.Action("关闭"), Dialogs.Action("应用设置", primary = true) {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
                        }))
                })
            }
        )

        box.put(sectionHeader("权限"))
        box.putCard(
            groupedCard {
                put(navRow("通知使用权", if (notificationAccessEnabled()) "已开启" else "未开启") {
                    openListenerSettings()
                })
                inset()
                put(navRow("无障碍", "补商户名") {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                })
                inset()
                put(navRow("设置向导", "") {
                    startActivity(Intent(this@MainActivity, SetupActivity::class.java))
                })
            }
        )

        box.put(sectionHeader("数据"))
        box.putCard(
            groupedCard {
                put(navRow("导出 CSV", "") { exportCsv() })
                inset()
                if (runCatching { App.repo.hasDemoData() }.getOrDefault(false)) {
                    put(navRow("清除示例数据", "") { confirmClearDemo() })
                } else {
                    put(navRow("生成示例数据", "") { confirmGenerateDemo() })
                }
                inset()
                put(navRow("清空全部数据", "", destructive = true) { confirmWipe() })
            }
        )

        scroll.addView(box)
        return scroll
    }

    private fun profileCard(flows: List<Flow>): View {
        val today = LocalDate.now(zone)
        val counts = flows.asSequence()
            .filter { it.kind != LegKind.TRANSFER }
            .groupingBy { it.occurredAt.atZone(zone).toLocalDate() }.eachCount()
        return column {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFFEBC9.toInt(), 0xFFFFF7E8.toInt(), 0xFFE5EEDF.toInt())
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), 0xFFFDFBF5.toInt())
            }
            setPadding(dp(14), dp(10), dp(14), dp(12))
            put(row {
                put(column {
                    put(tv("我是斤斤", 24f, C.brandDeep, true))
                    space(6)
                    put(tv("共记录 ${flows.size} 笔", 12f, C.brandDeep, true).apply {
                        setPadding(dp(9), dp(5), dp(9), dp(5))
                        background = rrect(0xC9FFFFFF.toInt(), 12)
                    }, ViewGroup.LayoutParams.WRAP_CONTENT)
                }, 0, weight = 1f)
                hspace(8)
                put(mascot(), dp(108), dp(98))
            })
            space(8)
            put(column {
                background = rrect(0xCFFFFFFF.toInt(), 18)
                setPadding(dp(9), dp(10), dp(9), dp(5))
                put(tv("最近 7 天", 13f, C.ink2, true).apply { setPadding(dp(5), 0, 0, 0) })
                space(4)
                put(row {
                    for (offset in 6L downTo 0L) {
                        val date = today.minusDays(offset)
                        val count = counts[date] ?: 0
                        val current = date == today
                        val tile = column {
                            gravity = Gravity.CENTER
                            minimumHeight = dp(56)
                            contentDescription = "${date.monthValue}月${date.dayOfMonth}日，$count 笔"
                            put(tv(if (current) "今" else date.dayOfMonth.toString(), 12f, C.ink2, current,
                                Gravity.CENTER).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                            space(4)
                            put(tv(count.toString(), 12f,
                                if (count > 0) C.brandDeep else C.ink3, count > 0, Gravity.CENTER).apply {
                                background = rrect(if (count > 0) C.brandSoft else C.paper, 9,
                                    if (current) C.brand else null)
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }, dp(27), dp(22))
                            pressFeedback()
                            setOnClickListener { showDayDetail(date) }
                        }
                        put(tile, 0, weight = 1f)
                    }
                })
            })
        }
    }

    private var refreshHealth: (() -> Unit)? = null

    private fun showHealth() {
        val summary = tv("", 15f, C.brand, true).apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rrect(C.brandSoft, 14)
        }
        val checks = tv("", 14f, C.ink2).apply { setLineSpacing(dp(5).toFloat(), 1f) }
        val probe = tv("", 13f, C.ink2)
        val guide = DeviceGuide.forDevice(Build.BRAND, Build.MANUFACTURER)
        val prefs = getSharedPreferences("device_guide", MODE_PRIVATE)
        val key = Build.FINGERPRINT
        val refresh: () -> Unit = {
            val granted = notificationAccessEnabled()
            val connected = granted && App.captureConnected
            val restricted = Build.VERSION.SDK_INT >= 28 &&
                getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted
            val exempt = getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
            val guard = when {
                !CaptureGuard.enabled(this) -> "未开启（可选）"
                !granted -> "缺少通知使用权"
                !CaptureGuard.canNotify(this) -> "通知被禁用"
                CaptureGuard.running -> "运行中"
                else -> "未运行"
            }
            summary.text = when {
                !granted -> "请先开启通知使用权"
                !connected -> "等待连接 · 正在申请重连"
                restricted -> "已连接 · 后台受限"
                else -> "通知监听已连接"
            }
            summary.setTextColor(if (connected && !restricted) C.brand else C.accent)
            checks.text = listOf(
                "通知使用权　" + if (granted) "已授权" else "未授权",
                "应用通知　　" + if (getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()) "允许" else "未允许",
                "后台守护　　$guard",
                "后台限制　　" + when { Build.VERSION.SDK_INT < 28 -> "需手动检查"; restricted -> "受限"; else -> "系统未报告限制" },
                "电池优化　　" + if (exempt) "已豁免" else "未豁免",
                "厂商设置　　" + if (prefs.getBoolean(key, false)) "已手动核对" else "待手动核对"
            ).joinToString("\n")
            probe.text = listOf(LedgerProbe.status, LedgerProbe.exitStatus).filter { it.isNotBlank() }.joinToString("\n\n")
        }
        fun settings(intent: Intent) {
            runCatching { startActivity(intent) }.onFailure {
                runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    .onFailure { toast("请手动打开系统设置") }
            }
        }
        val box = column {
            put(summary)
            space(12)
            put(checks)
            space(8)
            put(navRow("设备设置指南", guide.first) {
                val done = prefs.getBoolean(key, false)
                Dialogs.show(this@MainActivity, title = guide.first + " 设置指南",
                    message = "${Build.BRAND} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n\n" +
                        guide.second + "\n\n菜单名称因系统版本而异，可在系统设置中搜索关键词。手动标记仅供核对，不会更改权限。",
                    actions = listOf(Dialogs.Action("系统设置") { settings(Intent(Settings.ACTION_SETTINGS)) },
                        Dialogs.Action(if (done) "撤销核对" else "已核对", primary = true) {
                            prefs.edit().putBoolean(key, !done).apply()
                            refresh()
                        }))
            })
            put(navRow("修复通知监听", "检查连接") { repairListener() })
            put(navRow("通知使用权", "系统设置") { openListenerSettings() })
            put(navRow("应用通知", "系统设置") { settings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) })
            put(navRow("电池与后台", "应用详情") { settings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))) })
            space(6)
            put(tv("模拟记账会发出两条测试通知，仅写入临时账本。结果只反映本次测试。", 13f, C.ink3))
            space(8)
            put(navRow("划掉后台测试", "延时验证") { LedgerProbe.armExit() })
            put(probe)
        }
        refresh()
        val dialog = Dialogs.show(this, title = "自动记账健康中心", content = box,
            actions = listOf(Dialogs.Action("一键检测", dismiss = false) {
                CaptureGuard.restore(this)
                retryWaitingConnection()
                refresh()
                summary.text = summary.text.toString() + " · 已检测"
                (box.parent as? ScrollView)?.scrollTo(0, 0)
                box.postDelayed({ if (refreshHealth === refresh) refresh() }, 1500)
            }, Dialogs.Action("模拟记账测试", primary = true, dismiss = false) {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 711)
                else LedgerProbe.start()
                probe.post { probe.requestRectangleOnScreen(android.graphics.Rect(0, 0, probe.width, probe.height)) }
            }))
        refreshHealth = refresh
        App.captureConnectionListeners.add(refresh)
        val updateProbe: () -> Unit = {
            refresh()
            probe.post { probe.requestRectangleOnScreen(android.graphics.Rect(0, 0, probe.width, probe.height)) }
        }
        LedgerProbe.observers.add(updateProbe)
        dialog.setOnDismissListener {
            App.captureConnectionListeners.remove(refresh)
            LedgerProbe.observers.remove(updateProbe)
            refreshHealth = null
        }
    }

    private fun enableGuard() {
        if (!notificationAccessEnabled()) {
            toast("请先允许通知使用权，返回后再开启守护")
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 710)
            return
        }
        if (!CaptureGuard.canNotify(this)) {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            return
        }
        CaptureGuard.setEnabled(this, true)
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 711) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) LedgerProbe.start()
            else toast("请在健康中心的应用通知设置中允许通知")
        }
        if (requestCode == 710) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) enableGuard()
            else toast("守护未开启，请在应用设置中允许通知")
        }
    }

    private fun openListenerSettings() {
        val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        val target = android.content.ComponentName(this, NoticeListener::class.java)
        val detail = if (Build.VERSION.SDK_INT >= 30)
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, target.flattenToString())
        else list
        if (runCatching { startActivity(detail) }.isFailure &&
            runCatching { startActivity(list) }.isFailure) toast("请在系统设置中搜索通知使用权")
    }

    private fun repairListener() {
        if (!notificationAccessEnabled()) return openListenerSettings()
        if (App.captureConnected) return toast("监听已连接，可在健康中心模拟记账")
        val status = tv("", 14f, C.ink2)
        val dialog = Dialogs.show(this, title = "修复通知监听", content = status,
            actions = listOf(Dialogs.Action("关闭"), Dialogs.Action("系统设置", primary = true) {
                if (App.captureConnected && notificationAccessEnabled()) toast("监听已连接，无需修改权限")
                else openListenerSettings()
            }))
        val start = android.os.SystemClock.elapsedRealtime()
        val check = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) return
                val granted = notificationAccessEnabled()
                val connected = granted && App.captureConnected
                val elapsed = (android.os.SystemClock.elapsedRealtime() - start) / 1000
                status.text = when {
                    !granted -> "尚未授权，请在系统设置中允许通知使用权。"
                    connected -> "已连接。可到健康中心运行模拟记账测试。"
                    else -> "通知使用权已开启。\n" + NoticeListener.retryStatus() +
                        if (elapsed < 15) "\n\n已等待 ${elapsed} 秒，请稍候。"
                        else "\n\n系统仍未连接。请点「系统设置」，关闭本应用的通知使用权后再打开，然后返回。"
                }
                if (!connected && granted) status.postDelayed(this, 1000)
            }
        }
        dialog.setOnDismissListener { status.removeCallbacks(check) }
        NoticeListener.repair(this)
        check.run()
    }

    private fun updateCaptureStatus() {
        val view = captureStatus ?: return
        val enabled = notificationAccessEnabled()
        val connected = enabled && App.captureConnected
        view.text = when {
            connected -> "已连接"
            enabled -> "等待连接 · 点此修复"
            else -> "未授权"
        }

        view.setTextColor(if (connected) C.brand else C.accent)
        view.background = rrect(if (connected) C.brandSoft else C.accentSoft, 16)
        val dot = rrect(if (connected) C.connected else C.accent, 5).apply {
            setBounds(0, 0, dp(8), dp(8))
        }
        view.setCompoundDrawablesRelative(dot, null, null, null)
    }

    private fun sectionHeader(text: String): View = column { setPadding(dp(2), dp(9), 0, dp(8)) }.apply {
        put(tv(text, 14f, C.ink2, true))
    }

    private fun groupedCard(block: LinearLayout.() -> Unit): LinearLayout =
        column {
            setBackground(rrect(C.surface, 20, C.line))
            clipToOutline = true
            block()
        }

    private fun LinearLayout.inset() {
        val holder = column { setPadding(dp(16), 0, dp(16), 0) }
        holder.rule()
        put(holder)
    }

    private fun infoRow(label: String, value: String): View =
        infoRow(label, moneyTv(value, 14f, C.ink3, false, Gravity.END))

    private fun infoRow(label: String, value: View): View {
        val r = row {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            minimumHeight = dp(48)
        }
        r.put(tv(label, 14f, C.ink, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        r.hspace(8)
        r.put(value)
        return r
    }

    private fun navRow(
        title: String,
        detail: String,
        destructive: Boolean = false,
        onClick: () -> Unit
    ): View {
        val r = row {
            setPadding(dp(16), dp(8), dp(14), dp(8))
            minimumHeight = dp(49)
            pressFeedback()
            setOnClickListener { onClick() }
        }
        r.put(tv(title, 14f, if (destructive) C.accent else C.ink, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        r.hspace(8)
        if (detail.isNotEmpty()) r.put(tv(detail, 13f, C.ink3))
        r.hspace(4)
        r.put(tv("›", 18f, if (destructive) C.accent else C.systemGray))
        return r
    }

    private fun showFlowDetail(flow: Flow, category: String) {
        val reasons = Review.reasonsOf(flow)
        lateinit var detail: android.app.Dialog
        val box = column { }
        box.putCard(card(padH = 13, padV = 13) {
            background = rrect(
                when {
                    flow.kind == LegKind.UNKNOWN -> C.goldSoft
                    flow.kind == LegKind.INCOME || flow.kind == LegKind.REFUND -> C.brandSoft
                    else -> C.surface
                }, 20, C.line
            )
            put(row {
                put(categoryArt(category), dp(46), dp(46))
                hspace(10)
                put(column {
                    put(tv(flow.displayTitle(), 15f, C.ink, true))
                    space(4)
                    put(tv(kindLabel(flow), 12f, C.ink2))
                }, 0, weight = 1f)
            })
            space(9)
            put(moneyTv(flow.displayAmount(currency = true), 32f, amountColor(flow), true, Gravity.START).apply {
                maxLines = 1
                minimumHeight = dp(37)
                setAutoSizeTextTypeUniformWithConfiguration(17, 32, 1, TypedValue.COMPLEX_UNIT_SP)
            })
        }, bottomDp = 9)

        if (reasons.isNotEmpty()) {
            box.putCard(tv(reasons.joinToString(" · ") { Review.label(it) }, 13f, C.gold, true).apply {
                background = rrect(C.goldSoft, 12)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }, bottomDp = 9)
        }

        box.putCard(groupedCard {
            put(infoRow("时间", flow.occurredAt.atZone(zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))))
            inset()
            put(navRow("分类", category.ifBlank { "选择分类" }) {
                detail.dismiss()
                pickCategory(flow)
            })
            flow.cardTail?.let {
                inset()
                put(infoRow("卡尾号", "•••• $it"))
            }
            flow.note?.takeIf(String::isNotBlank)?.let { note ->
                inset()
                put(column {
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    put(tv("备注", 14f, C.ink, true))
                    space(4)
                    put(tv(note, 13f, C.ink2))
                })
            }
        }, bottomDp = 9)

        box.put(groupedCard {
            val entries = column { visibility = View.GONE }
            val state = tv("展开", 13f, C.brand, true, Gravity.END)
            put(infoRow("入账凭证  ${flow.legs.size} 条", state).apply {
                pressFeedback()
                setOnClickListener {
                    val expand = entries.visibility != View.VISIBLE
                    entries.visibility = if (expand) View.VISIBLE else View.GONE
                    state.text = if (expand) "收起" else "展开"
                }
            })
            put(entries)
            for (leg in flow.legs) {
                entries.inset()
                val channel = if (leg.noticeId.startsWith("manual:")) "手动记账" else channelName(leg.channel)
                entries.put(infoRow(channel, "${leg.occurredAt.atZone(zone).format(clock)} · ¥${money(leg.amountCents)}"))
            }
        })

        val primary = when {
            ReviewReason.AMBIGUOUS_DIRECTION in reasons ->
                Dialogs.Action("标记收支", primary = true) { markDirection(flow) }
            ReviewReason.NO_MERCHANT in reasons ->
                Dialogs.Action("补商户名", primary = true) { askMerchant(flow) }
            ReviewReason.LOW_CONFIDENCE in reasons || flow.status == FlowStatus.PENDING ->
                Dialogs.Action("确认记录", primary = true) {
                    App.io.execute {
                        App.repo.overrideFlow(flow, status = "CONFIRMED")
                        runOnUiThread { render() }
                    }
                }
            else -> Dialogs.Action("关闭", primary = true)
        }
        detail = Dialogs.show(this, title = "记录详情", content = box,
            actions = listOf(Dialogs.Action("更多操作") { moreActions(flow) }, primary))
    }

    private fun moreActions(flow: Flow) {
        Dialogs.list(this, "更多操作", listOf("标记为划转", "修改分类", "忽略这条", "以后这个商户都归当前分类")) { which ->
            when (which) {
                0 -> {
                    App.io.execute { App.repo.overrideFlow(flow, kind = LegKind.TRANSFER, status = "CONFIRMED") }
                    host.postDelayed({ render() }, 120)
                }
                1 -> pickCategory(flow)
                2 -> {
                    Dialogs.show(this, title = "忽略这条记录",
                        message = "这笔记录会从流水和收支统计中隐藏。",
                        actions = listOf(Dialogs.Action("取消"), Dialogs.Action("忽略", destructive = true) {
                            App.io.execute {
                                App.repo.overrideFlow(flow, status = "IGNORED")
                                runOnUiThread { render() }
                            }
                        }))
                }
                3 -> {
                    val merchant = flow.merchant
                    if (merchant == null) {
                        toast("这笔没有商户名")
                    } else {
                        val category = runCatching { App.repo.categoryOf(flow) }.getOrDefault("其他支出")
                        App.io.execute { App.repo.rememberCategory(merchant, category) }
                        toast("已记住：$merchant → $category")
                    }
                }
            }
        }
    }

    private fun pickCategory(flow: Flow) {
        val current = runCatching { App.repo.categoryOf(flow) }.getOrDefault("")
        val options = listOf(
            "餐饮", "交通", "购物", "居住", "生活缴费", "通讯", "医疗", "教育", "娱乐", "人情",
            "金融费用", "工资", "收款", "理财收益", "退款", "其他支出", "其他收入"
        )
        val content = column { }
        val dialog = Dialogs.show(this, "修改分类", content = content,
            actions = listOf(Dialogs.Action("取消")))
        (listOf(current).filter { it.isNotBlank() } + options).distinct().forEach { picked ->
            val selected = picked == current
            content.put(row {
                background = rrect(if (selected) C.brandSoft else C.surface, 14, C.line)
                setPadding(dp(8), dp(5), dp(10), dp(5))
                minimumHeight = dp(49)
                isSelected = selected
                put(categoryArt(picked), dp(35), dp(35))
                hspace(8)
                put(tv(picked, 14f, C.ink, true), 0, weight = 1f)
                if (selected) put(tv("当前", 12f, C.brand, true))
                pressFeedback()
                setOnClickListener {
                    dialog.dismiss()
                    if (!selected) App.io.execute {
                        App.repo.overrideFlow(flow, status = "CONFIRMED", category = picked)
                        flow.merchant?.let { App.repo.rememberCategory(it, picked) }
                        runOnUiThread { render() }
                    }
                }
            })
            content.space(5)
        }
    }

    /** 给「方向不明」一个出口：选定语义后，方向随之确定。 */
    private fun markDirection(flow: Flow) {
        Dialogs.list(this, "标记为", listOf("支出", "收入", "内部划转")) { which ->
            val kind = when (which) {
                0 -> LegKind.EXPENSE
                1 -> LegKind.INCOME
                else -> LegKind.TRANSFER
            }
            App.io.execute {
                App.repo.overrideFlow(flow, kind = kind, status = "CONFIRMED")
                runOnUiThread { render() }
            }
        }
    }

    private fun askMerchant(flow: Flow) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "例如 星巴克 / 楼下便利店"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(C.ink)
            setHintTextColor(C.ink3)
            background = null
            setPadding(0, dp(6), 0, dp(6))
        }
        val wrap = column { }
        wrap.put(input)
        wrap.rule()

        Dialogs.show(
            this,
            title = "补商户名",
            content = wrap,
            actions = listOf(
                Dialogs.Action("取消"),
                Dialogs.Action("保存", primary = true, dismiss = false) { dialog ->
                    val name = input.text?.toString()?.trim().orEmpty()
                    if (name.isEmpty()) {
                        Snack.showInDialog(dialog, this@MainActivity, "请输入商户名")
                        return@Action
                    }
                    dialog.dismiss()
                    App.io.execute {
                        App.repo.setMerchant(flow, name)
                        runOnUiThread { render() }
                    }
                }
            )
        )
    }

    private fun showManualEntry() {
        ManualEntrySheet(this) {
            tab = 0
            render()
        }.show()
    }

    private fun exportCsv() {
        App.io.execute {
            val result = runCatching {
                val file = File(getExternalFilesDir(null) ?: filesDir, "flowledger-${LocalDate.now()}.csv")
                file.writeText(App.repo.exportCsv(), Charsets.UTF_8)
                file
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val file = result.getOrNull()
                Dialogs.show(
                    this,
                    title = if (file != null) "已导出 CSV" else "导出失败",
                    message = file?.absolutePath ?: "无法保存 CSV，请检查设备存储空间后重试。",
                    actions = listOf(Dialogs.Action("知道了", primary = true))
                )
            }
        }
    }

    private fun confirmGenerateDemo() {
        Dialogs.show(
            this,
            title = "生成示例数据",
            message = "示例会加入当前账本，影响流水、收支统计和导出。可随时单独清除。",
            actions = listOf(
                Dialogs.Action("取消"),
                Dialogs.Action("确认生成", primary = true) { regenerateDemo() }
            )
        )
    }

    private fun regenerateDemo() {
        App.io.execute {
            val added = runCatching { App.repo.generateDemoData() }.getOrDefault(0)
            runOnUiThread {
                if (added > 0) {
                    tab = 0
                    render()
                } else {
                    toast("生成失败，请稍后再试")
                }
            }
        }
    }

    private fun confirmClearDemo() {
        Dialogs.show(
            this,
            title = "清除示例数据",
            message = "只删除示例凭证，保留真实账目。重启后不会自动生成。",
            actions = listOf(
                Dialogs.Action("取消"),
                Dialogs.Action("清除", destructive = true) {
                    App.io.execute {
                        App.repo.clearDemoData()
                        runOnUiThread { render() }
                    }
                }
            )
        )
    }

    private fun confirmWipe() {
        Dialogs.show(
            this,
            title = "清空全部数据",
            message = "凭证、流水、余额快照、分类记忆都会被删除，不可恢复",
            actions = listOf(
                Dialogs.Action("取消"),
                Dialogs.Action("清空", destructive = true) {
                    App.io.execute {
                        App.repo.wipe()
                        runOnUiThread { render() }
                    }
                }
            )
        )
    }

    private fun emptyBlock(title: String, body: String, action: String?, onClick: (() -> Unit)?): View {
        return ScrollView(this).also(::showThroughTabs).apply {
            addView(column {
                setPadding(dp(16), dp(16), dp(16), dp(24))
                put(card(padH = 22, padV = 26) {
                    gravity = Gravity.CENTER
                    put(mascot(), dp(80), dp(74))
                    space(10)
                    put(tv(title, 17f, C.ink, true, Gravity.CENTER))
                    space(9)
                    put(tv(body, 13f, C.ink2, false, Gravity.CENTER))
                    if (action != null && onClick != null) {
                        space(16)
                        put(tv(action, 13f, C.brand, true, Gravity.CENTER).apply {
                            setBackground(rrect(C.brandSoft, 13))
                            minimumHeight = dp(48)
                            setPadding(dp(16), dp(8), dp(16), dp(8))
                            pressFeedback()
                            setOnClickListener { onClick() }
                        }, ViewGroup.LayoutParams.WRAP_CONTENT)
                    }
                })
            })
        }
    }

    private fun showError(e: Throwable) {
        host.removeAllViews()
        val box = column { setPadding(dp(22), dp(28), dp(22), dp(24)) }
        box.put(tv("界面加载失败", 18f, C.accent, true))
        box.space(10)
        box.put(tv(e.toString(), 12f, C.ink2))
        box.space(16)
        box.put(tv(Log.getStackTraceString(e).take(2400), 10f, C.ink3))
        val crash = App.readCrashReport()
        if (crash != null) {
            box.space(18)
            box.put(tv("最近一次崩溃记录", 12f, C.ink, true))
            box.space(6)
            box.put(tv(crash.take(2400), 10f, C.ink3))
        }
        host.addView(ScrollView(this).also(::showThroughTabs).apply { addView(box) })
    }

    // ——————————————— 工具 ———————————————

    private fun notificationAccessEnabled(): Boolean = NoticeListener.accessEnabled(this)

    private fun lastNotificationText(): String {
        val last = runCatching { App.repo.lastNotification() }.getOrNull() ?: return "暂无采集记录"
        val source = if (last.channel == Channel.BANK) Channels.bankSourceName(last.sourceApp)
            else channelName(last.channel)
        val at = last.at.atZone(zone).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
        val status = when (last.result) {
            "ACCEPTED" -> "已入账"
            "REVIEW" -> "待处理"
            "DUPLICATE" -> "重复通知"
            "IGNORED:NO_AMOUNT" -> "缺少动账金额"
            "IGNORED:AMBIGUOUS_AMOUNT" -> "金额不明确"
            "ERROR" -> "入账失败"
            else -> "已跳过提醒"
        }
        return "$source · $at\n$status"
    }

    private fun channelName(ch: Channel): String = when (ch) {
        Channel.WECHAT -> "微信"
        Channel.ALIPAY -> "支付宝"
        Channel.UNIONPAY -> "云闪付"
        Channel.BANK -> "银行"
        Channel.OTHER -> "其它"
        Channel.UNKNOWN -> "未知"
    }

    private fun kindLabel(flow: Flow): String = when (flow.kind) {
        LegKind.EXPENSE -> "支出"
        LegKind.INCOME -> "收入"
        LegKind.TRANSFER -> "内部划转（不计收支）"
        LegKind.REFUND -> "退款"
        LegKind.FEE -> "费用"
        LegKind.UNKNOWN -> "未判定"
    }

    private fun weekdayOf(date: LocalDate): String {
        val names = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        return names[(date.dayOfWeek.value - 1).coerceIn(0, 6)]
    }

    private fun startOfMonth(): Instant =
        LocalDate.now().withDayOfMonth(1).atStartOfDay(zone).toInstant()

    private fun endOfMonth(): Instant =
        LocalDate.now().withDayOfMonth(1).plusMonths(1).minusDays(1)
            .atTime(23, 59, 59).atZone(zone).toInstant()

    private fun toast(msg: String) = Snack.show(this, msg)

    companion object {
        /** 最多往前翻多少期。 */
        private const val MAX_OFFSET = 60

        /** Top5 条形色阶：同色系由深到浅。 */
        private val TOP_TINTS = intArrayOf(
            0xFF14584F.toInt(), 0xFF2E7D6B.toInt(), 0xFF4F9384.toInt(),
            0xFF79AC9F.toInt(), 0xFFA3C6BC.toInt()
        )
    }
}
