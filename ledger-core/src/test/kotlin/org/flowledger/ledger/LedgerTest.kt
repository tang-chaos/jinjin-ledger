package org.flowledger.ledger

import org.flowledger.merge.Flow
import org.flowledger.merge.FlowStatus
import org.flowledger.merge.Leg
import org.flowledger.parse.Channel
import org.flowledger.parse.Direction
import org.flowledger.parse.LegKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.time.ZoneId

@DisplayName("账本：统计口径、对账、异常提醒")
class LedgerTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private var nextId = 1L

    private fun flow(
        kind: LegKind,
        amountCents: Long,
        at: String,
        merchant: String? = null,
        status: FlowStatus = FlowStatus.CONFIRMED,
        direction: Direction = if (kind == LegKind.INCOME || kind == LegKind.REFUND) Direction.IN else Direction.OUT,
        legs: List<Leg>? = null,
        refundOf: Long? = null,
        confidence: Double = 0.95
    ): Flow {
        val id = nextId++
        val leg = Leg(
            noticeId = "n$id",
            channel = Channel.WECHAT,
            amountCents = amountCents,
            direction = direction,
            kind = kind,
            merchant = merchant,
            cardTail = null,
            occurredAt = OffsetDateTime.parse(at).toInstant(),
            confidence = confidence
        )
        return Flow(
            id = id,
            kind = kind,
            amountCents = amountCents,
            direction = direction,
            occurredAt = OffsetDateTime.parse(at).toInstant(),
            merchant = merchant,
            cardTail = null,
            legs = legs ?: listOf(leg),
            status = status,
            confidence = confidence,
            refundOfFlowId = refundOf
        )
    }

    private fun instant(s: String) = OffsetDateTime.parse(s).toInstant()

    @Test
    fun `划转不进入收支统计`() {
        val flows = listOf(
            flow(LegKind.INCOME, 10000, "2026-12-01T10:00:00+08:00", "客户"),
            flow(LegKind.EXPENSE, 3200, "2026-12-02T12:00:00+08:00", "星巴克"),
            flow(LegKind.TRANSFER, 10000, "2026-12-03T10:00:00+08:00")
        )
        val summary = StatsCalculator(zone = zone).summarize(
            flows, instant("2026-12-01T00:00:00+08:00"), instant("2026-12-31T23:59:59+08:00")
        )
        assertEquals(10000L, summary.incomeCents)
        assertEquals(3200L, summary.expenseCents)
        assertEquals(10000L, summary.transferCents, "划转要单独统计，不能混进收支")
    }

    @Test
    fun `退款冲减原分类而不是新增退款类`() {
        val original = flow(LegKind.EXPENSE, 3200, "2026-12-01T12:00:00+08:00", "星巴克")
        val refund = flow(LegKind.REFUND, 3200, "2026-12-03T09:00:00+08:00", "星巴克", refundOf = original.id)
        val summary = StatsCalculator(zone = zone).summarize(
            listOf(original, refund), instant("2026-12-01T00:00:00+08:00"), instant("2026-12-31T23:59:59+08:00")
        )
        assertEquals(0L, summary.expenseCents, "退干净后支出为 0")
        val dining = summary.categories.firstOrNull { it.category == "餐饮" }
        assertNotNull(dining, "应冲减到餐饮，而不是出现「退款」分类")
        assertEquals(0L, dining!!.amountCents)
    }

    @Test
    fun `待确认默认不计入统计`() {
        val flows = listOf(
            flow(LegKind.EXPENSE, 2000, "2026-12-02T12:00:00+08:00", null, status = FlowStatus.PENDING)
        )
        val strict = StatsCalculator(zone = zone).summarize(
            flows, instant("2026-12-01T00:00:00+08:00"), instant("2026-12-31T23:59:59+08:00")
        )
        assertEquals(0L, strict.expenseCents)
        assertEquals(1, strict.pendingCount)

        val inclusive = StatsCalculator(zone = zone).summarize(
            flows, instant("2026-12-01T00:00:00+08:00"), instant("2026-12-31T23:59:59+08:00"),
            includePending = true
        )
        assertEquals(2000L, inclusive.expenseCents)
    }

    @Test
    fun `美团外卖归餐饮而不是购物`() {
        val classifier = CategoryClassifier()
        val f = flow(LegKind.EXPENSE, 3500, "2026-12-02T12:00:00+08:00", "美团外卖")
        assertEquals("餐饮", classifier.classify(f).category)
    }

    @Test
    fun `用户改过的分类优先级最高`() {
        val classifier = CategoryClassifier(
            memory = mapOf("星巴克" to Classification("社交", "用户记忆", fromMemory = true))
        )
        val f = flow(LegKind.EXPENSE, 3800, "2026-12-02T12:00:00+08:00", "星巴克")
        val result = classifier.classify(f)
        assertEquals("社交", result.category)
        assertTrue(result.fromMemory)
    }

    @Test
    fun `对账能定位到差额恰好相等的那一笔`() {
        val flows = listOf(
            flow(LegKind.EXPENSE, 3200, "2026-12-02T12:00:00+08:00", "星巴克"),
            flow(LegKind.INCOME, 10000, "2026-12-05T09:00:00+08:00", "客户")
        )
        // 真实余额比账本推出来的少 3200：说明现实中有一笔 32 元支出没被记上
        val report = Reconciler().reconcile(
            accountId = 0,
            flows = flows,
            previous = BalanceSnapshot(0, 100_000, instant("2026-12-01T00:00:00+08:00")),
            current = BalanceSnapshot(0, 100_000 + 10000 - 3200 - 3200, instant("2026-12-31T23:59:59+08:00"))
        )
        assertEquals(-3200L, report.gapCents)
        assertEquals(1, report.sameAmountFlows.size)
        assertTrue(report.message.contains("账面比现实多"))
    }

    @Test
    fun `对账一致时没有候选`() {
        val flows = listOf(flow(LegKind.EXPENSE, 3200, "2026-12-02T12:00:00+08:00", "星巴克"))
        val report = Reconciler().reconcile(
            0, flows,
            BalanceSnapshot(0, 100_000, instant("2026-12-01T00:00:00+08:00")),
            BalanceSnapshot(0, 96_800, instant("2026-12-31T23:59:59+08:00"))
        )
        assertTrue(report.isBalanced)
        assertTrue(report.sameAmountFlows.isEmpty())
    }

    @Test
    fun `24小时内同商户同金额会提示重复扣款`() {
        val flows = listOf(
            flow(LegKind.EXPENSE, 3800, "2026-12-02T12:00:00+08:00", "星巴克"),
            flow(LegKind.EXPENSE, 3800, "2026-12-02T12:03:00+08:00", "星巴克")
        )
        val alerts = AlertDetector().detect(flows)
        assertTrue(alerts.any { it.type == AlertType.DUPLICATE_CHARGE })
    }

    @Test
    fun `相隔六小时的同额消费不算重复扣款`() {
        val flows = listOf(
            flow(LegKind.EXPENSE, 3200, "2026-12-02T12:00:00+08:00", "沙县小吃"),
            flow(LegKind.EXPENSE, 3200, "2026-12-02T18:00:00+08:00", "沙县小吃")
        )
        val alerts = AlertDetector().detect(flows)
        assertTrue(alerts.none { it.type == AlertType.DUPLICATE_CHARGE })
    }

    @Test
    fun `按月重复的同额支出识别为订阅续费`() {
        val flows = listOf(
            flow(LegKind.EXPENSE, 1900, "2026-10-05T08:00:00+08:00", "某视频会员"),
            flow(LegKind.EXPENSE, 1900, "2026-11-04T08:00:00+08:00", "某视频会员"),
            flow(LegKind.EXPENSE, 1900, "2026-12-04T08:00:00+08:00", "某视频会员")
        )
        val alerts = AlertDetector().detect(flows)
        assertTrue(alerts.any { it.type == AlertType.SUBSCRIPTION_RENEWAL })
    }

    // ——— 待处理队列 ———

    @Test
    fun `未识别商户要进待处理，但不能因此不算钱`() {
        // 银行短信常见的形态：金额与方向都清楚，就是没有商户
        val f = flow(LegKind.EXPENSE, 500, "2026-12-09T00:22:00+08:00", merchant = null)
        val reasons = Review.reasonsOf(f)
        assertTrue(reasons.contains(ReviewReason.NO_MERCHANT), "缺商户名要能被发现")
        assertTrue(!reasons.contains(ReviewReason.AMBIGUOUS_DIRECTION), "金额和方向是清楚的")

        // 关键：它仍然计入统计——缺商户名不代表金额不可信
        val summary = StatsCalculator(zone = zone).summarize(
            listOf(f), instant("2026-12-01T00:00:00+08:00"), instant("2026-12-31T23:59:59+08:00")
        )
        assertEquals(500L, summary.expenseCents)
    }

    @Test
    fun `有商户且置信度高就不进待处理`() {
        val f = flow(LegKind.EXPENSE, 3800, "2026-12-02T12:00:00+08:00", merchant = "星巴克")
        assertTrue(Review.reasonsOf(f).isEmpty())
    }

    @Test
    fun `划转不追商户名`() {
        val f = flow(LegKind.TRANSFER, 50000, "2026-12-03T10:00:00+08:00", merchant = null)
        assertTrue(Review.reasonsOf(f).isEmpty(), "内部划转没有对手方，不该催补商户")
    }

    @Test
    fun `方向不明优先于其他原因`() {
        val f = flow(
            LegKind.UNKNOWN, 2000, "2026-12-28T19:00:00+08:00", merchant = null,
            status = FlowStatus.PENDING, direction = Direction.UNKNOWN
        )
        val reasons = Review.reasonsOf(f)
        assertTrue(reasons.contains(ReviewReason.AMBIGUOUS_DIRECTION))
        assertTrue(!reasons.contains(ReviewReason.LOW_CONFIDENCE), "方向不明时不必再叠加低置信度")
    }

    @Test
    fun `划转没有方向，但不该堆在待处理里`() {
        // 划转合并后 direction 恒为 UNKNOWN，这是正常状态，不是“方向不明”
        val f = flow(
            LegKind.TRANSFER, 50000, "2026-12-03T10:00:00+08:00",
            merchant = null, direction = Direction.UNKNOWN
        )
        assertTrue(Review.reasonsOf(f).isEmpty(), "每笔提现都进队列的话，队列就没意义了")
    }

    @Test
    fun `确认过的低置信度记录要出队`() {
        val f = flow(
            LegKind.EXPENSE, 500, "2026-12-09T00:22:00+08:00",
            merchant = "便利店", status = FlowStatus.PENDING, confidence = 0.6
        )
        assertTrue(Review.reasonsOf(f).contains(ReviewReason.LOW_CONFIDENCE))
        val confirmed = f.copy(status = FlowStatus.CONFIRMED)
        assertTrue(Review.reasonsOf(confirmed).isEmpty(), "确认之后不该再被质疑")
    }

    @Test
    fun `标记收支后方向不明必须消失`() {
        // 用户把“方向不明”标成支出：kind 定了，方向就定了，不能还留在队列里
        val unknown = flow(
            LegKind.UNKNOWN, 2000, "2026-12-28T19:00:00+08:00",
            merchant = "便利店", status = FlowStatus.PENDING, direction = Direction.UNKNOWN
        )
        assertTrue(Review.reasonsOf(unknown).contains(ReviewReason.AMBIGUOUS_DIRECTION))

        val fixed = unknown.copy(kind = LegKind.EXPENSE, status = FlowStatus.CONFIRMED, direction = Direction.OUT)
        assertTrue(Review.reasonsOf(fixed).isEmpty(), "闭环：标完收支就该出队")
    }

    // ——— 统计聚合（趋势 / 排行） ———

    @Test
    fun `按日聚合会把没有记录的日子补零`() {
        val flows = listOf(
            flow(LegKind.EXPENSE, 3200, "2026-12-09T12:00:00+08:00", "星巴克"),
            flow(LegKind.EXPENSE, 1800, "2026-12-09T18:00:00+08:00", "瑞幸")
        )
        val series = StatsCalculator(zone = zone).dailyTotals(
            flows, instant("2026-12-08T00:00:00+08:00"), instant("2026-12-11T23:59:59+08:00"), income = false
        )
        assertEquals(4, series.size, "12-08 到 12-11 共四天，缺口要补零")
        assertEquals(0L, series.first().second)
        assertEquals(5000L, series.first { it.first.dayOfMonth == 9 }.second)
    }

    @Test
    fun `退款在支出视图里冲减当天，且不进收入视图`() {
        val original = flow(LegKind.EXPENSE, 3200, "2026-12-09T12:00:00+08:00", "星巴克")
        val refund = flow(LegKind.REFUND, 3200, "2026-12-09T15:00:00+08:00", "星巴克", refundOf = original.id)
        val calc = StatsCalculator(zone = zone)
        val from = instant("2026-12-09T00:00:00+08:00")
        val to = instant("2026-12-09T23:59:59+08:00")

        val expenseDay = calc.dailyTotals(listOf(original, refund), from, to, income = false)
            .first { it.first.dayOfMonth == 9 }.second
        assertEquals(0L, expenseDay, "退干净后当天支出为 0")

        val incomeSeries = calc.dailyTotals(listOf(original, refund), from, to, income = true)
        assertEquals(0L, incomeSeries.first { it.first.dayOfMonth == 9 }.second, "退款不算收入")
    }

    @Test
    fun `商户排行按金额倒序并截断`() {
        val flows = listOf(
            flow(LegKind.EXPENSE, 1000, "2026-12-09T09:00:00+08:00", "A"),
            flow(LegKind.EXPENSE, 5000, "2026-12-09T10:00:00+08:00", "B"),
            flow(LegKind.EXPENSE, 3000, "2026-12-09T11:00:00+08:00", "C"),
            flow(LegKind.EXPENSE, 500, "2026-12-09T12:00:00+08:00", "D")
        )
        val top = StatsCalculator(zone = zone).merchantTotals(
            flows, instant("2026-12-09T00:00:00+08:00"), instant("2026-12-09T23:59:59+08:00"),
            income = false, limit = 3
        )
        assertEquals(3, top.size)
        assertEquals(listOf("B", "C", "A"), top.map { it.category })
    }

    @Test
    fun `收入视图的排行只含收入`() {
        val flows = listOf(
            flow(LegKind.INCOME, 800000, "2026-12-09T09:00:00+08:00", "工资"),
            flow(LegKind.EXPENSE, 5000, "2026-12-09T10:00:00+08:00", "京东")
        )
        val top = StatsCalculator(zone = zone).merchantTotals(
            flows, instant("2026-12-09T00:00:00+08:00"), instant("2026-12-09T23:59:59+08:00"),
            income = true, limit = 5
        )
        assertEquals(1, top.size)
        assertEquals("工资", top.first().category)
    }

    // ——— 周期区间 ———

    @Test
    fun `按月翻页会整月前后移动`() {
        val today = java.time.LocalDate.of(2026, 12, 9)
        val now = PeriodRanges.range(StatPeriod.MONTH, 0, today)
        assertEquals(java.time.LocalDate.of(2026, 12, 1), now.first)
        assertEquals(java.time.LocalDate.of(2026, 12, 31), now.second)

        val prev = PeriodRanges.range(StatPeriod.MONTH, -1, today)
        assertEquals(java.time.LocalDate.of(2026, 11, 1), prev.first)
        assertEquals(java.time.LocalDate.of(2026, 11, 30), prev.second)

        val prev2 = PeriodRanges.range(StatPeriod.MONTH, -2, today)
        assertEquals(java.time.LocalDate.of(2026, 10, 1), prev2.first)
        assertEquals(java.time.LocalDate.of(2026, 10, 31), prev2.second)
    }

    @Test
    fun `按周以周一为起点且翻页跨月正确`() {
        // 2026-12-09 是周三
        val today = java.time.LocalDate.of(2026, 12, 9)
        val now = PeriodRanges.range(StatPeriod.WEEK, 0, today)
        assertEquals(java.time.LocalDate.of(2026, 12, 7), now.first)
        assertEquals(java.time.LocalDate.of(2026, 12, 13), now.second)

        val prev = PeriodRanges.range(StatPeriod.WEEK, -1, today)
        assertEquals(java.time.LocalDate.of(2026, 11, 30), prev.first)
        assertEquals(java.time.LocalDate.of(2026, 12, 6), prev.second)
    }

    @Test
    fun `按年翻页与自定义区间`() {
        val today = java.time.LocalDate.of(2026, 12, 9)
        val year = PeriodRanges.range(StatPeriod.YEAR, -1, today)
        assertEquals(java.time.LocalDate.of(2025, 1, 1), year.first)
        assertEquals(java.time.LocalDate.of(2025, 12, 31), year.second)

        val custom = PeriodRanges.range(
            StatPeriod.CUSTOM, 0, today,
            java.time.LocalDate.of(2026, 3, 5), java.time.LocalDate.of(2026, 4, 20)
        )
        assertEquals(java.time.LocalDate.of(2026, 3, 5), custom.first)
        assertEquals(java.time.LocalDate.of(2026, 4, 20), custom.second)
    }

    @Test
    fun `环比取等长的前一段`() {
        val from = java.time.LocalDate.of(2026, 12, 1)
        val to = java.time.LocalDate.of(2026, 12, 9)
        val prev = PeriodRanges.previous(StatPeriod.CUSTOM, from, to)
        assertEquals(java.time.LocalDate.of(2026, 11, 22), prev.first)
        assertEquals(java.time.LocalDate.of(2026, 11, 30), prev.second, "22~30 正好 9 天，与 12-01~12-09 等长")

        val prevMonth = PeriodRanges.previous(StatPeriod.MONTH, from, java.time.LocalDate.of(2026, 12, 31))
        assertEquals(java.time.LocalDate.of(2026, 11, 1), prevMonth.first)
        assertEquals(java.time.LocalDate.of(2026, 11, 30), prevMonth.second)
    }

    @Test
    fun `滚轮跳转偏移换算`() {
        val today = java.time.LocalDate.of(2026, 12, 9)

        assertEquals(-2, PeriodRanges.offsetFor(StatPeriod.MONTH, today, java.time.LocalDate.of(2026, 10, 1)))
        assertEquals(0, PeriodRanges.offsetFor(StatPeriod.MONTH, today, java.time.LocalDate.of(2026, 12, 31)))
        assertEquals(1, PeriodRanges.offsetFor(StatPeriod.MONTH, today, java.time.LocalDate.of(2027, 1, 15)))

        assertEquals(-1, PeriodRanges.offsetFor(StatPeriod.YEAR, today, java.time.LocalDate.of(2025, 6, 1)))
        assertEquals(0, PeriodRanges.offsetFor(StatPeriod.YEAR, today, java.time.LocalDate.of(2026, 1, 1)))

        // 2026-12-09 是周三；12-02 所在周为上一周
        assertEquals(-1, PeriodRanges.offsetFor(StatPeriod.WEEK, today, java.time.LocalDate.of(2026, 12, 2)))
        assertEquals(-2, PeriodRanges.offsetFor(StatPeriod.WEEK, today, java.time.LocalDate.of(2026, 11, 25)))
        assertEquals(0, PeriodRanges.offsetFor(StatPeriod.WEEK, today, java.time.LocalDate.of(2026, 12, 13)))
    }

    @Test
    fun `周一起点计算`() {
        assertEquals(java.time.LocalDate.of(2026, 12, 7), PeriodRanges.mondayOf(java.time.LocalDate.of(2026, 12, 9)))
        assertEquals(java.time.LocalDate.of(2026, 12, 7), PeriodRanges.mondayOf(java.time.LocalDate.of(2026, 12, 7)))
        assertEquals(java.time.LocalDate.of(2026, 12, 7), PeriodRanges.mondayOf(java.time.LocalDate.of(2026, 12, 13)))
    }
}
