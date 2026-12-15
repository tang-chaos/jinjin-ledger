package org.flowledger.ledger

import org.flowledger.merge.Flow
import org.flowledger.merge.Leg
import org.flowledger.parse.Channel
import org.flowledger.parse.Direction
import org.flowledger.parse.LegKind

/** 账户。同一个「渠道 + 卡尾号」对应一个账户。 */
data class Account(
    val id: Long,
    val name: String,
    val channel: Channel,
    val cardTail: String?,
    val type: AccountType
)

enum class AccountType { DEBIT, CREDIT, WALLET, CASH, INVESTMENT, OTHER }

/** 余额快照。对账的锚点：用户登记的「此刻真实余额」。 */
data class BalanceSnapshot(
    val accountId: Long,
    val balanceCents: Long,
    val at: java.time.Instant,
    val source: SnapshotSource = SnapshotSource.MANUAL
)

enum class SnapshotSource { MANUAL, NOTICE, IMPORT }

/** 分类。两级足够：一级决定报表口径，二级决定细节。 */
data class Category(val id: Long, val name: String, val parentId: Long? = null, val kind: CategoryKind)

enum class CategoryKind { EXPENSE, INCOME }

/**
 * 单笔的分类结果。
 *
 * [fromMemory] 表示来自「用户上次手动改过这个商户」的记忆，
 * 其优先级高于关键词规则——用户改过一次，就不该再被规则改回去。
 */
data class Classification(val category: String, val rule: String, val fromMemory: Boolean = false)

/** 关键词分类规则。一条规则 = 一组关键词命中即归某类。 */
data class CategoryRule(
    val category: String,
    val keywords: List<String>,
    val kind: CategoryKind = CategoryKind.EXPENSE,
    val weight: Int = 10,
    /** 一票否决：命中这些词时，本规则不生效。 */
    val excludes: List<String> = emptyList()
)

/**
 * 分类器。
 *
 * 顺序：用户记忆 → 强规则 → 弱规则 → 兜底「其他」。
 * 刻意不用机器学习：规则可解释、可被用户直接改，冷启动也不会乱猜。
 */
class CategoryClassifier(
    private val rules: List<CategoryRule> = defaultRules(),
    private val memory: Map<String, Classification> = emptyMap()
) {

    fun classify(flow: Flow): Classification {
        val merchant = flow.merchant
        if (merchant != null) {
            memory[normalize(merchant)]?.let { return it }
        }

        val text = buildString {
            append(merchant ?: "")
            append(' ')
            flow.legs.forEach { append(it.merchant ?: "").append(' ') }
        }

        val kind = when (flow.kind) {
            LegKind.INCOME, LegKind.REFUND -> CategoryKind.INCOME
            else -> CategoryKind.EXPENSE
        }

        var best: Pair<CategoryRule, Int>? = null
        for (rule in rules) {
            if (rule.kind != kind) continue
            if (rule.excludes.any { text.contains(it) }) continue
            val hits = rule.keywords.count { text.contains(it) }
            if (hits == 0) continue
            val score = rule.weight + hits * 2
            if (best == null || score > best.second) best = rule to score
        }

        return best?.let { Classification(it.first.category, "关键词:${it.first.keywords.first()}") }
            ?: Classification(
                if (kind == CategoryKind.INCOME) "其他收入" else "其他支出",
                "兜底"
            )
    }

    private fun normalize(s: String) = s.replace(Regex("\\s+"), "").lowercase()

    companion object {
        fun defaultRules(): List<CategoryRule> = listOf(
            CategoryRule("餐饮", listOf("餐饮", "餐厅", "咖啡", "星巴克", "瑞幸", "麦当劳", "肯德基", "沙县", "面馆", "火锅", "烧烤"), weight = 14),
            // 「外卖」在购物里是一票否决词，防止「美团外卖」被归到购物
            CategoryRule("餐饮", listOf("外卖", "美团", "饿了么"), weight = 12, excludes = listOf("超市")),
            CategoryRule("交通", listOf("地铁", "公交", "打车", "滴滴", "出租车", "高铁", "火车", "机票", "加油", "停车", "高速"), weight = 14),
            CategoryRule("购物", listOf("超市", "便利店", "淘宝", "天猫", "京东", "拼多多", "商场", "百货", "优衣库"), weight = 12),
            CategoryRule("居住", listOf("房租", "物业", "水费", "电费", "燃气", "宽带", "话费", "移动", "联通", "电信"), weight = 14),
            CategoryRule("医疗", listOf("医院", "药房", "药店", "诊所", "体检", "挂号"), weight = 14),
            CategoryRule("娱乐", listOf("电影", "影城", "KTV", "游戏", "视频会员", "健身", "旅游", "酒店"), weight = 12),
            CategoryRule("金融费用", listOf("手续费", "服务费", "年费", "利息", "违约金"), weight = 16),
            CategoryRule("工资", listOf("工资", "薪资", "代发"), kind = CategoryKind.INCOME, weight = 18),
            CategoryRule("收款", listOf("收款", "到账", "入账"), kind = CategoryKind.INCOME, weight = 12),
            CategoryRule("退款", listOf("退款", "冲正", "退回"), kind = CategoryKind.INCOME, weight = 18)
        )
    }
}

