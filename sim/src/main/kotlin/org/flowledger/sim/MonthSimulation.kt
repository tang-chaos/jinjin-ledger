package org.flowledger.sim

import org.flowledger.ledger.BalanceSnapshot
import org.flowledger.ledger.ReconcileGap
import org.flowledger.ledger.Reconciler
import org.flowledger.ledger.StatsBasis
import org.flowledger.ledger.StatsCalculator
import org.flowledger.merge.Flow
import org.flowledger.merge.FlowMerger
import org.flowledger.merge.FlowStatus
import org.flowledger.merge.Leg
import org.flowledger.parse.Channel
import org.flowledger.parse.IgnoreReason
import org.flowledger.parse.NoticeParser
import org.flowledger.parse.ParseOutcome
import org.flowledger.parse.RawNotice
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * 一条通知的剧本。时间用 `2026-12-01T15:32:00+08:00` 这种写法，便于人工核对。
 */
data class NoticeSpec(
    val id: String,
    val at: String,
    val channel: Channel,
    val text: String,
    val sourceApp: String? = null
) {
    fun instant() = OffsetDateTime.parse(at).toInstant()
}

data class SimulationReport(
    val inputNotices: Int,
    val legs: Int,
    val flows: List<Flow>,
    val discarded: Int,
    val ignored: Map<IgnoreReason, Int>,
    val incomeCents: Long,
    val expenseCents: Long,
    val transferCents: Long,
    val refundCents: Long,
    val pendingCount: Int,
    val reconcile: ReconcileGap,
    val text: String
) {
    val flowCount: Int get() = flows.size
}

object MonthSimulation {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 剧本：一个月里真实会发生的事。 */
    fun scenario(): List<NoticeSpec> = listOf(
        // —— 收款：两笔真实收入 ——
        NoticeSpec("n01", "2026-12-01T09:10:00+08:00", Channel.WECHAT, "微信支付收款100.00元"),
        NoticeSpec("n02", "2026-12-01T11:20:00+08:00", Channel.ALIPAY, "支付宝 | 收款到账 200.00元"),

        // —— 同一笔消费的两条凭证：微信支付 + 招行扣款短信 ——
        NoticeSpec("n03", "2026-12-01T15:32:00+08:00", Channel.WECHAT, "微信支付 | 已支付¥32.00 收款方：星巴克"),
        NoticeSpec("n04", "2026-12-01T15:32:00+08:00", Channel.BANK,
            "【招商银行】您账户1234于12月1日15:32在星巴克消费人民币32.00元，余额人民币1,268.45元"),

        // —— 同一条通知重复投递（服务重启会重放）——
        NoticeSpec("n03", "2026-12-01T15:32:00+08:00", Channel.WECHAT, "微信支付 | 已支付¥32.00 收款方：星巴克"),

        // —— 外卖：微信 + 建行 ——
        NoticeSpec("n05", "2026-12-02T12:05:00+08:00", Channel.WECHAT, "微信支付 | 已支付¥15.50 收款方：美团外卖"),
        NoticeSpec("n06", "2026-12-02T12:05:00+08:00", Channel.BANK,
            "【建设银行】您尾号8888的储蓄卡12月2日12:05消费人民币15.50元"),

        // —— 提现：钱包与银行方向相反，必须配成一次划转 ——
        NoticeSpec("n07", "2026-12-03T10:00:00+08:00", Channel.ALIPAY, "支付宝 | 提现到招商银行储蓄卡 300.00元"),
        NoticeSpec("n08", "2026-12-03T10:01:00+08:00", Channel.BANK,
            "【招商银行】您账户1234于12月3日10:01存入人民币300.00元"),

        // —— 购物：微信 + 招行，卡尾号能对上 ——
        NoticeSpec("n09", "2026-12-04T20:14:00+08:00", Channel.WECHAT, "微信支付 | 已支付¥88.00 收款方：京东"),
        NoticeSpec("n10", "2026-12-04T20:14:00+08:00", Channel.BANK,
            "【招商银行】您账户1234于12月4日20:14在京东消费人民币88.00元"),

        // —— 退款：应指回 12-01 那笔星巴克 ——
        NoticeSpec("n11", "2026-12-05T09:30:00+08:00", Channel.ALIPAY, "支付宝 | 退款成功 ¥32.00 收款方：星巴克"),

        // —— 不该记的三类 ——
        NoticeSpec("n12", "2026-12-06T08:00:00+08:00", Channel.BANK,
            "【招商银行】您尾号1234的信用卡将于12月10日自动扣款19.90元，请确保余额充足"),
        NoticeSpec("n13", "2026-12-06T09:00:00+08:00", Channel.BANK, "【建设银行】您账户余额为人民币8,000.00元"),
        NoticeSpec("n14", "2026-12-06T10:00:00+08:00", Channel.BANK, "【招商银行】验证码123456，您正在进行支付，请勿泄露"),

        // —— 工资到账 ——
        NoticeSpec("n15", "2026-12-10T09:00:00+08:00", Channel.BANK,
            "【招商银行】您账户1234于12月10日09:00收到工资人民币8,000.00元"),

        // —— 信用卡还款：是划转，不是支出 ——
        NoticeSpec("n16", "2026-12-12T21:00:00+08:00", Channel.ALIPAY, "支付宝 | 信用卡还款 500.00元"),

        // —— 同一天两笔同额同商户：不能合并 ——
        NoticeSpec("n17", "2026-12-15T12:00:00+08:00", Channel.WECHAT, "微信支付 | 已支付¥45.00 收款方：沙县小吃"),
        NoticeSpec("n18", "2026-12-15T18:30:00+08:00", Channel.WECHAT, "微信支付 | 已支付¥45.00 收款方：沙县小吃"),

        // —— 订阅续费 ——
        NoticeSpec("n19", "2026-12-20T08:00:00+08:00", Channel.WECHAT, "微信支付 | 已支付¥19.90 收款方：某视频会员"),

        // —— 大额 ——
        NoticeSpec("n20", "2026-12-25T15:00:00+08:00", Channel.WECHAT, "微信支付 | 已支付¥2,000.00 收款方：国美电器"),

        // —— 只有金额没有方向：进待确认 ——
        NoticeSpec("n21", "2026-12-28T19:00:00+08:00", Channel.ALIPAY, "支付宝 | 20.00元")
    )

