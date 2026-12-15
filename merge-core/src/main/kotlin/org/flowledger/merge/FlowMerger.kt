package org.flowledger.merge

import org.flowledger.parse.Channel
import org.flowledger.parse.Direction
import org.flowledger.parse.LegKind
import org.flowledger.parse.TransferSubtype
import java.time.Duration
import java.time.Instant

/**
 * 归并引擎：把多条凭证（leg）归并成一次资金流动（flow）。
 *
 * 它解决的不是「防止同一事件被重复采集」，而是「防止同一次资金流动被多渠道分别计数」。
 * 两者差一个数量级：
 *   - 前者：微信通知 + 微信读屏 = 2 条 → 合 1 条（60 秒窗口就够）
 *   - 后者：微信支付 100 元 + 招行扣款短信 100 元 → 只能算 1 笔支出（需要跨渠道配对）
 *
 * 判定顺序（不可调换）：
 *   A 同源幂等 → B 同渠道短窗 → C 划转反向配对 → D 跨渠道同向配对 → E 退款关联
 *
 * 为什么 C 必须在 D 之前：
 *   「收款 100 元（10:00）→ 提现 100 元（10:05）→ 银行卡到账 100 元（10:06）」这个序列里，
 *   如果先做跨渠道同向配对，银行到账会被并进「收款」那条，提现就成了孤立划转，
 *   收入看着对（100），但账户分布全错。
 *   先做反向配对，银行到账会正确地并进「提现」，收款保持独立。
 */
class FlowMerger(private val config: MergeConfig = MergeConfig()) {

    fun merge(legs: List<Leg>): MergeReport {
        val builders = mutableListOf<FlowBuilder>()
        val discarded = mutableListOf<Discarded>()
        val seenNotice = mutableSetOf<String>()
        val lastSeenContent = mutableMapOf<String, Instant>()
        var crossMerged = 0
        var transferPairs = 0
        var nextId = 1L

        for (leg in legs.sortedWith(compareBy({ it.occurredAt }, { it.noticeId }))) {

            // A. 同源幂等
            if (!seenNotice.add(leg.rawHash)) {
                discarded += Discarded(leg, "同一通知重复投递")
                continue
            }
            val previous = lastSeenContent[leg.contentKey]
            if (previous != null &&
                Duration.between(previous, leg.occurredAt).abs().seconds <= config.contentDedupeSeconds
            ) {
                discarded += Discarded(leg, "内容相同且间隔 ≤ ${config.contentDedupeSeconds} 秒，视为重复投递")
                continue
            }
            lastSeenContent[leg.contentKey] = leg.occurredAt

            // B. 同渠道短窗（通知 + 读屏拿到同一笔，读屏可能补上商户名）
            val sameChannel = builders.firstOrNull { acceptsSameChannel(it, leg) }
            if (sameChannel != null) {
                sameChannel.attach(leg)
                continue
            }

            // C. 划转反向配对（提现/充值：钱包侧与银行侧方向相反）
            val transferPair = builders.firstOrNull { acceptsTransferPair(it, leg) }
            if (transferPair != null) {
                transferPair.attach(leg)
                transferPairs++
                continue
            }

            // D. 跨渠道同向配对（微信/支付宝支付 + 银行扣款短信）
            val crossChannel = builders.firstOrNull { acceptsCrossChannelSameDirection(it, leg) }
            if (crossChannel != null) {
                crossChannel.attach(leg)
                crossMerged++
                continue
            }

            builders += FlowBuilder(nextId++, leg)
        }

        // E. 退款关联原交易
        var refundsLinked = 0
        for (builder in builders) {
            if (builder.kind != LegKind.REFUND) continue
            val target = builders.firstOrNull { candidate ->
                candidate !== builder &&
                    candidate.kind == LegKind.EXPENSE &&
                    candidate.amountCents == builder.amountCents &&
                    candidate.merchantKey != null &&
                    candidate.merchantKey == builder.merchantKey &&
                    !builder.occurredAt.isBefore(candidate.occurredAt) &&
                    Duration.between(candidate.occurredAt, builder.occurredAt).toDays() <= config.refundWindowDays
            }
            if (target != null) {
                builder.refundOfId = target.id
                refundsLinked++
            } else {
                builder.note = "未关联到原交易"
            }
        }

        val flows = builders.map { it.toFlow() }
        return MergeReport(
            flows = flows,
            discarded = discarded,
            stats = MergeStats(
                inputLegs = legs.size,
                flows = flows.size,
                discarded = discarded.size,
                crossChannelMerged = crossMerged,
                transferPairs = transferPairs,
                refundsLinked = refundsLinked,
                pending = flows.count { it.status == FlowStatus.PENDING }
            )
        )
    }

    // ——— 判定 ———

    private fun acceptsSameChannel(builder: FlowBuilder, leg: Leg): Boolean {
        if (leg.channel !in builder.channels) return false
        if (builder.amountCents != leg.amountCents) return false
        if (builder.direction != leg.direction) return false
        if (!merchantCompatible(builder.merchant, leg.merchant)) return false
        if (!cardTailCompatible(builder.cardTail, leg.cardTail)) return false
        return absSeconds(builder.occurredAt, leg.occurredAt) <= config.sameChannelWindowSeconds
    }

