package org.flowledger.parse

import java.time.ZoneId

/**
 * 解析内核入口。纯 JVM，不依赖 Android，可在电脑上跑全量回归。
 *
 * 流水线（顺序不可调换）：
 *   归一化 → 品牌名剥离 → 判「是不是交易」 → 提金额 → 判方向 → 定语义 → 提商户/卡尾号 → 定时间 → 算置信度
 *
 * 为什么「是不是交易」要排在提金额之前：
 *   「将于12月10日自动扣款19.90元」里有合法金额，但它是提醒不是交易。
 *   先拦掉，后面的金额解析根本不会看到它。
 */
class NoticeParser(private val zone: ZoneId = ZoneId.systemDefault()) {

    fun parse(notice: RawNotice): ParseOutcome {
        val normalized = TextNormalizer.normalize(notice.text)
        val stripped = BrandStripper.strip(normalized)

        // 1. 先判「不是交易」
        val directionResult = DirectionResolver.resolve(stripped, notice.channel)
        if (directionResult is DirectionResult.Blocked) {
            return ParseOutcome.Ignored(
                noticeId = notice.id,
                reason = directionResult.reason,
                detail = directionResult.rule,
                trace = ParseTrace(normalizedText = normalized, brandStrippedText = stripped)
            )
        }

        val direction = (directionResult as? DirectionResult.Resolved)?.direction ?: Direction.UNKNOWN
        val directionRule = (directionResult as? DirectionResult.Resolved)?.rule ?: ""

        // 2. 提金额
        val money = MoneyParser.find(normalized, bank = notice.channel == Channel.BANK)
        when (money) {
            is MoneyResult.NotFound -> return ParseOutcome.Ignored(
                notice.id, IgnoreReason.NO_AMOUNT, "未找到带货币锚点的金额",
                ParseTrace(normalizedText = normalized, brandStrippedText = stripped)
            )
            is MoneyResult.Ambiguous -> return ParseOutcome.Ignored(
                notice.id, IgnoreReason.AMBIGUOUS_AMOUNT,
                "金额多解：" + money.rivals.joinToString { "${it.cents}分(${it.anchor.label})" },
                ParseTrace(normalizedText = normalized, brandStrippedText = stripped)
            )
            is MoneyResult.Found -> Unit
        }
        val hit = (money as MoneyResult.Found).hit

        // 2.5 纯余额/额度类通知：金额只以「余额」形态出现，且没有任何方向动词
        //     例：「您账户余额为人民币8,000.00元」。它不是交易，别记成收入或支出。
        if (direction == Direction.UNKNOWN && hit.score < 60) {
            return ParseOutcome.Ignored(
                notice.id, IgnoreReason.REMINDER, "疑似余额/额度类通知，未识别到交易动词",
                ParseTrace(normalizedText = normalized, brandStrippedText = stripped)
            )
        }

        // 3. 语义与增强字段
        val kindResult = SemanticClassifier.classify(stripped, direction)
        val bankShortcut = notice.channel == Channel.BANK && DirectionResolver.isBankShortcutPayment(stripped)
        val merchant = MerchantExtractor.extract(normalized, bankShortcut)
        val cardTail = CardTailExtractor.extract(normalized)
        val occurredAt = TimeResolver.resolve(normalized, notice.postedAt, zone)

        // 4. 置信度：锚点权重是主项，方向与商户是加分项
        var confidence = hit.anchor.confidenceWeight
        if (hit.hasTwoDecimals) confidence += 0.05
        if (directionResult is DirectionResult.Resolved) confidence += 0.30
        if (kindResult.kind != LegKind.UNKNOWN) confidence += 0.10
        if (merchant != null) confidence += 0.10
        confidence = minOf(1.0, confidence)
        val unclearPurchase = bankShortcut && kindResult.kind == LegKind.EXPENSE &&
            (merchant == null || merchant.contains("基金销售"))
        if (unclearPurchase) confidence = minOf(confidence, 0.70)
        val kind = if (unclearPurchase) LegKind.UNKNOWN else kindResult.kind

        // 方向或语义判不出来时，一律进人工确认，绝不自动入账
        val status = when {
            direction == Direction.UNKNOWN || kind == LegKind.UNKNOWN -> ParseStatus.REVIEW
            confidence >= 0.85 -> ParseStatus.SUCCESS
            else -> ParseStatus.REVIEW
        }

        return ParseOutcome.Accepted(
            ParsedLeg(
                noticeId = notice.id,
                channel = notice.channel,
                amountCents = hit.cents,
                direction = direction,
                kind = kind,
                merchant = merchant,
                cardTail = cardTail,
                occurredAt = occurredAt,
                confidence = confidence,
                status = status,
                transferSubtype = kindResult.subtype,
                trace = ParseTrace(
                    amountAnchor = hit.anchor.label,
                    directionRule = directionRule,
                    semanticRule = if (unclearPurchase) "快捷支付用途待确认" else kindResult.rule,
                    normalizedText = normalized,
                    brandStrippedText = stripped,
                    notes = buildList {
                        if (direction == Direction.UNKNOWN) add("方向无法判定，未猜测")
                        if (merchant == null) add("未识别商户名，分类可能落入「其他」")
                    }
                )
            )
        )
    }

    /** 便捷入口，用于 CLI 与测试。 */
    fun parse(text: String, channel: Channel = Channel.UNKNOWN, postedAt: java.time.Instant = java.time.Instant.now()): ParseOutcome =
        parse(RawNotice("inline", channel, text, postedAt = postedAt))
}