    fun run(notes: List<NoticeSpec> = scenario(), extraFlowsForReconcile: List<Flow>? = null): SimulationReport {
        val parser = NoticeParser(zone)
        val ignored = mutableMapOf<IgnoreReason, Int>()
        val legs = mutableListOf<Leg>()

        for (spec in notes) {
            val notice = RawNotice(
                id = spec.id,
                channel = spec.channel,
                text = spec.text,
                postedAt = spec.instant()
            )
            when (val outcome = parser.parse(notice)) {
                is ParseOutcome.Accepted -> legs += Leg.from(outcome.leg, zone)
                is ParseOutcome.Ignored -> ignored.merge(outcome.reason, 1, Int::plus)
            }
        }

        val merged = FlowMerger().merge(legs)
        val flows = merged.flows
        val stats = StatsCalculator(zone = zone).summarize(
            flows = flows,
            from = OffsetDateTime.parse("2026-12-01T00:00:00+08:00").toInstant(),
            to = OffsetDateTime.parse("2026-12-31T23:59:59+08:00").toInstant(),
            basis = StatsBasis.CASH_FLOW
        )

        val countedForReconcile = extraFlowsForReconcile ?: flows
        val previous = BalanceSnapshot(
            0, 10_000_00,
            OffsetDateTime.parse("2026-12-01T00:00:00+08:00").toInstant()
        )
        val currentCents = previous.balanceCents + stats.incomeCents - stats.expenseCents
        val current = BalanceSnapshot(
            0, currentCents,
            OffsetDateTime.parse("2026-12-31T23:59:59+08:00").toInstant()
        )
        val reconcile = Reconciler().reconcile(0, countedForReconcile, previous, current)

        val text = render(
            notes.size, legs.size, flows, merged.discarded.size, ignored,
            stats.incomeCents, stats.expenseCents, stats.transferCents, stats.refundCents,
            flows.count { it.status == FlowStatus.PENDING }, reconcile, currentCents
        )

        return SimulationReport(
            inputNotices = notes.size,
            legs = legs.size,
            flows = flows,
            discarded = merged.discarded.size,
            ignored = ignored,
            incomeCents = stats.incomeCents,
            expenseCents = stats.expenseCents,
            transferCents = stats.transferCents,
            refundCents = stats.refundCents,
            pendingCount = flows.count { it.status == FlowStatus.PENDING },
            reconcile = reconcile,
            text = text
        )
    }

    private fun render(
        notices: Int,
        legs: Int,
        flows: List<Flow>,
        discarded: Int,
        ignored: Map<IgnoreReason, Int>,
        income: Long,
        expense: Long,
        transfer: Long,
        refund: Long,
        pending: Int,
        reconcile: ReconcileGap,
        currentBalance: Long
    ): String = buildString {
        appendLine("═══ 一个月回放 ═══")
        appendLine("输入通知        $notices 条")
        appendLine("解析出凭证      $legs 条")
        appendLine("丢弃重复投递    $discarded 条")
        appendLine("不进账          ${ignored.values.sum()} 条  ${ignored.entries.joinToString { "${it.key}×${it.value}" }}")
        appendLine()
        appendLine("归并后流水      ${flows.size} 笔")
        appendLine("  其中多渠道印证 ${flows.count { it.channels.size >= 2 }} 笔")
        appendLine("  待确认        $pending 笔")
        appendLine()
        appendLine("收入            ${money(income)}")
        appendLine("支出            ${money(expense)}   （已用退款 ${money(refund)} 冲减）")
        appendLine("内部划转        ${money(transfer)}   （不计收支）")
        appendLine("结余            ${money(income - expense)}")
        appendLine()
        appendLine("期末总资产      ${money(currentBalance)}")
        appendLine("对账            ${reconcile.message}")
        appendLine()
        appendLine("── 流水明细 ──")
        for (f in flows.sortedBy { it.occurredAt }) {
            val tag = when {
                f.kind.name == "UNKNOWN" -> "未判定"
                !f.countedInStats -> "划转"
                f.kind.name == "INCOME" -> "收入"
                f.kind.name == "REFUND" -> "退款"
                else -> "支出"
            }
            val legsText = if (f.legs.size > 1) " [${f.legs.joinToString("+") { it.channel.name }}]" else ""
            appendLine(
                "%s  %-4s %10s  %-12s%s%s".format(
                    f.occurredAt.atZone(zone).toLocalDate(),
                    tag,
                    money(f.amountCents),
                    f.merchant ?: "-",
                    legsText,
                    if (f.status == FlowStatus.PENDING) "  ⚠待确认" else ""
                )
            )
        }
    }

    private fun money(cents: Long): String {
        val neg = cents < 0
        val v = kotlin.math.abs(cents)
        return (if (neg) "-" else "") + "¥%,d.%02d".format(v / 100, v % 100)
    }
}