    private fun acceptsCrossChannelSameDirection(builder: FlowBuilder, leg: Leg): Boolean {
        if (leg.channel in builder.channels) return false
        if (builder.amountCents != leg.amountCents) return false
        if (builder.direction != leg.direction) return false
        if (!merchantCompatible(builder.merchant, leg.merchant)) return false
        if (!cardTailCompatible(builder.cardTail, leg.cardTail)) return false
        if (!isPaymentToBankPair(builder.channels, leg.channel)) return false
        return absSeconds(builder.occurredAt, leg.occurredAt) <= config.crossChannelWindowSeconds
    }

    private fun acceptsTransferPair(builder: FlowBuilder, leg: Leg): Boolean {
        if (builder.kind != LegKind.TRANSFER) return false
        if (builder.amountCents != leg.amountCents) return false
        if (leg.channel in builder.channels) return false
        if (!isPaymentToBankPair(builder.channels, leg.channel)) return false
        if (!cardTailCompatible(builder.cardTail, leg.cardTail)) return false
        if (absSeconds(builder.occurredAt, leg.occurredAt) > config.transferPairWindowHours * 3600) return false
        return when (builder.transferSubtype) {
            TransferSubtype.WITHDRAW -> builder.direction == Direction.OUT && leg.direction == Direction.IN
            TransferSubtype.TOPUP -> builder.direction == Direction.IN && leg.direction == Direction.OUT
            else -> false
        }
    }

    private fun isPaymentToBankPair(existing: Set<Channel>, incoming: Channel): Boolean {
        val payment = setOf(Channel.WECHAT, Channel.ALIPAY, Channel.UNIONPAY)
        val all = existing + incoming
        if (all.size != 2) return false
        return all.any { it == Channel.BANK } && all.any { it in payment }
    }

    private fun merchantCompatible(a: String?, b: String?): Boolean {
        if (a == null || b == null) return true
        return normalizeMerchant(a) == normalizeMerchant(b)
    }

    private fun cardTailCompatible(a: String?, b: String?): Boolean {
        if (a == null || b == null) return true
        return a == b
    }

    private fun absSeconds(a: Instant, b: Instant): Long =
        Duration.between(a, b).abs().seconds

    // ——— 构造 ———

    private class FlowBuilder(val id: Long, first: Leg) {

        private val entries = mutableListOf(first)
        var kind: LegKind = first.kind
        var direction: Direction = first.direction
        var amountCents: Long = first.amountCents
        var merchant: String? = first.merchant
        var cardTail: String? = first.cardTail
        var occurredAt: Instant = first.occurredAt
        var transferSubtype: TransferSubtype = first.transferSubtype
        var refundOfId: Long? = null
        var note: String? = null
        var lowConfidence: Boolean = false

        val channels: Set<Channel> get() = entries.map { it.channel }.toSet()
        val merchantKey: String? get() = merchant?.let(::normalizeMerchant)

        fun attach(leg: Leg) {
            val wasTransfer = kind == LegKind.TRANSFER
            val oppositeDirection = leg.direction != direction
            entries += leg

            // 语义以「已知」为准：UNKNOWN 的凭证遇到明确的语义要让位
            if (kind == LegKind.UNKNOWN && leg.kind != LegKind.UNKNOWN) kind = leg.kind

            // 划转配对后整条 flow 归为划转，避免银行侧的 IN 被当成收入
            if (wasTransfer && oppositeDirection && leg.channel == Channel.BANK) {
                kind = LegKind.TRANSFER
                direction = Direction.UNKNOWN
                // 两侧都没有卡尾号时，配对证据只有金额+时间窗，降级为待确认
                lowConfidence = cardTail == null && leg.cardTail == null            }

            if (merchant == null) merchant = leg.merchant
            if (cardTail == null) cardTail = leg.cardTail
            if (transferSubtype == TransferSubtype.NONE) transferSubtype = leg.transferSubtype
        }

        fun toFlow(): Flow {
            val confidence = confidence()
            val status = if (kind == LegKind.UNKNOWN || confidence < 0.85) {
                FlowStatus.PENDING
            } else {
                FlowStatus.CONFIRMED
            }
            return Flow(
                id = id,
                kind = kind,
                amountCents = amountCents,
                direction = direction,
                occurredAt = occurredAt,
                merchant = merchant,
                cardTail = cardTail,
                legs = entries.toList(),
                status = status,
                confidence = confidence,
                refundOfFlowId = refundOfId,
                note = note
            )
        }

        private fun confidence(): Double {
            var c = entries.maxOf { it.confidence }
            if (entries.size >= 2) c += 0.10
            if (cardTail != null) c += 0.03
            if (lowConfidence) c -= 0.20
            return minOf(1.0, maxOf(0.0, c))
        }
    }
}
