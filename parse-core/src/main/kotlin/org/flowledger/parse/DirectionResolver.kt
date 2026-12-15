package org.flowledger.parse

internal sealed interface DirectionResult {
    data class Resolved(val direction: Direction, val rule: String) : DirectionResult

    /** 不是一笔已发生的交易。 */
    data class Blocked(val reason: IgnoreReason, val rule: String) : DirectionResult

    data object Unknown : DirectionResult
}

/**
 * 方向判定。
 *
 * 三条铁律（均由真实翻车案例倒推而来）：
 *  1. **先判「不是交易」**：「将于明日扣款」「可用额度」「验证码」都不是资金流动。
 *  2. **收入短语必须先于支出短语**：「张三向我转账」若先被 `向…转账` 命中，会记成一笔假支出。
 *  3. **判不出来就返回 UNKNOWN**，绝不按关键词密度猜。错账比漏账难发现得多。
 *
 * 入参必须是 [BrandStripper] 处理过的文本，否则「支付宝」里的「支付」会误触发。
 */
internal object DirectionResolver {

    private data class Rule(val pattern: Regex, val direction: Direction, val name: String)
    private data class Block(val pattern: Regex, val reason: IgnoreReason, val name: String)

    private val CREDIT_LIMIT = Block(
        Regex("可用额度|信用额度|总额度|额度(?:已|为|调整|提升|恢复)"),
        IgnoreReason.REMINDER, "额度提醒"
    )
    private const val BANK_AMOUNT = """(?:(?:人民币|CNY|RMB|¥)\s*[+-]?\d|[+-]?\d[\d,.]*\s*(?:元|人民币))"""
    private val BANK_SHORTCUT_PAYMENT = Regex(
        """快捷支付(?:金额)?\s*(?:[:=]|为)?\s*$BANK_AMOUNT""",
        RegexOption.IGNORE_CASE
    )
    private val FAILED_PAYMENT = Regex("失败|未成功|未完成|已取消|已关闭")
    private val BANK_POSTING_WITH_AMOUNT = Regex(
        """(?:消费|刷卡|支出|扣款|已支付|支付成功|快捷支付|转出|存入|到账)(?:金额)?\s*(?:[:=]|为)?\s*$BANK_AMOUNT""",
        RegexOption.IGNORE_CASE
    )
    private const val BANK_DIRECTION_FIELD = "(?:交易类型|交易方向|变动类型|变动方向|动账类型|收支类型)\\s*:\\s*"
    private val BANK_RULES = listOf(
        Rule(Regex("${BANK_DIRECTION_FIELD}(?:支取|支出|扣款|消费|付款|支付|借记(?!卡)|转出)"), Direction.OUT, "银行动账类型"),
        Rule(Regex("${BANK_DIRECTION_FIELD}(?:存入|收入|到账|入账|贷记(?!卡)|转入)"), Direction.IN, "银行动账类型"),
        Rule(Regex("成功支付|支付完成|已支取"), Direction.OUT, "银行支付/支取完成")
    )

    private val BLOCKS: List<Block> = listOf(
        Block(
            Regex("将于|即将|预计于|预扣|待扣款|将在.{0,8}(?:扣款|扣除|还款|续费)"),
            IgnoreReason.FUTURE_TENSE, "未来时态"
        ),
        Block(
            Regex("账单日|还款日|到期还款|本期应还|最低还款|请.{0,4}还款|请确保余额"),
            IgnoreReason.REMINDER, "还款提醒"
        ),
        CREDIT_LIMIT,
        Block(
            Regex("验证码|动态码|校验码|动态密码|安全码"),
            IgnoreReason.SECURITY_CODE, "验证码"
        ),
        Block(
            Regex("退款申请|退款处理中|退款中|待商家|审核中|受理成功|处理中|申请已提交"),
            IgnoreReason.REMINDER, "未完成的退款/申请"
        ),
        Block(
            Regex("预授权|冻结金额|已冻结|解冻"),
            IgnoreReason.REMINDER, "预授权/冻结"
        )
    )

