package org.flowledger.merge

import org.flowledger.parse.Channel
import org.flowledger.parse.Direction
import org.flowledger.parse.LegKind
import org.flowledger.parse.NoticeParser
import org.flowledger.parse.ParseOutcome
import org.flowledger.parse.RawNotice
import org.flowledger.parse.TransferSubtype
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.time.ZoneId

@DisplayName("归并引擎：同一次资金流动只能算一次")
class FlowMergerTest {

    private val merger = FlowMerger()

    private fun leg(
        id: String,
        channel: Channel,
        amountCents: Long,
        direction: Direction,
        kind: LegKind,
        at: String,
        merchant: String? = null,
        cardTail: String? = null,
        subtype: TransferSubtype = TransferSubtype.NONE,
        confidence: Double = 0.9
    ) = Leg(
        noticeId = id,
        channel = channel,
        amountCents = amountCents,
        direction = direction,
        kind = kind,
        merchant = merchant,
        cardTail = cardTail,
        occurredAt = OffsetDateTime.parse(at).toInstant(),
        confidence = confidence,
        transferSubtype = subtype
    )

    @Test
    fun `微信支付与银行扣款短信只算一笔支出`() {
        val report = merger.merge(
            listOf(
                leg("w1", Channel.WECHAT, 10000, Direction.OUT, LegKind.EXPENSE, "2026-12-08T10:00:00+08:00", "星巴克"),
                leg("b1", Channel.BANK, 10000, Direction.OUT, LegKind.EXPENSE, "2026-12-08T10:00:30+08:00", cardTail = "1234")
            )
        )

        assertEquals(1, report.flows.size, "同一笔应归并为一条资金流")
        assertEquals(2, report.flows[0].legs.size, "两条凭证都该被保留，只是不重复计钱")
        assertEquals(1, report.stats.crossChannelMerged)

        val (income, expense) = report.statsTotals()
        assertEquals(0L, income)
        assertEquals(10000L, expense, "支出必须是 1 笔 100 元，不是 200 元")
    }

    @Test
    fun `收款加提现不会让收入翻倍`() {
        // 这是最容易翻车的序列：收款(收入) → 提现(划转) → 银行到账(不该再算收入)
        val report = merger.merge(
            listOf(
                leg("w1", Channel.WECHAT, 10000, Direction.IN, LegKind.INCOME, "2026-12-08T10:00:00+08:00"),
                leg(
                    "a1", Channel.ALIPAY, 10000, Direction.OUT, LegKind.TRANSFER, "2026-12-08T10:05:00+08:00",
                    subtype = TransferSubtype.WITHDRAW
                ),
                leg("b1", Channel.BANK, 10000, Direction.IN, LegKind.INCOME, "2026-12-08T10:06:00+08:00", cardTail = "1234")
            )
        )

        val (income, expense) = report.statsTotals()
        assertEquals(10000L, income, "收入只能是 100 元，不能因提现再算一次")
        assertEquals(0L, expense, "提现不是支出")

        val transfers = report.flows.filter { it.kind == LegKind.TRANSFER }
        assertEquals(1, transfers.size, "提现与银行到账应配成一次划转")
        assertEquals(2, transfers[0].legs.size)
        assertTrue(!transfers[0].countedInStats, "划转不计入收支")
        assertEquals(2, report.flows.size)
    }

    @Test
    fun `没有卡尾号佐证的划转配对要进待确认`() {
        val report = merger.merge(
            listOf(
                leg("a1", Channel.ALIPAY, 50000, Direction.OUT, LegKind.TRANSFER, "2026-12-08T10:00:00+08:00", subtype = TransferSubtype.WITHDRAW),
                leg("b1", Channel.BANK, 50000, Direction.IN, LegKind.INCOME, "2026-12-08T10:01:00+08:00")
            )
        )
        val transfer = report.flows.first { it.kind == LegKind.TRANSFER }
        assertEquals(FlowStatus.PENDING, transfer.status, "证据只有金额+时间窗时，必须人工确认")
    }

    @Test
    fun `同一通知重复投递只留一条`() {
        val duplicated = leg("w1", Channel.WECHAT, 485, Direction.OUT, LegKind.EXPENSE, "2026-12-08T10:00:00+08:00")
        val report = merger.merge(listOf(duplicated, duplicated))

        assertEquals(1, report.flows.size)
        assertEquals(1, report.discarded.size)
        assertEquals(1, report.stats.discarded, "重复投递应记在丢弃里")
        assertEquals(2, report.stats.inputLegs)
    }

