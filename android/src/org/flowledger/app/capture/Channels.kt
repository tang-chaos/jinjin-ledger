package org.flowledger.app.capture

import org.flowledger.parse.Channel

/**
 * 包名 → 渠道。
 *
 * 只认白名单。为什么不监听所有 App：
 *   1. 通知栏里有验证码、聊天、推送，绝大多数与钱无关；
 *   2. 开源项目要能自证「我只看了该看的」。
 * 白名单外的包，只有在正文同时出现「货币符号 + 交易动词」时才会被当成 OTHER 收集。
 */
object Channels {

    private val MAP: Map<String, Channel> = mapOf(
        "com.tencent.mm" to Channel.WECHAT,
        "com.eg.android.AlipayGphone" to Channel.ALIPAY,
        "com.unionpay" to Channel.UNIONPAY,
        "com.unionpay.mobilepay" to Channel.UNIONPAY,
        "com.cmbchina.ccd.pluto.cmbActivity" to Channel.BANK,
        "cmb.pb" to Channel.BANK,
        "com.icbc" to Channel.BANK,
        "com.icbc.software" to Channel.BANK,
        "com.chinamworld.main" to Channel.BANK,
        "com.chinamworld.bocmbci" to Channel.BANK,
        "com.android.bankabc" to Channel.BANK,
        "com.bankcomm.Bankcomm" to Channel.BANK,
        "com.yitong.mbank.psbc" to Channel.BANK,
        "cn.com.cmbc.newmbank" to Channel.BANK,
        "com.ecitic.bank.mobile" to Channel.BANK,
        "com.spdbccc.app" to Channel.BANK,
        "com.pingan.paces.ccms" to Channel.BANK
    )

    /** 读屏只盯着支付页，避免无谓地读聊天内容。 */
    val screenWatch: Set<String> = setOf("com.tencent.mm", "com.eg.android.AlipayGphone")

    val notificationWhitelist: Set<String> = MAP.keys

    fun of(pkg: String?): Channel = MAP[pkg] ?: Channel.UNKNOWN

    private val SMS_APPS = setOf(
        "com.android.mms", "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.miui.mms", "com.coloros.mms", "com.vivo.mms", "com.huawei.message"
    )
    private val BANK_SMS = Regex(
        """(?:^|\|\s*)(?:\+?86)?(?:95555|95599)(?!\d)|[【\[](?:招商银行|中国农业银行|农业银行|农行)[】\]]"""
    )

    fun isSmsApp(pkg: String): Boolean = pkg in SMS_APPS

    fun hasBankSender(text: String): Boolean = BANK_SMS.containsMatchIn(text)

    fun bankSourceName(pkg: String?): String = when (pkg) {
        "cmb.pb" -> "招商银行"
        "com.cmbchina.ccd.pluto.cmbActivity" -> "掌上生活"
        "com.android.bankabc" -> "中国农业银行"
        in SMS_APPS -> "银行短信"
        else -> "银行"
    }

    private val MONEY = Regex("[¥￥]\\s*[0-9]|[0-9][0-9,.]*\\s*元|人民币")
    private val VERB = Regex(
        "支付|付款|收款|到账|入账|消费|扣款|扣费|转账|提现|充值|还款|退款|存入"
    )
    private val NEGATIVE = Regex("验证码|动态码|登录|优惠券|活动|促销|版本更新|升级|广告")

    /** 白名单外的包，是否像一笔交易。宁可漏，不要脏。 */
    fun looksLikeTransaction(text: String): Boolean {
        if (NEGATIVE.containsMatchIn(text)) return false
        return MONEY.containsMatchIn(text) && VERB.containsMatchIn(text)
    }
}