/** 统计口径。 */
enum class StatsBasis {
    /** 现金流口径：所有计入统计的 flow，包含费用与退款。 */
    CASH_FLOW,

    /** 消费口径：只算支出与费用，退款冲减。 */
    CONSUMPTION
}

data class CategorySlice(val category: String, val amountCents: Long, val count: Int)

data class PeriodSummary(
    val from: java.time.Instant,
    val to: java.time.Instant,
    val incomeCents: Long,
    val expenseCents: Long,
    val transferCents: Long,
    val refundCents: Long,
    val categories: List<CategorySlice>,
    val dailyNet: List<Pair<java.time.LocalDate, Long>>,
    val flowCount: Int,
    val excludedCount: Int,
    val pendingCount: Int
) {
    val netCents: Long get() = incomeCents - expenseCents
}

/**
 * 统计。
 *
 * 「组合」是这里最容易错的地方：划转（提现/还款）绝不能进收入或支出，
 * 否则一个月内来回搬几次钱，收支就翻好几倍。
 */
class StatsCalculator(
    private val classifier: CategoryClassifier = CategoryClassifier(),
    val zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
) {

    fun summarize(
        flows: List<Flow>,
        from: java.time.Instant,
        to: java.time.Instant,
        basis: StatsBasis = StatsBasis.CASH_FLOW,
        includePending: Boolean = false
    ): PeriodSummary {
        var income = 0L
        var expense = 0L
        var transfer = 0L
        var refund = 0L
        var excluded = 0
        var pending = 0
        val byCategory = linkedMapOf<String, Long>()
        val countByCategory = linkedMapOf<String, Int>()
        val daily = sortedMapOf<java.time.LocalDate, Long>()

        for (flow in flows) {
            if (flow.occurredAt.isBefore(from) || flow.occurredAt.isAfter(to)) continue
            if (flow.status == org.flowledger.merge.FlowStatus.PENDING) {
                pending++
                if (!includePending) continue
            }
            if (!flow.countedInStats) {
                if (flow.kind == LegKind.TRANSFER) {
                    transfer += flow.amountCents
                } else {
                    excluded++
                }
                continue
            }

            val day = flow.occurredAt.atZone(zone).toLocalDate()
            when (flow.kind) {
                LegKind.INCOME -> {
                    income += flow.amountCents
                    daily.merge(day, flow.amountCents, Long::plus)
                }
                LegKind.EXPENSE, LegKind.FEE -> {
                    expense += flow.amountCents
                    daily.merge(day, -flow.amountCents, Long::plus)
                    if (basis == StatsBasis.CASH_FLOW || flow.kind == LegKind.EXPENSE) {
                        record(byCategory, countByCategory, classifier.classify(flow).category, flow.amountCents)
                    }
                }
                LegKind.REFUND -> {
                    refund += flow.amountCents
                    expense -= flow.amountCents
                    daily.merge(day, flow.amountCents, Long::plus)
                    // 退款冲减原分类，而不是新增一个「退款」类别
                    val original = flows.firstOrNull { it.id == flow.refundOfFlowId }
                    val category = original?.let { classifier.classify(it).category } ?: "退款"
                    record(byCategory, countByCategory, category, -flow.amountCents)
                }
                else -> Unit
            }
        }

        val slices = byCategory.entries
            .map { CategorySlice(it.key, it.value, countByCategory[it.key] ?: 0) }
            .sortedByDescending { it.amountCents }

        return PeriodSummary(
            from = from,
            to = to,
            incomeCents = income,
            expenseCents = expense,
            transferCents = transfer,
            refundCents = refund,
            categories = slices,
            dailyNet = daily.toList(),
            flowCount = flows.count { !it.occurredAt.isBefore(from) && !it.occurredAt.isAfter(to) },
            excludedCount = excluded,
            pendingCount = pending
        )
    }

    /** 供聚合扩展函数复用的分类结果。 */
    fun categoryOf(flow: Flow): String = classifier.classify(flow).category

    private fun record(byCategory: MutableMap<String, Long>, counts: MutableMap<String, Int>, category: String, delta: Long) {
        byCategory.merge(category, delta, Long::plus)
        counts.merge(category, 1, Int::plus)
    }
}

