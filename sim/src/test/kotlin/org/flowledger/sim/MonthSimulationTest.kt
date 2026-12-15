package org.flowledger.sim

import org.flowledger.ledger.BalanceSnapshot
import org.flowledger.ledger.Reconciler
import org.flowledger.ledger.StatsBasis
import org.flowledger.ledger.StatsCalculator
import org.flowledger.merge.FlowStatus
import org.flowledger.parse.Channel
import org.flowledger.parse.LegKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.time.ZoneId

@DisplayName("端到端回放：一个月的真实账")
class MonthSimulationTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test
    fun `整月回放的数字必须对得上`() {
        val report = MonthSimulation.run()

        assertEquals(22, report.inputNotices)
        assertEquals(19, report.legs, "22 条通知里 3 条不是交易，1 条是重复投递")
        assertEquals(1, report.discarded)
        assertEquals(3, report.ignored.values.sum())

        assertEquals(14, report.flowCount, "19 条凭证归并成 14 笔资金流")
        assertEquals(830_000L, report.incomeCents, "100 + 200 + 8000")
        assertEquals(221_340L, report.expenseCents, "32 + 15.5 + 88 + 45 + 45 + 19.9 + 2000 − 32（退款）")
        assertEquals(80_000L, report.transferCents, "提现 300 + 还款 500，都不计收支")
        assertEquals(3_200L, report.refundCents)
        assertEquals(1, report.pendingCount, "「支付宝 20.00元」方向不明，只能待确认")
        assertTrue(report.reconcile.isBalanced, "账本与余额应当一致：${report.reconcile.message}")
    }

    @Test
    fun `同一笔消费的两个渠道只算一笔支出`() {
        val report = MonthSimulation.run()
        val starbucks = report.flows.filter { it.merchant == "星巴克" && it.kind == LegKind.EXPENSE }

        assertEquals(1, starbucks.size, "微信支付 + 招行短信是同一笔，不能记两条")
        assertEquals(2, starbucks[0].legs.size, "两条凭证都要保留，方便事后核对")
        assertEquals(2, starbucks[0].channels.size)
        assertTrue(starbucks[0].isCorroborated)
    }

    @Test
    fun `收款与提现不会互相放大`() {
        val report = MonthSimulation.run()
        val transfers = report.flows.filter { it.kind == LegKind.TRANSFER }

        assertEquals(2, transfers.size, "提现 300、还款 500")
        assertTrue(transfers.none { it.countedInStats }, "划转不可能进收支")
        // 提现 300 与银行到账 300 应合成一笔
        val withdraw = transfers.first { it.amountCents == 30_000L }
        assertEquals(2, withdraw.legs.size)
        assertEquals(Channel.ALIPAY, withdraw.legs.first { it.channel == Channel.ALIPAY }.channel)
    }

    @Test
    fun `同一天两笔同额同商户要分开`() {
        val report = MonthSimulation.run()
        val shaxian = report.flows.filter { it.merchant == "沙县小吃" }
        assertEquals(2, shaxian.size, "相隔 6.5 小时的两顿不能合并")
        assertEquals(4_500L, shaxian.first().amountCents)
    }

    @Test
    fun `退款要指回原交易`() {
        val report = MonthSimulation.run()
        val refund = report.flows.first { it.kind == LegKind.REFUND }
        val original = report.flows.first { it.kind == LegKind.EXPENSE && it.merchant == "星巴克" }
        assertEquals(original.id, refund.refundOfFlowId)
    }

    @Test
    fun `三类不该记的通知一条都没进账`() {
        val report = MonthSimulation.run()
        assertTrue(report.ignored.containsKey(org.flowledger.parse.IgnoreReason.FUTURE_TENSE))
        assertTrue(report.ignored.containsKey(org.flowledger.parse.IgnoreReason.REMINDER))
        assertTrue(report.ignored.containsKey(org.flowledger.parse.IgnoreReason.SECURITY_CODE))
        assertTrue(report.flows.none { it.amountCents == 1_990L && it.kind == LegKind.EXPENSE && it.occurredAt.atZone(zone).dayOfMonth == 6 })
    }

    @Test
    fun `真的重复记账时，对账必须指出来`() {
        // 同一笔 32 元被两张卡各记一次（卡尾号不同，归并不了）
        val notes = MonthSimulation.scenario() + NoticeSpec(
            "dup", "2026-12-01T15:32:00+08:00", Channel.BANK,
            "【招商银行】您账户5678于12月1日15:32在星巴克消费人民币32.00元"
        )
        val report = MonthSimulation.run(notes)
        val doubled = report.flows.count { it.kind == LegKind.EXPENSE && it.amountCents == 3_200L }
        assertEquals(2, doubled, "这张卡尾号对不上，归并层确实合不了")

        // 真实账本只该有一笔 32：把多记的那笔剔除后再算一遍「真实变化」
        val trueFlows = report.flows.filterNot { it.cardTail == "5678" }
        val stats = StatsCalculator(zone = zone).summarize(
            trueFlows,
            OffsetDateTime.parse("2026-12-01T00:00:00+08:00").toInstant(),
            OffsetDateTime.parse("2026-12-31T23:59:59+08:00").toInstant(),
            StatsBasis.CASH_FLOW
        )
        val prev = BalanceSnapshot(0, 1_000_000, OffsetDateTime.parse("2026-12-01T00:00:00+08:00").toInstant())
        val curr = BalanceSnapshot(
            0,
            prev.balanceCents + stats.incomeCents - stats.expenseCents,
            OffsetDateTime.parse("2026-12-31T23:59:59+08:00").toInstant()
        )

        val gap = Reconciler().reconcile(0, report.flows, prev, curr)
        assertEquals(3_200L, gap.gapCents, "账本记了两次 32 元支出，净额比现实少了 32 元")
        assertTrue(gap.sameAmountFlows.isNotEmpty(), "应把差额落到具体那一笔上")
        assertEquals("5678", gap.sameAmountFlows.first().cardTail)
        assertTrue(gap.message.contains("账面比现实少"))
    }

    @Test
    fun `报告文本里能看到明细`() {
        val text = MonthSimulation.run().text
        assertTrue(text.contains("以退款") || text.contains("退款"))
        assertTrue(text.contains("星巴克"))
        assertTrue(text.contains("WECHAT+BANK") || text.contains("多渠道印证"))
        assertTrue(text.contains("待确认"))
        assertEquals(FlowStatus.PENDING, MonthSimulation.run().flows.first { it.status == FlowStatus.PENDING }.status)
    }
}
