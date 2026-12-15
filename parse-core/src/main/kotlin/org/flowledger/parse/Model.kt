package org.flowledger.parse

import java.time.Instant

/** 采集渠道。决定后续用哪套金额锚点与文案规则。 */
enum class Channel { WECHAT, ALIPAY, UNIONPAY, BANK, OTHER, UNKNOWN }

/** 资金方向。UNKNOWN 表示「判不出来」，永不猜测。 */
enum class Direction { IN, OUT, UNKNOWN }

/** 资金语义。区分「消费」与「划转」是避免收支虚增的关键。 */
enum class LegKind { EXPENSE, INCOME, TRANSFER, REFUND, FEE, UNKNOWN }

/**
 * 划转子类型。归并层靠它把「提现」和「银行入账」配成同一次资金移动。
 * NONE 表示不是划转。
 */
enum class TransferSubtype { NONE, WITHDRAW, TOPUP, REPAY }

/** 解析结论三态：可直接入账 / 必须人工确认 / 不是交易。 */
enum class ParseStatus { SUCCESS, REVIEW, IGNORED }

/** 不进账的原因。每一种都对应一类真实存在的通知。 */
enum class IgnoreReason {
    FUTURE_TENSE,
    REMINDER,
    SECURITY_CODE,
    NO_AMOUNT,
    AMBIGUOUS_AMOUNT
}

/**
 * 采集层交来的原始通知。内核只依赖这个结构，不依赖 Android。
 *
 * @param text 通知正文（可含标题）。不做任何预处理，交给内核归一化。
 * @param postedAt 系统投递时间，用作交易时间的兜底与校验基准。
 */
data class RawNotice(
    val id: String,
    val channel: Channel,
    val text: String,
    val title: String? = null,
    val sourcePackage: String? = null,
    val postedAt: Instant = Instant.now()
)

/** 解析过程留痕。开源项目里这比结果更重要：用户要能看懂「为什么这么判」。 */
data class ParseTrace(
    val amountAnchor: String = "",
    val directionRule: String = "",
    val semanticRule: String = "",
    val normalizedText: String = "",
    val brandStrippedText: String = "",
    val notes: List<String> = emptyList()
)

/**
 * 一条「凭证痕迹」（leg）。
 *
 * 注意：这里刻意不叫 transaction。一次资金流动可能留下多条 leg
 * （微信通知 + 银行短信 + 月末账单），归并与去重是下一层的职责。
 */
data class ParsedLeg(
    val noticeId: String,
    val channel: Channel,
    val amountCents: Long,
    val direction: Direction,
    val kind: LegKind,
    val merchant: String?,
    val cardTail: String?,
    val occurredAt: Instant,
    val confidence: Double,
    val status: ParseStatus,
    val trace: ParseTrace,
    val transferSubtype: TransferSubtype = TransferSubtype.NONE
)

sealed interface ParseOutcome {
    data class Accepted(val leg: ParsedLeg) : ParseOutcome
    data class Ignored(
        val noticeId: String,
        val reason: IgnoreReason,
        val detail: String,
        val trace: ParseTrace? = null
    ) : ParseOutcome
}
