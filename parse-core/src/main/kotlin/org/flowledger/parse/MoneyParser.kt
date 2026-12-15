package org.flowledger.parse

/**
 * 货币锚点。
 *
 * 这是整个解析器最重要的一个设计决定：**不从「动作词附近的数字」猜金额，
 * 而是按来源找货币锚点**。原因见 docs/SPEC-parse.md 的样本 01：
 * 通知标题里的「[48条]」会让「支付/已支付」附近的第一个数字变成 48，
 * 而真实金额是 ¥4.85。
 *
 * 锚点强弱即可信度强弱，直接参与置信度计算。
 */
internal enum class Anchor(val label: String, val base: Int) {

    /** ¥ 前缀。微信、支付宝的付款通知最常见。 */
    YEN_SIGN("¥", 100),

    /** 人民币可出现在金额前，也可直接跟在金额后。 */
    RMB_CN("人民币", 96),

    /** RMB 或 CNY 前缀。 */
    RMB_EN("RMB", 96),

    /** 银行动账通知里的显式交易金额字段。 */
    BANK_FIELD("动账金额字段", 99),

    /** 「元」后缀。支付宝与部分银行模板。 */
    YUAN_SUFFIX("元", 92),

    /** 无锚点，仅靠两位小数形态。最弱，仅作兜底。 */
    BARE("裸小数", 40);

    val confidenceWeight: Double
        get() = when (this) {
            YEN_SIGN, RMB_CN, RMB_EN, BANK_FIELD -> 0.45
            YUAN_SUFFIX -> 0.40
            BARE -> 0.25
        }
}

internal data class MoneyHit(
    val cents: Long,
    val anchor: Anchor,
    val start: Int,
    val end: Int,
    val hasTwoDecimals: Boolean,
    val score: Int
)

internal sealed interface MoneyResult {
    data class Found(val hit: MoneyHit) : MoneyResult

    /** 出现多个同分候选，宁可放弃也不猜。 */
    data class Ambiguous(val best: MoneyHit, val rivals: List<MoneyHit>) : MoneyResult

    data object NotFound : MoneyResult
}

internal object MoneyParser {

    private const val NUM = "[0-9][0-9,]*(?:\\.[0-9]{1,2})?"
    private const val NUM_2DP = "[0-9][0-9,]*\\.[0-9]{2}"

    private data class Spec(val anchor: Anchor, val group: Int, val regex: Regex)

    private val SPECS: List<Spec> = listOf(
        Spec(Anchor.YEN_SIGN, 1, Regex("¥\\s*($NUM)")),
        Spec(Anchor.RMB_CN, 1, Regex("人民币\\s*($NUM)")),
        // Keep 人 in FOLLOW_REJECT for head counts. Match the complete currency unit.
        Spec(Anchor.RMB_CN, 1, Regex("""(?<![\d.,])($NUM)\s*人民币(?!\s*\d)""")),
        Spec(Anchor.RMB_EN, 1, Regex("(?:RMB|CNY)\\s*($NUM)", RegexOption.IGNORE_CASE)),
        Spec(Anchor.YUAN_SUFFIX, 1, Regex("($NUM)\\s*元")),
        Spec(Anchor.BARE, 1, Regex("(?<![0-9.,])($NUM_2DP)(?![0-9])"))
    )
    private val BANK_FIELD = Spec(Anchor.BANK_FIELD, 1, Regex(
        "(?:交易金额|动账金额|变动金额|扣款金额|支出金额|收入金额|到账金额)\\s*:\\s*" +
            "(?:(?:人民币|CNY|RMB|¥)\\s*)?[+-]?\\s*($NUM)(?![.\\d])",
        RegexOption.IGNORE_CASE
    ))

    /** 紧跟这些量词的数字不是金额：「48条」「3期」「第2次」。 */
    private val FOLLOW_REJECT = setOf(
        '条', '笔', '期', '次', '号', '折', '个', '张', '天', '时', '秒', '岁',
        '人', '位', '克', '顿', '米', '斤', '件', '份', '积', '分'
    )

