package org.flowledger.app.capture

import org.flowledger.parse.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WechatPaymentTest {
    @Test fun shortTextOverPlaceholder() {
        val body = WechatPayment.select("微信支付", "收到一条新消息", "已支付¥2.47")
        assertEquals("已支付¥2.47", body)
        val leg = (NoticeParser().parse("微信支付 | $body", Channel.WECHAT) as ParseOutcome.Accepted).leg
        assertEquals(247L, leg.amountCents)
        assertEquals(Direction.OUT, leg.direction)
        assertEquals(LegKind.EXPENSE, leg.kind)
        assertEquals(ParseStatus.SUCCESS, leg.status)
    }

    @Test fun labelledTicker() {
        assertEquals("微信支付：已支付￥3.20", WechatPayment.select("微信", null, "微信支付：已支付￥3.20"))
    }

    @Test fun skipPlainChatAndInvalidReceipts() {
        assertNull(WechatPayment.select("朋友", "已支付¥2.47"))
        assertNull(WechatPayment.select("微信支付", "付款失败", "已支付¥2.47"))
        assertNull(WechatPayment.select("微信支付", "你收到一条消息"))
        assertNull(WechatPayment.select("微信支付", "已支付¥2.47，已退款"))
    }
}