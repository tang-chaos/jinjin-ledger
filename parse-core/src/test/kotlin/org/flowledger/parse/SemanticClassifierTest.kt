package org.flowledger.parse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("语义分类：把消费和划转分开")
class SemanticClassifierTest {

    private fun kindOf(text: String, direction: Direction): LegKind =
        SemanticClassifier.classify(BrandStripper.strip(TextNormalizer.normalize(text)), direction).kind

    @Test
    fun `提现是划转不是支出`() {
        assertEquals(LegKind.TRANSFER, kindOf("提现到招商银行储蓄卡 500.00元", Direction.OUT))
    }

    @Test
    fun `转给他人是支出`() {
        assertEquals(LegKind.EXPENSE, kindOf("转账给李四 200.00元", Direction.OUT))
    }

    @Test
    fun `转给本人账户是划转`() {
        assertEquals(LegKind.TRANSFER, kindOf("转出到本人储蓄卡 100.00元", Direction.OUT))
    }

    @Test
    fun `钱包内部挪动是划转`() {
        assertEquals(LegKind.TRANSFER, kindOf("零钱通转入100.00元", Direction.IN))
    }

    @Test
    fun `钱包收益是收入不是划转`() {
        assertEquals(LegKind.INCOME, kindOf("余额宝昨日收益 0.05元", Direction.IN))
    }

    @Test
    fun `手续费优先于划转`() {
        assertEquals(LegKind.FEE, kindOf("提现手续费0.10元", Direction.OUT))
    }

    @Test
    fun `退款单独成一类`() {
        assertEquals(LegKind.REFUND, kindOf("退款成功 ¥32.00", Direction.IN))
    }

    @Test
    fun `普通消费`() {
        assertEquals(LegKind.EXPENSE, kindOf("在星巴克消费人民币32.00元", Direction.OUT))
    }
}