    private val RULES: List<Rule> = listOf(
        // ——— 收入：必须先查 ———
        Rule(Regex("向我转账|向您转账|给您转账|给你转账|转给我"), Direction.IN, "转账给我"),
        // 注意 `收款(?!方|人)`：真实通知里「收款方：星巴克」是在说对手方，
        // 它不是收入方向。少了这个否定环视，一笔「已支付 ¥32 收款方：星巴克」
        // 会被整条判成收入。
        Rule(Regex("收款(?!方|人)|到账|入账|已入账|已存入|已到账|存入"), Direction.IN, "到账/收款"),
        Rule(Regex("收到|已收"), Direction.IN, "收到"),
        Rule(Regex("退款|冲正|原路退回|退回|退还|已撤销"), Direction.IN, "退款/冲正"),
        Rule(
            Regex("转入|充值|返现|分红|收益|利息|工资|薪|报销|领取.{0,6}红包|红包.{0,6}领取"),
            Direction.IN, "收入类动词/名词"
        ),

        // ——— 支出 ———
        Rule(Regex("转账给|已转账|转出|汇出|转至"), Direction.OUT, "转账给他人/转出"),
        Rule(
            Regex("已支付|支付成功|付款成功|成功付款|已付款|付款给|已缴费|代付"),
            Direction.OUT, "支付成功类短语"
        ),
        Rule(Regex("消费|刷卡|支出|扣款|扣费|已扣|代扣|自动扣"), Direction.OUT, "消费/扣款"),
        Rule(Regex("提现|发出红包|已发红包|还款|偿还|取出"), Direction.OUT, "提现/还款/发红包")
    )

    fun resolve(stripped: String, channel: Channel = Channel.UNKNOWN): DirectionResult {
        for (block in BLOCKS) {
            val match = block.pattern.find(stripped) ?: continue
            if (block === CREDIT_LIMIT && channel == Channel.BANK &&
                BANK_POSTING_WITH_AMOUNT.containsMatchIn(stripped.substring(0, match.range.first))
            ) {
                continue
            }
            return DirectionResult.Blocked(block.reason, block.name)
        }
        if (channel == Channel.BANK && stripped.contains("消费")) {
            if (FAILED_PAYMENT.containsMatchIn(stripped) || stripped.contains("被拒绝")) {
                return DirectionResult.Blocked(IgnoreReason.REMINDER, "未完成的消费")
            }
            if (Regex("""(?:累计|合计|总计)\s*消费""").containsMatchIn(stripped) &&
                !BANK_POSTING_WITH_AMOUNT.containsMatchIn(stripped.substringBefore("累计").substringBefore("合计").substringBefore("总计"))) {
                return DirectionResult.Blocked(IgnoreReason.REMINDER, "消费汇总")
            }
        }
        val shortcut = channel == Channel.BANK && isBankShortcutPayment(stripped)
        if (shortcut && FAILED_PAYMENT.containsMatchIn(stripped)) {
            return DirectionResult.Blocked(IgnoreReason.REMINDER, "未完成的快捷支付")
        }
        if (channel == Channel.BANK) {
            BANK_RULES.firstOrNull { it.pattern.containsMatchIn(stripped) }?.let {
                return DirectionResult.Resolved(it.direction, it.name)
            }
        }
        for (rule in RULES) {
            if (rule.pattern.containsMatchIn(stripped)) {
                return DirectionResult.Resolved(rule.direction, rule.name)
            }
        }
        return if (shortcut) DirectionResult.Resolved(Direction.OUT, "银行快捷支付")
        else DirectionResult.Unknown
    }

    fun isBankShortcutPayment(stripped: String): Boolean = BANK_SHORTCUT_PAYMENT.containsMatchIn(stripped)
}