    @Test
    fun `银行快捷支付的简版推送和详版短信只记一笔待处理`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val parser = NoticeParser(zone)
        val posted = OffsetDateTime.parse("2026-12-08T15:32:25+08:00").toInstant()
        val push = "您账户2468于12月8日15:32在支付宝快捷支付86.40元"
        val sms = "【测试银行】您账户2468于12月8日15:32在支付宝-示例基金销售有限公司快捷支付86.40元"
        val legs = listOf("push" to push, "sms" to sms).map { (id, text) ->
            Leg.from((parser.parse(RawNotice(id, Channel.BANK, text, postedAt = posted)) as ParseOutcome.Accepted).leg, zone)
        }
        val flow = merger.merge(legs).flows.single()
        assertEquals(2, flow.legs.size)
        assertEquals(8640L, flow.amountCents)
        assertEquals("示例基金销售有限公司", flow.merchant)
        assertEquals(FlowStatus.PENDING, flow.status)
        assertTrue(!flow.countedInStats)
    }

    @Test
    fun `同一天两笔同额同商户的消费必须分开记`() {
        // 每天都吃同一家的同一份饭，金额一样是常态，不能靠金额去重
        val report = merger.merge(
            listOf(
                leg("w1", Channel.WECHAT, 3200, Direction.OUT, LegKind.EXPENSE, "2026-12-08T12:00:00+08:00", "沙县小吃"),
                leg("w2", Channel.WECHAT, 3200, Direction.OUT, LegKind.EXPENSE, "2026-12-08T18:00:00+08:00", "沙县小吃")
            )
        )

        assertEquals(2, report.flows.size, "相隔 6 小时的同额消费是两笔")
        assertEquals(6400L, report.statsTotals().second)
    }

    @Test
    fun `退款要关联到原交易并按净额统计`() {
        val report = merger.merge(
            listOf(
                leg("w1", Channel.WECHAT, 3200, Direction.OUT, LegKind.EXPENSE, "2026-12-01T12:00:00+08:00", "星巴克"),
                leg("a1", Channel.ALIPAY, 3200, Direction.IN, LegKind.REFUND, "2026-12-05T09:00:00+08:00", "星巴克")
            )
        )

        val refund = report.flows.first { it.kind == LegKind.REFUND }
        val original = report.flows.first { it.kind == LegKind.EXPENSE }
        assertEquals(original.id, refund.refundOfFlowId, "退款应指回原支出")

        val (_, expense) = report.statsTotals()
        assertEquals(0L, expense, "退干净后净支出为 0")
    }

    @Test
    fun `卡尾号不同的是两张卡，不能合`() {
        val report = merger.merge(
            listOf(
                leg("w1", Channel.WECHAT, 5000, Direction.OUT, LegKind.EXPENSE, "2026-12-08T10:00:00+08:00", "便利店", cardTail = "1234"),
                leg("b1", Channel.BANK, 5000, Direction.OUT, LegKind.EXPENSE, "2026-12-08T10:00:20+08:00", cardTail = "5678")
            )
        )
        assertEquals(2, report.flows.size)
        assertEquals(10000L, report.statsTotals().second)
    }

    @Test
    fun `超出跨渠道时间窗就不合并`() {
        val report = merger.merge(
            listOf(
                leg("w1", Channel.WECHAT, 5000, Direction.OUT, LegKind.EXPENSE, "2026-12-08T10:00:00+08:00", "便利店"),
                leg("b1", Channel.BANK, 5000, Direction.OUT, LegKind.EXPENSE, "2026-12-08T10:03:20+08:00", cardTail = "1234")
            )
        )
        assertEquals(2, report.flows.size, "超过 180 秒不再认为是同一笔")
    }

    @Test
    fun `提现是划转，不算支出也不算收入`() {
        val report = merger.merge(
            listOf(
                leg("a1", Channel.ALIPAY, 50000, Direction.OUT, LegKind.TRANSFER, "2026-12-08T10:00:00+08:00", subtype = TransferSubtype.WITHDRAW)
            )
        )
        assertEquals(1, report.flows.size)
        assertTrue(!report.flows[0].countedInStats)
        assertEquals(0L to 0L, report.statsTotals())
    }
}
