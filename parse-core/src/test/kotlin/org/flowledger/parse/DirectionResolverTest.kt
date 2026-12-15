package org.flowledger.parse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("方向判定：先拦非交易，再分收支，判不出就放弃")
class DirectionResolverTest {

    private fun resolve(text: String): DirectionResult =
        DirectionResolver.resolve(BrandStripper.strip(TextNormalizer.normalize(text)))

    private fun directionOf(text: String): Direction =
        (resolve(text) as DirectionResult.Resolved).direction

    @Test
    fun `品牌名不能参与方向判定`() {
        // 「支付宝」里含「支付」。若不剥离，一笔退款到账会被记成支出
        assertTrue(resolve("支付宝 | 20.00元") is DirectionResult.Unknown)
        assertTrue(resolve("微信支付 | 20.00元") is DirectionResult.Unknown)
    }

    @Test
    fun `收入短语必须先于支出短语`() {
        assertEquals(Direction.IN, directionOf("张三向我转账100.00元"))
        assertEquals(Direction.OUT, directionOf("转账给张三100.00元"))
    }

    @Test
    fun `未来时态不是交易`() {
        val result = resolve("您尾号1234的信用卡将于12月10日自动扣款19.90元")
        assertTrue(result is DirectionResult.Blocked)
        assertEquals(IgnoreReason.FUTURE_TENSE, (result as DirectionResult.Blocked).reason)
    }

    @Test
    fun `验证码不是交易`() {
        val result = resolve("【招商银行】验证码123456，您正在进行支付")
        assertEquals(IgnoreReason.SECURITY_CODE, (result as DirectionResult.Blocked).reason)
    }

    @Test
    fun `额度提醒不是交易`() {
        val result = resolve("您尾号5678的信用卡可用额度为人民币50,000.00元")
        assertEquals(IgnoreReason.REMINDER, (result as DirectionResult.Blocked).reason)
    }

    @Test
    fun `支付成功判支出`() {
        assertEquals(Direction.OUT, directionOf("微信支付：已支付¥4.85"))
    }

    @Test
    fun `收款判收入`() {
        assertEquals(Direction.IN, directionOf("微信支付收款1.00元"))
    }

    @Test
    fun `退款判收入`() {
        assertEquals(Direction.IN, directionOf("支付宝 退款成功 ¥32.00"))
    }

    @Test
    fun `提现判支出`() {
        assertEquals(Direction.OUT, directionOf("提现到招商银行储蓄卡 500.00元"))
    }
}
