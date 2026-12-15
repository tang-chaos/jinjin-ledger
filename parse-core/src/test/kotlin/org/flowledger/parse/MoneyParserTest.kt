package org.flowledger.parse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("金额解析：货币锚点 + 上下文护栏")
class MoneyParserTest {

    private fun centsOf(text: String): Long {
        val result = MoneyParser.find(TextNormalizer.normalize(text))
        assertTrue(result is MoneyResult.Found, "应解析出金额，实际 $result")
        return (result as MoneyResult.Found).hit.cents
    }

    private fun anchorOf(text: String): Anchor {
        val result = MoneyParser.find(TextNormalizer.normalize(text))
        return (result as MoneyResult.Found).hit.anchor
    }

    private fun found(text: String) = MoneyParser.find(TextNormalizer.normalize(text)) is MoneyResult.Found

    @Test
    fun `标题里的条数不能当金额`() {
        // 按「动作词附近的第一个数字」取数会得到 48 元
        assertEquals(485L, centsOf("微信支付 | [48条]微信支付：已支付¥4.85"))
    }

    @Test
    fun `千分位与小数位`() {
        assertEquals(123450L, centsOf("消费1,234.50元"))
        assertEquals(1L, centsOf("收益0.01元"))
        assertEquals(5L, centsOf("余额宝昨日收益 0.05元"))
    }

    @Test
    fun `没有货币锚点的裸数字不认`() {
        assertTrue(!found("订单号 1234567890123，共 48 条"))
        assertTrue(!found("2026年12月8日 15:32"))
        assertTrue(!found("验证码 123456"))
    }

    @Test
    fun `余额上下文里的数字要降权`() {
        val text = "在星巴克消费人民币32.00元，余额人民币1,268.45元"
        assertEquals(3200L, centsOf(text))
    }

    @Test
    fun `余额宝不是余额`() {
        // 「余额(?!宝)」护栏：否则钱包类金额会被当成余额全部降权
        assertEquals(5L, centsOf("余额宝昨日收益 0.05元"))
    }

    @Test
    fun `量为零不认`() {
        assertTrue(!found("已支付¥0.00"))
    }

    @Test
    fun `银行精度优先认人民币锚点`() {
        assertEquals(Anchor.RMB_CN, anchorOf("您账户1234消费人民币32.00元"))
    }

    @Test
    fun `两位小数可被裸锚点兜底`() {
        val result = MoneyParser.find(TextNormalizer.normalize("扣款 12.34 （无货币符号）"))
        assertTrue(result is MoneyResult.Found)
        assertEquals(1234L, (result as MoneyResult.Found).hit.cents)
        assertEquals(Anchor.BARE, result.hit.anchor)
    }
}