/** 对账结果。 */
data class ReconcileGap(
    val accountId: Long,
    val recordedDeltaCents: Long,
    val snapshotDeltaCents: Long,
    val gapCents: Long,
    val from: java.time.Instant,
    val to: java.time.Instant,
    /** 金额恰好等于差额的流水，最可能是被重复记录的那一笔。 */
    val sameAmountFlows: List<Flow>,
    /** 差额能否由两笔流水之和解释。 */
    val pairCandidates: List<Pair<Flow, Flow>>,
    val message: String
) {
    val isBalanced: Boolean get() = gapCents == 0L
}

/**
 * 对账：用「用户登记的真实余额」去校验流水。
 *
 * 这是自动记账产品的诚实底线：承认会漏，并且能告诉用户漏了多少。
 * 只靠流水自己算「我这个月花了多少」是不可信的，因为漏记是静默的。
 */
class Reconciler {

    fun reconcile(
        accountId: Long,
        flows: List<Flow>,
        previous: BalanceSnapshot,
        current: BalanceSnapshot
    ): ReconcileGap {
        val inWindow = flows.filter {
            it.occurredAt.isAfter(previous.at) && !it.occurredAt.isAfter(current.at)
        }

        var recorded = 0L
        for (flow in inWindow) {
            when (flow.kind) {
                LegKind.INCOME -> recorded += flow.amountCents
                LegKind.EXPENSE, LegKind.FEE -> recorded -= flow.amountCents
                LegKind.REFUND -> recorded += flow.amountCents
                LegKind.TRANSFER -> Unit // 划转不改变账户总额，但会改变单账户余额；见下
                LegKind.UNKNOWN -> Unit
            }
        }

        val snapshotDelta = current.balanceCents - previous.balanceCents
        val gap = snapshotDelta - recorded

        val counted = inWindow.filter { it.countedInStats }
        val sameAmount = counted.filter { it.amountCents == kotlin.math.abs(gap) }
        val pairs = mutableListOf<Pair<Flow, Flow>>()
        if (gap != 0L && sameAmount.isEmpty()) {
            for (i in counted.indices) {
                for (j in i + 1 until counted.size) {
                    if (counted[i].amountCents + counted[j].amountCents == kotlin.math.abs(gap)) {
                        pairs += counted[i] to counted[j]
                    }
                }
            }
        }

        val message = when {
            gap == 0L -> "对账一致，账本和真实余额对得上"
            gap > 0 -> "账面比现实少 ${format(gap)}。常见原因：多记了一笔支出，或漏记了一笔收入"
            else -> "账面比现实多 ${format(-gap)}。常见原因：漏记了一笔支出，或多记了一笔收入"
        }

        return ReconcileGap(
            accountId = accountId,
            recordedDeltaCents = recorded,
            snapshotDeltaCents = snapshotDelta,
            gapCents = gap,
            from = previous.at,
            to = current.at,
            sameAmountFlows = sameAmount,
            pairCandidates = pairs,
            message = message
        )
    }

    private fun format(cents: Long): String = "¥%d.%02d".format(cents / 100, cents % 100)
}

/** 提醒。 */
enum class AlertType { DUPLICATE_CHARGE, LARGE_AMOUNT, SUBSCRIPTION_RENEWAL, RECONCILE_GAP }

data class Alert(
    val type: AlertType,
    val severity: Severity,
    val title: String,
    val detail: String,
    val flowIds: List<Long>
) {
    enum class Severity { INFO, WARN, CRITICAL }
}

