package org.flowledger.app.ui

import org.flowledger.merge.Flow
import org.flowledger.parse.LegKind

internal fun Flow.displayTitle(): String = merchant ?: when {
    kind == LegKind.INCOME && legs.any { it.noticeId.startsWith("manual:") } -> "手动收入"
    kind == LegKind.EXPENSE && legs.any { it.noticeId.startsWith("manual:") } -> "手动支出"
    kind == LegKind.INCOME -> "收款"
    kind == LegKind.TRANSFER -> "内部划转"
    kind == LegKind.REFUND -> "退款"
    else -> "未识别商户"
}

internal fun Flow.displayAmount(currency: Boolean = false): String {
    val sign = when (kind) {
        LegKind.INCOME, LegKind.REFUND -> "+"
        LegKind.TRANSFER, LegKind.UNKNOWN -> ""
        else -> "-"
    }
    return sign + (if (currency) "¥" else "") + money(amountCents)
}
