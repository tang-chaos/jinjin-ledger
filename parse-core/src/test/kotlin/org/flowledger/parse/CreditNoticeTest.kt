package org.flowledger.parse

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CreditNoticeTest {
    private val parser = NoticeParser()
    private val prefix = "招商银行 | 信用卡通知：您尾号4321的招行信用卡"

    @Test fun suffixPurchase() {
        for ((text, cents) in listOf("46.25人民币。" to 4625L, "8.16人民币。" to 816L,
            "1,234.56 人民币，可用额度人民币8000元" to 123456L, "25人民币" to 2500L)) {
            val result = parser.parse(prefix + "消费" + text, Channel.BANK)
            assertTrue(result is ParseOutcome.Accepted, result.toString())
            val leg = (result as ParseOutcome.Accepted).leg
            assertEquals(cents, leg.amountCents)
            assertEquals(Direction.OUT, leg.direction)
            assertEquals(LegKind.EXPENSE, leg.kind)
            assertEquals("4321", leg.cardTail)
            assertEquals(ParseStatus.SUCCESS, leg.status)
        }
    }

    @Test fun skipFailedAndNonPayments() {
        for (text in listOf("消费46.25人民币失败", "消费失败8.16人民币", "消费验证码123456，金额46.25人民币",
            "可用额度46.25人民币", "消费预授权8.16人民币", "本月累计消费46.25人民币")) {
            assertTrue(parser.parse(prefix + text, Channel.BANK) is ParseOutcome.Ignored, text)
        }
        assertEquals(MoneyResult.NotFound, MoneyParser.find("参与活动共46.25人", bank = true))
    }

    @Test fun noRegressionForPrefix() {
        val result = parser.parse(prefix + "消费人民币46.25元，余额8.16人民币", Channel.BANK)
        assertEquals(4625L, (result as ParseOutcome.Accepted).leg.amountCents)
    }
}