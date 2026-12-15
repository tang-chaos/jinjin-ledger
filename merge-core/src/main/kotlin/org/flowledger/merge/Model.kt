package org.flowledger.merge

import org.flowledger.parse.Channel
import org.flowledger.parse.Direction
import org.flowledger.parse.LegKind
import org.flowledger.parse.ParsedLeg
import org.flowledger.parse.TransferSubtype
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

/** 凭证在归并结果里的角色。 */
/**
 * 一条凭证痕迹。
 *
 * 与 [ParsedLeg] 的区别：这里加上了归并需要的关联键（原始哈希、商户规范化名、外部交易号）。
 */
data class Leg(
    val noticeId: String,
    val channel: Channel,
    val amountCents: Long,
    val direction: Direction,
    val kind: LegKind,
    val merchant: String?,
    val cardTail: String?,
    val occurredAt: Instant,
    val confidence: Double,
    val transferSubtype: TransferSubtype = TransferSubtype.NONE,
    val externalId: String? = null,
    val zone: ZoneId = ZoneId.systemDefault()
) {

    /** 商户规范化名，用于跨渠道判断「是不是同一家」。 */
    val merchantKey: String? get() = merchant?.let(::normalizeMerchant)

    /**
     * 同源幂等键。
     *
     * 含 noticeId 而不是纯内容哈希：收款场景下「同一分钟两笔 1.00 元」是真实存在的
     * （两个顾客先后扫码），纯内容哈希会把第二笔当成重复丢掉。
     * 采集层负责保证 noticeId 对应「同一条通知」——Android 的通知 key 天然满足。
     */
    val rawHash: String get() = sha256("$noticeId|$channel|$amountCents|$direction|${merchantKey ?: ""}")

    /**
     * 内容指纹：仅用于「5 秒内完全同内容」的重复投递兜底
     * （例如服务重启后同一条通知被重新解析一次）。
     */
    val contentKey: String
        get() {
            val minute = occurredAt.epochSecond / 60
            val date = occurredAt.atZone(zone).toLocalDate()
            // 必须带上卡尾号：同一分钟、同一商户、同一金额但不同卡的两笔消费是真实存在的
            return sha256("$channel|$amountCents|$direction|${merchantKey ?: ""}|${cardTail ?: ""}|$date|$minute")
        }

    companion object {
        fun from(leg: ParsedLeg, zone: ZoneId = ZoneId.systemDefault()): Leg = Leg(
            noticeId = leg.noticeId,
            channel = leg.channel,
            amountCents = leg.amountCents,
            direction = leg.direction,
            kind = leg.kind,
            merchant = leg.merchant,
            cardTail = leg.cardTail,
            occurredAt = leg.occurredAt,
            confidence = leg.confidence,
            transferSubtype = leg.transferSubtype,
            zone = zone
        )

        fun sha256(input: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}

/** 商户名规范化：去掉空白与常见后缀，只用于比较，不改展示值。 */
fun normalizeMerchant(raw: String): String {
    var s = raw.trim()
        .replace(Regex("\\s+"), "")
        .replace("（", "(").replace("）", ")")
    for (suffix in listOf("有限公司", "股份有限公司", "分店", "旗舰店", "门店")) {
        if (s.endsWith(suffix)) s = s.removeSuffix(suffix)
    }
    return s
}

/** 一次资金流动。用户看到的「一笔」就是它。 */
data class Flow(
    val id: Long,
    val kind: LegKind,
    val amountCents: Long,
    val direction: Direction,
    val occurredAt: Instant,
    val merchant: String?,
    val cardTail: String?,
    val legs: List<Leg>,
    val status: FlowStatus,
    val confidence: Double,
    val refundOfFlowId: Long? = null,
    val note: String? = null
) {
    /** 是否计入收支统计。划转只改变账户分布，不属于收入也不是支出。 */
    val countedInStats: Boolean
        get() = when (kind) {
            LegKind.EXPENSE, LegKind.INCOME, LegKind.FEE, LegKind.REFUND -> true
            else -> false
        }

    val channels: Set<Channel> get() = legs.map { it.channel }.toSet()

    /** 主凭证：记录这笔钱「花在哪儿」的那条。 */
    val originLeg: Leg get() = legs.firstOrNull { it.channel != Channel.BANK } ?: legs.first()

    /** 结算凭证：银行侧的扣款/到账痕迹，不重复计入金额。 */
    val settlementLegs: List<Leg> get() = if (legs.size <= 1) emptyList() else legs.filter { it.channel == Channel.BANK }

    /** 是否有多个渠道互相印证。 */
    val isCorroborated: Boolean get() = channels.size >= 2
}

enum class FlowStatus { CONFIRMED, PENDING }

data class Discarded(val leg: Leg, val reason: String)

data class MergeStats(
    val inputLegs: Int,
    val flows: Int,
    val discarded: Int,
    val crossChannelMerged: Int,
    val transferPairs: Int,
    val refundsLinked: Int,
    val pending: Int
) {
    /** 被归并掉的凭证占比。这个数越高，说明「防重复」越称职。 */
    val mergeRate: Double
        get() = if (inputLegs == 0) 0.0 else (inputLegs - flows - discarded).toDouble() / inputLegs
}

data class MergeReport(
    val flows: List<Flow>,
    val discarded: List<Discarded>,
    val stats: MergeStats
) {
    fun statsTotals(): Pair<Long, Long> {
        var income = 0L
        var expense = 0L
        for (f in flows) {
            if (!f.countedInStats) continue
            when (f.kind) {
                LegKind.INCOME -> income += f.amountCents
                LegKind.EXPENSE, LegKind.FEE -> expense += f.amountCents
                LegKind.REFUND -> expense -= f.amountCents
                else -> Unit
            }
        }
        return income to expense
    }
}

data class MergeConfig(
    /** 同渠道（通知 + 读屏）合并窗口。 */
    val sameChannelWindowSeconds: Long = 60,
    /** 跨渠道（支付通知 + 银行短信）合并窗口。 */
    val crossChannelWindowSeconds: Long = 180,
    /** 划转配对窗口（提现到账通常几分钟内）。 */
    val transferPairWindowHours: Long = 6,
    /** 退款可关联的最长回溯天数。 */
    val refundWindowDays: Long = 90,
    /** 内容完全相同且间隔不超过这么多秒，视为重复投递。 */
    val contentDedupeSeconds: Long = 5
)