/**
 * 异常检测。
 *
 * 只做三件确定性高的事，不做「猜你可能被坑了」的玄学：
 *   1. 同商户同金额 24 小时内出现在多笔（重复扣款/被扫两次）
 *   2. 单笔超过阈值（默认 500 元）
 *   3. 同商户同金额按 28–33 天周期重复（订阅续费）
 */
class AlertDetector(
    private val largeAmountCents: Long = 50_000,
    /**
     * 重复扣款的判定窗口。
     *
     * 默认 1 小时，而不是 24 小时：同一天中午和晚上在同一家店吃同价的饭是常态，
     * 而真正的「被扫两次」几乎都发生在几分钟内。窗口开太大会把正常消费报成异常。
     */
    private val duplicateWindowHours: Long = 1
) {

    fun detect(flows: List<Flow>): List<Alert> {
        val alerts = mutableListOf<Alert>()
        val counted = flows.filter { it.countedInStats && it.status == org.flowledger.merge.FlowStatus.CONFIRMED }

        // 重复扣款
        val byKey = counted.filter { it.kind == LegKind.EXPENSE }
            .groupBy { "${it.merchant ?: "-"}|${it.amountCents}" }
        for ((key, group) in byKey) {
            val sorted = group.sortedBy { it.occurredAt }
            for (i in 1 until sorted.size) {
                val gapHours = java.time.Duration.between(sorted[i - 1].occurredAt, sorted[i].occurredAt).toHours()
                if (gapHours in 0..duplicateWindowHours) {
                    val merchant = key.substringBefore('|')
                    alerts += Alert(
                        AlertType.DUPLICATE_CHARGE,
                        Alert.Severity.WARN,
                        "可能重复扣款",
                        "${merchant} 在 ${gapHours} 小时内出现两笔相同金额（${format(sorted[i].amountCents)}）",
                        listOf(sorted[i - 1].id, sorted[i].id)
                    )
                    break
                }
            }
        }

        // 大额
        for (flow in counted) {
            if (flow.amountCents >= largeAmountCents && (flow.kind == LegKind.EXPENSE || flow.kind == LegKind.FEE)) {
                alerts += Alert(
                    AlertType.LARGE_AMOUNT,
                    Alert.Severity.INFO,
                    "大额支出",
                    "${flow.merchant ?: "未知商户"} ${format(flow.amountCents)}",
                    listOf(flow.id)
                )
            }
        }

        // 订阅续费
        val byMerchant = counted.filter { it.kind == LegKind.EXPENSE && it.merchant != null }
            .groupBy { it.merchant!! }
        for ((merchant, group) in byMerchant) {
            val sameAmount = group.groupBy { it.amountCents }.values.maxByOrNull { it.size } ?: continue
            if (sameAmount.size < 2) continue
            val sorted = sameAmount.sortedBy { it.occurredAt }
            val gaps = (1 until sorted.size).map {
                java.time.Duration.between(sorted[it - 1].occurredAt, sorted[it].occurredAt).toDays()
            }
            if (gaps.all { it in 28..33 }) {
                alerts += Alert(
                    AlertType.SUBSCRIPTION_RENEWAL,
                    Alert.Severity.INFO,
                    "疑似订阅自动续费",
                    "$merchant 每月 ${format(sameAmount.first().amountCents)}，已连续 ${sorted.size} 期",
                    sorted.map { it.id }
                )
            }
        }

        return alerts
    }

    private fun format(cents: Long): String = "¥%d.%02d".format(cents / 100, cents % 100)
}

/**
 * 待处理原因。
 *
 * 「是不是一笔、多少钱、哪个方向」和「花在哪儿」是两件事：
 * 前者拿不准，金额就不可信；后者缺失，金额仍然可信，只是需要人补一句商户名。
 * 早先把两者混成一个「待确认」，导致未识别商户的记录直接被算进统计、无人过问。
 */
enum class ReviewReason {
    /** 方向或语义判不出来——金额可信度存疑。 */
    AMBIGUOUS_DIRECTION,

    /** 判出来了但证据薄弱。 */
    LOW_CONFIDENCE,

    /** 金额与方向都清楚，只是不知道花在哪儿。 */
    NO_MERCHANT
}

object Review {

