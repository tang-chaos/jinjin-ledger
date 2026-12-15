package org.flowledger.parse

/**
 * 商户名提取。
 *
 * 为什么重要：支付通知常常只有金额没有商户名（「你有一笔32.00元的支出」），
 * 而分类恰恰依赖商户名。没有商户名 → 所有消费归到「其他」。
 * 所以读屏通道（支付完成页）和这一步是配套的。
 *
 * 提取不到就返回 null，**不猜**。
 */
internal object MerchantExtractor {

    private class Pattern(val regex: Regex, val group: Int)

    private val PATTERNS: List<Pattern> = listOf(
        Pattern(Regex("(?:商户|商家|收款方|收款人|对方)[:：]?\\s*([^\\s,。;、|]{2,24})"), 1),
        Pattern(Regex("(?:付款给|转账给|支付给)\\s*([^\\s,。;、|]{2,24})"), 1),
        Pattern(Regex("向\\s*([^\\s,。;、|]{2,20})\\s*(?:付款|支付|转账|消费)"), 1),
        Pattern(Regex("在\\s*([^\\s,。;、|]{2,20})\\s*(?:消费|支付|刷卡|扣款|加油|用餐|购物)"), 1),
        Pattern(Regex("(?:来自|附言)[:：]?\\s*([^\\s,。;、|]{2,20})"), 1)
    )

    /** 明显不是商户名的捕获结果。 */
    private val NOT_A_MERCHANT = Regex(
        "^[0-9.,¥\\s]+$|余额|您的?账户|卡号|尾号|人民币|银行|未确定|成功|失败|支付|收款人|本人|自己"
    )

    private val PRONOUNS = setOf("我", "你", "您", "他", "她", "它", "本人", "对方")
    private val SHORTCUT_MERCHANT = Regex("在\\s*([^,，。;；|]{2,65}?)\\s*快捷支付")
    private val PAYMENT_PROVIDERS = setOf("支付宝", "财付通", "微信", "微信支付", "银联", "云闪付")
    private val PROVIDER_PREFIX = Regex("^(?:支付宝|财付通|微信支付|微信|银联|云闪付)\\s*[-—:·]\\s*")

    fun extract(text: String, bankShortcut: Boolean = false): String? {
        if (bankShortcut) {
            SHORTCUT_MERCHANT.find(text)?.let { match ->
                val merchant = match.groupValues[1].trim().replaceFirst(PROVIDER_PREFIX, "").trim()
                return merchant.takeIf { it.length >= 2 && it.any(Char::isLetter) && it !in PAYMENT_PROVIDERS }
            }
        }
        for (p in PATTERNS) {
            val match = p.regex.find(text) ?: continue
            val raw = match.groupValues[p.group].trim().trimEnd('的', '了', '，', ',', '。')
            if (raw.length < 2 || raw.length > 24) continue
            if (raw in PRONOUNS) continue
            if (NOT_A_MERCHANT.containsMatchIn(raw)) continue
            if (raw.none { it.isLetter() }) continue
            return raw
        }
        return null
    }
}
