package org.flowledger.parse

internal data class KindResult(
    val kind: LegKind,
    val rule: String,
    val subtype: TransferSubtype = TransferSubtype.NONE
)

/**
 * 语义分类：把「方向」升级成「这笔钱到底算什么」。
 *
 * 为什么这层比方向更重要：
 *   微信收款 100 元（收入）→ 提现到银行卡（内部划转）
 *   两者金额相同、方向相同。若都算收入，月收入直接虚增一倍。
 *   唯一的区分手段就是语义。
 */
internal object SemanticClassifier {

    private val REFUND = Regex("退款|冲正|退回|退还|撤销")
    private val FEE = Regex("手续费|服务费|年费|账户管理费|短信费|工本费|违约金|利息税")
    private val TRANSFER_STRONG = Regex("提现|充值|还款|偿还|自动攒|转存|提现到|转入余额|存入余额|自动转入")
    private val TRANSFER_WEAK = Regex("转入|转出|转账")
    private val SELF_HINT = Regex("本人|自己|同名|尾号|储蓄卡|借记卡|信用卡|账户|余额|银行卡")

    private val WITHDRAW = Regex("提现|转出到卡|转到银行卡")
    private val TOPUP = Regex("充值|转入余额|存入余额|自动转入")
    private val REPAY = Regex("还款|偿还|自动还款")

    fun classify(strippedText: String, direction: Direction): KindResult {
        if (REFUND.containsMatchIn(strippedText)) {
            return KindResult(LegKind.REFUND, "退款/冲正")
        }
        if (FEE.containsMatchIn(strippedText)) {
            return KindResult(LegKind.FEE, "费用类")
        }
        // 钱包内部划转：必须同时出现钱包名与挪动动词，
        // 否则「余额宝收益」会被误判成划转。
        val moneyFundMove = Regex("转入|转出|存入|取出").containsMatchIn(strippedText) &&
            (strippedText.contains("余额宝") || strippedText.contains("零钱通") || strippedText.contains("理财"))
        if (moneyFundMove) {
            return KindResult(LegKind.TRANSFER, "钱包内部划转", subtypeOf(strippedText))
        }
        if (TRANSFER_STRONG.containsMatchIn(strippedText)) {
            return KindResult(LegKind.TRANSFER, "划转强线索", subtypeOf(strippedText))
        }
        if (TRANSFER_WEAK.containsMatchIn(strippedText) && SELF_HINT.containsMatchIn(strippedText)) {
            return KindResult(LegKind.TRANSFER, "划转+本人线索", subtypeOf(strippedText))
        }
        return when (direction) {
            Direction.IN -> KindResult(LegKind.INCOME, "方向推断")
            Direction.OUT -> KindResult(LegKind.EXPENSE, "方向推断")
            Direction.UNKNOWN -> KindResult(LegKind.UNKNOWN, "未判定")
        }
    }

    fun subtypeOf(text: String): TransferSubtype = when {
        WITHDRAW.containsMatchIn(text) -> TransferSubtype.WITHDRAW
        REPAY.containsMatchIn(text) -> TransferSubtype.REPAY
        TOPUP.containsMatchIn(text) -> TransferSubtype.TOPUP
        else -> TransferSubtype.NONE
    }
}