    /**
     * 待处理原因。
     *
     * 判定只看**语义**（kind），不看 direction 字段：
     *   - 语义一旦确定，方向就跟着定了（支出必然出账、收入必然进账），再问方向没有意义；
     *   - 划转没有方向可言，`direction` 恒为 UNKNOWN，但它是完全正常的记录。
     * 早先按 `direction == UNKNOWN` 判定，导致**每一笔提现都堆在待处理里**，而且
     * 「方向不明」的记录点「确认」也没用——kind 仍是 UNKNOWN，永远出不了队列。
     */
    fun reasonsOf(flow: Flow): List<ReviewReason> {
        val reasons = mutableListOf<ReviewReason>()

        if (flow.kind == LegKind.UNKNOWN) {
            reasons += ReviewReason.AMBIGUOUS_DIRECTION
        } else if (flow.status != org.flowledger.merge.FlowStatus.CONFIRMED && flow.confidence < 0.85) {
            // 用户确认过的记录不再质疑它的置信度
            reasons += ReviewReason.LOW_CONFIDENCE
        }

        // 划转没有对手方，不追商户名
        if (flow.merchant.isNullOrBlank() &&
            flow.kind != LegKind.TRANSFER &&
            flow.kind != LegKind.UNKNOWN
        ) {
            reasons += ReviewReason.NO_MERCHANT
        }
        return reasons
    }

    fun needsAttention(flow: Flow): Boolean = reasonsOf(flow).isNotEmpty()

    fun label(reason: ReviewReason): String = when (reason) {
        ReviewReason.AMBIGUOUS_DIRECTION -> "方向不明"
        ReviewReason.LOW_CONFIDENCE -> "证据不足"
        ReviewReason.NO_MERCHANT -> "缺商户名"
    }
}

/**
 * 统计口径下的资金流筛选。
 *
 * 收入视图只认 `INCOME`；支出视图认 `EXPENSE` / `FEE`，并由 `REFUND` 冲减。
 * 退款不重复出现在收入视图里——它本来就是把支出退回来。
 */
object FlowFilter {

    fun counted(flows: List<Flow>, from: java.time.Instant, to: java.time.Instant, income: Boolean): List<Flow> =
        flows.filter { flow ->
            !flow.occurredAt.isBefore(from) && !flow.occurredAt.isAfter(to) &&
                flow.status == org.flowledger.merge.FlowStatus.CONFIRMED &&
                flow.countedInStats &&
                if (income) {
                    flow.kind == LegKind.INCOME
                } else {
                    flow.kind == LegKind.EXPENSE || flow.kind == LegKind.FEE || flow.kind == LegKind.REFUND
                }
        }

    /** 单笔对总额的贡献：支出为正、退款为负。 */
    fun signed(flow: Flow): Long = when (flow.kind) {
        LegKind.REFUND -> -flow.amountCents
        else -> flow.amountCents
    }
}

/** 按日聚合，供趋势图使用。日期缺口会补 0，折线才连续。 */
fun StatsCalculator.dailyTotals(
    flows: List<Flow>,
    from: java.time.Instant,
    to: java.time.Instant,
    income: Boolean
): List<Pair<java.time.LocalDate, Long>> {
    val picked = FlowFilter.counted(flows, from, to, income)
    val byDay = HashMap<java.time.LocalDate, Long>()
    for (flow in picked) {
        val day = flow.occurredAt.atZone(zone).toLocalDate()
        byDay.merge(day, FlowFilter.signed(flow), Long::plus)
    }
    val start = from.atZone(zone).toLocalDate()
    val end = to.atZone(zone).toLocalDate()
    val out = mutableListOf<Pair<java.time.LocalDate, Long>>()
    var cursor = start
    while (!cursor.isAfter(end)) {
        out += cursor to (byDay[cursor] ?: 0L)
        cursor = cursor.plusDays(1)
    }
    return out
}

/** 分类排行。 */
fun StatsCalculator.categoryTotals(
    flows: List<Flow>,
    from: java.time.Instant,
    to: java.time.Instant,
    income: Boolean
): List<CategorySlice> {
    val picked = FlowFilter.counted(flows, from, to, income)
    val amounts = LinkedHashMap<String, Long>()
    val counts = HashMap<String, Int>()
    for (flow in picked) {
        val slice = categoryOf(flow)
        amounts.merge(slice, FlowFilter.signed(flow), Long::plus)
        counts.merge(slice, 1, Int::plus)
    }
    return amounts.entries
        .filter { it.value > 0 }
        .map { CategorySlice(it.key, it.value, counts[it.key] ?: 0) }
        .sortedByDescending { it.amountCents }
}

