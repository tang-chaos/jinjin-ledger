package org.flowledger.app.capture

/** Only explicit payment receipts qualify for fallback fields and notification recovery. */
internal object WechatPayment {
    private val label = Regex("""^(?:\[\d+条\]\s*)?微信支付(?:\s*[:：|]\s*|$)""")
    private val paid = Regex("""^(?:已支付|支付成功|付款成功|已付款)\s*[:：]?\s*(?:[¥￥]\s*[\d,]+(?:\.\d{1,2})?|[\d,]+(?:\.\d{1,2})?\s*元)(?![\d.])""")
    private val blocked = Regex("验证码|失败|未成功|取消|退款|撤销|待支付|预授权|处理中")

    fun select(title: String, vararg fields: CharSequence?): String? {
        val heading = label.containsMatchIn(title)
        val texts = fields.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
        if (texts.any { blocked.containsMatchIn(it) }) return null
        for (text in texts) {
            val prefix = label.find(text)
            if (!heading && prefix == null) continue
            val detail = text.removePrefix(prefix?.value.orEmpty()).trimStart()
            if (paid.containsMatchIn(detail)) return text
        }
        return null
    }
}