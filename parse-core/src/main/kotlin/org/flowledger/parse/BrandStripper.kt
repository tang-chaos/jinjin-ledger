package org.flowledger.parse

/**
 * 品牌名剥离。
 *
 * 为什么必须有这一步：品牌名里常含方向动词。
 *   「支付宝」含「支付」  → 会被判成支出，而它可能是退款到账
 *   「微信支付」含「支付」
 * 先剥掉品牌名，剩下的才是真正的方向信号；剥完没信号就老实返回 UNKNOWN。
 *
 * 顺序：长词优先，避免「微信支付」被「微信」先截断。
 */
internal object BrandStripper {

    // 注意：只剥离「支付类品牌」，不含「余额宝 / 零钱通」——
    // 那两个是钱包产品名，本身携带「划转」语义，剥掉会让语义判定失明。
    private val BRANDS: List<String> = listOf(
        "数字人民币", "微信支付", "京东支付", "美团支付", "银联云闪付",
        "云闪付", "财付通", "QQ钱包", "支付宝", "微信", "银联",
        "花呗", "借呗", "白条"
    ).sortedByDescending { it.length }

    fun strip(text: String): String {
        var s = text
        for (brand in BRANDS) {
            if (s.contains(brand)) s = s.replace(brand, "|")
        }
        // 用 '|' 占位而不是空格：保留分词边界，便于正则里的「短语优先」判断
        return s.replace(Regex("\\|+"), "|").replace(Regex("\\s+"), " ").trim()
    }
}
