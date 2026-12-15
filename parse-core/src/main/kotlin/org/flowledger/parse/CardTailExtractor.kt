package org.flowledger.parse

/**
 * 卡尾号提取。
 *
 * 用途：把「微信支付」和「招行扣款短信」配对成同一次资金流动时，
 * 尾号是最可靠的关联键之一（另一个是金额与时间窗）。
 */
internal object CardTailExtractor {

    private val PATTERNS: List<Regex> = listOf(
        Regex("尾号\\s*([0-9]{4})(?![0-9])"),
        Regex("\\*{2,}\\s*([0-9]{4})(?![0-9])"),
        Regex("卡号[^0-9]{0,8}([0-9]{4})(?![0-9])"),
        Regex("账户[^0-9]{0,8}([0-9]{4})(?![0-9])")
    )

    fun extract(text: String): String? {
        for (p in PATTERNS) {
            val m = p.find(text) ?: continue
            val tail = m.groupValues[1]
            if (tail.all { it.isDigit() }) return tail
        }
        return null
    }
}
