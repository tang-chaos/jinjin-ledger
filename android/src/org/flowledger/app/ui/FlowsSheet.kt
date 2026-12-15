package org.flowledger.app.ui

import android.app.Activity
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.flowledger.merge.Flow
import org.flowledger.merge.FlowStatus
import org.flowledger.parse.LegKind
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 某一天（或某个月）的收支明细，底部弹层。
 *
 * 结构：标题 + 关闭 → 合计行 + 排序切换（按时间 / 按金额）→ 逐笔卡片。
 * 明细固定展示全部收支，不受统计页「支出/收入」切换影响。
 */
class FlowsSheet(
    private val activity: Activity,
    private val title: String,
    private val flows: List<Flow>,
    private val incomeCents: Long,
    private val expenseCents: Long,
    private val categoryOf: (Flow) -> String,
    private val onFlowClick: (Flow, String) -> Unit
) {

    private val zone: ZoneId = ZoneId.systemDefault()
    private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("MM月dd日 HH:mm")

    private var sortByAmount = false

    fun show() {
        val dialog = activity.frostedDialog()
        dialog.window?.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)

        val sheet = activity.column {
            setPadding(activity.dp(18), activity.dp(14), activity.dp(18), activity.dp(10))
        }
        sheet.put(activity.sheetGrabber())

        val listBox = activity.column { }

        // ——— 标题 + 关闭 ———
        val head = activity.row { }
        head.put(activity.tv(title, 18f, C.ink, true), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        head.put(
            activity.tv("✕", 16f, C.ink3, true, Gravity.CENTER).apply {
                contentDescription = "关闭日期明细"
                minimumWidth = activity.dp(48)
                minimumHeight = activity.dp(48)
                pressFeedback()
                setOnClickListener { dialog.dismiss() }
            }
        )
        sheet.put(head)
        sheet.space(6)

        // ——— 合计 + 排序切换 ———
        val sub = activity.row { }
        sub.put(activity.tv(composeSummary(), 11.5f, C.ink3), 0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        sub.put(
            SegmentedBar(activity, listOf("按时间", "按金额")).apply {
                select(0)
                onSelect = { index ->
                    sortByAmount = index == 1
                    renderList(listBox) { flow, category ->
                        dialog.dismiss()
                        onFlowClick(flow, category)
                    }
                }
            },
            activity.dp(136), ViewGroup.LayoutParams.WRAP_CONTENT
        )
        sheet.put(sub)

        sheet.space(12)
        sheet.rule()
        sheet.space(12)

        // ——— 列表 ———
        val scroll = ScrollView(activity)
        scroll.addView(
            listBox,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        sheet.put(scroll, ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

        renderList(listBox) { flow, category ->
            dialog.dismiss()
            onFlowClick(flow, category)
        }

        dialog.setContentView(sheet)
        dialog.setOnShowListener {
            val h = (activity.resources.displayMetrics.heightPixels * 0.58f).toInt()
            val width = minOf(activity.resources.displayMetrics.widthPixels - activity.dp(16), activity.dp(520))
            dialog.window?.setLayout(width, h)
        }
        dialog.show()
    }

    private fun renderList(box: LinearLayout, open: (Flow, String) -> Unit) {
        box.removeAllViews()
        val sorted = if (sortByAmount) {
            flows.sortedWith(
                compareByDescending<Flow> { kotlin.math.abs(it.amountCents) }
                    .thenByDescending { it.occurredAt }
            )
        } else {
            flows.sortedByDescending { it.occurredAt }
        }

        if (sorted.isEmpty()) {
            box.gravity = Gravity.CENTER_HORIZONTAL
            box.space(12)
            box.put(activity.mascot(), activity.dp(65), activity.dp(60))
            box.space(8)
            box.put(
                activity.tv("这段时间没有记录", 12f, C.ink3, false, Gravity.CENTER),
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            return
        }

        for (flow in sorted) {
            val category = categoryOf(flow)
            val cardView = activity.row {
                background = activity.rrect(C.surface, 17, C.line)
                setPadding(activity.dp(10), activity.dp(9), activity.dp(9), activity.dp(9))
                put(activity.categoryArt(category), activity.dp(38), activity.dp(38))
                hspace(9)
                put(activity.column {
                    put(activity.tv(flow.displayTitle(), 14f, C.ink, true))
                    space(4)
                    put(activity.tv(listOf(category, flow.occurredAt.atZone(zone).format(timeFmt))
                        .filter(String::isNotBlank).joinToString(" · "), 11f, C.ink3))
                }, 0, weight = 1f)
                hspace(5)
                put(activity.column {
                    gravity = Gravity.END
                    put(activity.moneyTv(flow.displayAmount(), 14f, amountColor(flow), true, Gravity.END))
                    if (flow.status == FlowStatus.PENDING) {
                        space(3)
                        put(activity.tv("待确认", 11f, C.gold, true, Gravity.END))
                    }
                })
                hspace(7)
                put(activity.tv("›", 17f, C.systemGray))
                pressFeedback()
                setOnClickListener { open(flow, category) }
            }
            box.putCard(cardView, bottomDp = 8)
        }
    }

    private fun composeSummary(): String {
        val head = "共 ${flows.size} 笔"
        val parts = mutableListOf<String>()
        if (incomeCents > 0) parts += "收 ¥" + money(incomeCents)
        if (expenseCents > 0) parts += "支 ¥" + money(expenseCents)
        return if (parts.isEmpty()) head else head + " · " + parts.joinToString(" · ")
    }

    private fun amountColor(flow: Flow): Int = when {
        flow.kind == LegKind.INCOME || flow.kind == LegKind.REFUND -> C.brand
        flow.kind == LegKind.TRANSFER -> C.ink3
        else -> C.ink
    }

}