/** 商户排行（收入视图即「来源排行」）。 */
fun StatsCalculator.merchantTotals(
    flows: List<Flow>,
    from: java.time.Instant,
    to: java.time.Instant,
    income: Boolean,
    limit: Int = 5
): List<CategorySlice> {
    val picked = FlowFilter.counted(flows, from, to, income)
    val amounts = LinkedHashMap<String, Long>()
    val counts = HashMap<String, Int>()
    for (flow in picked) {
        val name = flow.merchant?.takeIf { it.isNotBlank() } ?: "未识别"
        amounts.merge(name, FlowFilter.signed(flow), Long::plus)
        counts.merge(name, 1, Int::plus)
    }
    return amounts.entries
        .filter { it.value > 0 }
        .map { CategorySlice(it.key, it.value, counts[it.key] ?: 0) }
        .sortedByDescending { it.amountCents }
        .take(limit)
}


/** 统计周期。 */
enum class StatPeriod { WEEK, MONTH, YEAR, CUSTOM }

/**
 * 周期区间的计算。
 *
 * 这段逻辑出过两次问题（翻页偏移没生效、切换口径后区间不变），
 * 都是纯算术，却没有测试兜着。现在收进核心层，用测试锁死行为。
 */
object PeriodRanges {

    /**
     * @param offset 相对当期的偏移，0 为当期，-1 为上一期。
     * @param today  以哪一天为“今天”，测试时可以固定。
     */
    fun range(
        period: StatPeriod,
        offset: Int = 0,
        today: java.time.LocalDate,
        customFrom: java.time.LocalDate? = null,
        customTo: java.time.LocalDate? = null
    ): Pair<java.time.LocalDate, java.time.LocalDate> = when (period) {
        StatPeriod.WEEK -> {
            // 周一为一周之始
            val monday = today.minusDays((today.dayOfWeek.value - 1).toLong()).plusWeeks(offset.toLong())
            monday to monday.plusDays(6)
        }
        StatPeriod.MONTH -> {
            val first = today.withDayOfMonth(1).plusMonths(offset.toLong())
            first to first.plusMonths(1).minusDays(1)
        }
        StatPeriod.YEAR -> {
            val year = today.year + offset
            java.time.LocalDate.of(year, 1, 1) to java.time.LocalDate.of(year, 12, 31)
        }
        StatPeriod.CUSTOM -> (customFrom ?: today.withDayOfMonth(1)) to (customTo ?: today)
    }

    /**
     * 给定目标日期，算出相对当期的偏移页数。
     *
     * 用于「滚轮直接跳到某个月/某一年」：箭头一期一期翻太慢。
     * 未来方向返回正数，调用方自行决定是否允许。
     */
    fun offsetFor(
        period: StatPeriod,
        today: java.time.LocalDate,
        target: java.time.LocalDate
    ): Int = when (period) {
        StatPeriod.WEEK -> {
            val todayMonday = today.minusDays((today.dayOfWeek.value - 1).toLong())
            val targetMonday = target.minusDays((target.dayOfWeek.value - 1).toLong())
            java.time.temporal.ChronoUnit.WEEKS.between(todayMonday, targetMonday).toInt()
        }
        StatPeriod.MONTH ->
            java.time.temporal.ChronoUnit.MONTHS
                .between(today.withDayOfMonth(1), target.withDayOfMonth(1)).toInt()

        StatPeriod.YEAR -> target.year - today.year
        StatPeriod.CUSTOM -> 0
    }

    /** 某一周的第一天（周一）。供周选择器生成选项。 */
    fun mondayOf(date: java.time.LocalDate): java.time.LocalDate =
        date.minusDays((date.dayOfWeek.value - 1).toLong())

    /** 上一期：用于环比。自定义区间取等长的前一段。 */
    fun previous(
        period: StatPeriod,
        from: java.time.LocalDate,
        to: java.time.LocalDate
    ): Pair<java.time.LocalDate, java.time.LocalDate> = when (period) {
        StatPeriod.WEEK -> from.minusDays(7) to to.minusDays(7)
        StatPeriod.MONTH -> from.minusMonths(1) to from.minusDays(1)
        StatPeriod.YEAR -> from.minusYears(1) to to.minusYears(1)
        StatPeriod.CUSTOM -> {
            val span = java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1
            val prevEnd = from.minusDays(1)
            prevEnd.minusDays(span - 1) to prevEnd
        }
    }
}