    /** 前置这些词的数字是编号，不是金额。 */
    private val PREFIX_REJECT = Regex("尾号|卡号|账号|账户|订单|单号|编号|验证码|手机|电话|序号|第|期数|积分|共|总计共")

    /** 出现在这些语境附近的金额是「余额/额度/累计」，不是本次交易额。 */
    private val BALANCE_CONTEXT = Regex("余额(?!宝)|可用|剩余|额度|限额|总计|合计|累计|已还|待还|应还|积分|账单")

    fun find(text: String, bank: Boolean = false): MoneyResult {
        val hits = mutableListOf<MoneyHit>()
        if (bank) BANK_FIELD.regex.findAll(text).mapNotNullTo(hits) { evaluate(text, BANK_FIELD, it) }
        for (spec in SPECS) {
            for (match in spec.regex.findAll(text)) {
                evaluate(text, spec, match)?.let(hits::add)
            }
        }
        if (hits.isEmpty()) return MoneyResult.NotFound

        // 同一笔金额常被多个锚点同时命中（「人民币32.00元」既是人民币也是元），按区间重叠合并，保留高分。
        val merged = mutableListOf<MoneyHit>()
        for (hit in hits.sortedWith(compareByDescending<MoneyHit> { it.score }.thenBy { it.start })) {
            val dup = merged.firstOrNull { it.cents == hit.cents && it.start < hit.end && hit.start < it.end }
            if (dup == null) merged.add(hit)
        }

        val best = merged.first()
        val rivals = merged.drop(1).filter { it.cents != best.cents && it.score >= best.score }
        return if (rivals.isEmpty()) MoneyResult.Found(best) else MoneyResult.Ambiguous(best, merged.drop(1))
    }

    private fun evaluate(text: String, spec: Spec, match: MatchResult): MoneyHit? {
        val raw = match.groupValues[spec.group]
        val cents = toCents(raw) ?: return null
        if (cents <= 0L) return null
        // 个人账本的量级护栏：超过十亿元的「金额」几乎一定是解析事故
        if (cents > 100_000_000_000L) return null

        val start = match.range.first
        val end = match.range.last + 1

        if (spec.anchor == Anchor.BARE) {
            val follow = text.getOrNull(end)
            if (follow != null && follow in FOLLOW_REJECT) return null
            val prefix = text.substring(maxOf(0, start - 8), start)
            if (PREFIX_REJECT.containsMatchIn(prefix)) return null
        }

        var score = spec.anchor.base
        if (raw.contains('.')) score += 6
        if (start < text.length / 3) score += 3

        // 只检查「金额之前」的上下文。
        // 反面教材：曾同时检查金额之后的 8 个字符，
        // 结果「消费32.00元，余额1,268.45元」里的 32.00 也被判成余额而整体降权，
        // 两个候选同分 → 判定为金额多解 → 整条通知进不了账。
        // 「余额」永远出现在余额数字之前，所以只看前文就够。
        val before = text.substring(maxOf(0, start - 14), start)
        if (spec.anchor != Anchor.BANK_FIELD && BALANCE_CONTEXT.containsMatchIn(before)) score -= 45

        return MoneyHit(cents, spec.anchor, start, end, raw.contains('.'), score)
    }

    /** 手工按「分」解析，全程整数，禁止浮点。 */
    private fun toCents(raw: String): Long? {
        val cleaned = raw.replace(",", "")
        val dot = cleaned.indexOf('.')
        val intPart = (if (dot >= 0) cleaned.substring(0, dot) else cleaned).toLongOrNull() ?: return null
        val fracPart = if (dot >= 0) cleaned.substring(dot + 1).padEnd(2, '0').take(2) else "00"
        val frac = fracPart.toLongOrNull() ?: return null
        if (intPart > 1_000_000_000L) return null
        return intPart * 100 + frac
    }
}
