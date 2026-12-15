package org.flowledger.app.capture

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.flowledger.app.App
import org.flowledger.parse.RawNotice
import java.time.Instant

/**
 * 支付页读屏：补商户名。
 *
 * 支付通知常常只有金额没有商户名，而分类恰恰依赖商户名。
 * 读屏只在「支付完成页」补这一环，不做任何点击或翻页。
 *
 * 两个必须的护栏：
 *   1. 前台闸门：无障碍事件的 packageName 表示「事件和谁有关」，不等于「谁在前台」。
 *      下拉通知栏时事件包名是微信，实际前台是 SystemUI，不加判断就会读回一行行电量文字。
 *   2. 只认支付完成页特征：金额 + 收款方同时出现，才认为是有效页面。
 */
class ScreenReader : AccessibilityService() {

    private var lastSignature: String = ""
    private var lastAt: Long = 0

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg !in Channels.screenWatch) return

        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return // 前台闸门

        val text = collectText(root)
        if (text.length < 8) return

        val signature = "${pkg}_${text.hashCode()}"
        val now = System.currentTimeMillis()
        if (signature == lastSignature && now - lastAt < 60_000) return
        lastSignature = signature
        lastAt = now

        if (!looksLikePaymentPage(text)) return

        val notice = RawNotice(
            id = "screen:$signature",
            channel = Channels.of(pkg),
            text = text,
            sourcePackage = pkg,
            postedAt = Instant.ofEpochMilli(now)
        )
        App.ingestCapture(notice, fromNotification = false)
    }

    override fun onInterrupt() = Unit

    private fun collectText(node: AccessibilityNodeInfo, depth: Int = 0, sink: StringBuilder = StringBuilder()): String {
        if (depth > 30 || sink.length > 4000) return sink.toString()
        node.text?.let { if (it.isNotBlank()) sink.append(it).append(' ') }
        node.contentDescription?.let { if (it.isNotBlank()) sink.append(it).append(' ') }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectText(child, depth + 1, sink)
        }
        return sink.toString()
    }

    /** 支付完成页的特征：有金额、有对手方、有完成状态词。 */
    private fun looksLikePaymentPage(text: String): Boolean {
        val hasAmount = Regex("[¥￥]\\s*[0-9]|[0-9]+\\.[0-9]{2}").containsMatchIn(text)
        val hasCounterparty = Regex("收款方|付款给|商户|对方|转账给").containsMatchIn(text)
        val hasDone = Regex("支付成功|已支付|付款成功|交易成功|已完成").containsMatchIn(text)
        return hasAmount && hasCounterparty && hasDone
    }
}
