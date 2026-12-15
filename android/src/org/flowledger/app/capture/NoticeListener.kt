package org.flowledger.app.capture

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.flowledger.app.App
import org.flowledger.parse.Channel
import org.flowledger.parse.RawNotice
import java.time.Instant

class NoticeListener : NotificationListenerService() {

    private var defaultSmsApp: String? = null

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn?.let { capture(it) }
    }

    private fun isSms(pkg: String): Boolean = pkg == defaultSmsApp || Channels.isSmsApp(pkg)

    private fun capture(posted: StatusBarNotification, recoverSince: Long? = null) {
        val pkg = posted.packageName
        if (pkg == packageName) {
            if (recoverSince == null && posted.notification.channelId == LedgerProbe.CHANNEL) {
                val extras = posted.notification.extras ?: return
                LedgerProbe.receive(posted, notificationText(extras))
            }
            return
        }
        val listed = Channels.of(pkg)
        val sms = isSms(pkg)
        val wechat = listed == Channel.WECHAT
        if (recoverSince != null && listed != Channel.BANK && !sms && !wechat) return
        val notification = posted.notification
        val summary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
        val extras = notification.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val message = if (sms) latestMessage(extras) else null
        val payment = if (wechat) WechatPayment.select(
            title, latestMessage(extras)?.text, extras.getCharSequence(Notification.EXTRA_TEXT),
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull(),
            notification.tickerText, extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
        ) else null
        if (recoverSince != null && wechat && (payment == null || summary)) return
        val main = payment ?: message?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: notificationText(extras)
        val body = listOf(title, main).filter { it.isNotBlank() }.distinct().joinToString(" | ")
        if (summary && !Channels.looksLikeTransaction(body)) return
        val channel = when {
            listed != Channel.UNKNOWN -> listed
            sms && Channels.hasBankSender(body) -> Channel.BANK
            Channels.looksLikeTransaction(body) -> Channel.OTHER
            else -> return
        }

        val time = message?.timestamp?.takeIf { it > 0L } ?: posted.postTime
        if (recoverSince != null && ((channel != Channel.BANK && !wechat) || time < recoverSince)) return
        // A bank may replace multiple transactions under the same notification key.
        App.ingestCapture(
            RawNotice(
                id = "${posted.key}@$time",
                channel = channel,
                text = body,
                title = title.takeIf { it.isNotBlank() },
                sourcePackage = pkg,
                postedAt = Instant.ofEpochMilli(time)
            ),
            fromNotification = true,
            legacyNoticeId = posted.key,
            recovered = recoverSince != null
        )
    }

    @Suppress("DEPRECATION")
    private fun latestMessage(extras: Bundle): Notification.MessagingStyle.Message? {
        if (Build.VERSION.SDK_INT < 30) return null
        val bundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        return Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundles)
            .lastOrNull { !it.text.isNullOrBlank() }
    }

    private fun notificationText(extras: Bundle): String {
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty()
            .map { it.toString().trim() }.filter { it.isNotEmpty() }.distinct()
        val expanded = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
        return when {
            !expanded.isNullOrBlank() -> expanded
            lines.isNotEmpty() -> lines.joinToString(" | ")
            !text.isNullOrBlank() -> text
            else -> extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        resetRetry()
        defaultSmsApp = runCatching { Telephony.Sms.getDefaultSmsPackage(this) }.getOrNull()
        App.updateCaptureConnection(true)
        CaptureGuard.restore(this)
        connectedListener = this
        recoverVisibleNotices()
    }

    private fun recoverVisibleNotices(wechatOnly: Boolean = false) {
        @Suppress("DEPRECATION")
        val installedAt = runCatching { packageManager.getPackageInfo(packageName, 0).firstInstallTime }
            .getOrDefault(System.currentTimeMillis())
        val since = maxOf(installedAt, System.currentTimeMillis() - 24 * 3600_000L)
        val visible = runCatching { activeNotifications.orEmpty() }.getOrElse { return }
        visible.asSequence()
            .filter {
                val channel = Channels.of(it.packageName)
                it.postTime >= since && (channel == Channel.WECHAT ||
                    (!wechatOnly && (channel == Channel.BANK || isSms(it.packageName))))
            }
            .sortedBy { it.postTime }
            .forEach { capture(it, recoverSince = since) }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (connectedListener === this) connectedListener = null
        App.updateCaptureConnection(false)
        reconnectIfNeeded(this)
    }

    override fun onDestroy() {
        if (connectedListener === this) connectedListener = null
        App.updateCaptureConnection(false)
        super.onDestroy()
        reconnectIfNeeded(this)
    }

    companion object {
        private var connectedListener: NoticeListener? = null
        private val checkWechat = Runnable {
            connectedListener?.recoverVisibleNotices(wechatOnly = true)
        }

        fun checkVisiblePayments() {
            handler.removeCallbacks(checkWechat)
            // Give live callbacks priority over pending-only recovery.
            if (connectedListener != null) handler.postDelayed(checkWechat, 1500)
        }

        private const val REBIND_INTERVAL_MS = 5_000L
        private val handler = Handler(Looper.getMainLooper())
        private var lastRebind: Long? = null
        private var attempts = 0
        private var refreshed = false
        private var lastRefresh: Long? = null
        private var error: String? = null

        private fun resetRetry() {
            handler.removeCallbacks(rebind)
            attempts = 0
            refreshed = false
            error = null
            lastRebind = null
        }

        fun retryStatus(): String = when {
            App.captureConnected -> "已收到连接回调"
            error != null -> "重连异常：$error"
            attempts == 0 -> "正在准备重连"
            refreshed -> "已刷新组件，重试 ${attempts} 次，等待系统回调"
            else -> "已请求重连 ${attempts} 次，等待系统回调"
        }

        // Both states leave the manifest-enabled service available. Never disable
        // the listener or change its user-granted notification access.
        private fun refresh(context: Context, target: ComponentName) {
            val now = SystemClock.elapsedRealtime()
            if (lastRefresh?.let { now - it < 60_000L } == true) return
            lastRefresh = now
            val pm = context.packageManager
            val state = when (pm.getComponentEnabledSetting(target)) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                else -> return
            }
            pm.setComponentEnabledSetting(target, state, PackageManager.DONT_KILL_APP)
            refreshed = true
            CaptureGuard.mark("componentRefresh")
        }

        private fun request(context: Context, manual: Boolean) {
            if (App.captureConnected || !accessEnabled(context)) {
                resetRetry()
                return
            }
            val target = ComponentName(context, NoticeListener::class.java)
            attempts++
            lastRebind = SystemClock.elapsedRealtime()
            CaptureGuard.mark("retry")
            val overdue = lastRefresh?.let { SystemClock.elapsedRealtime() - it >= 15 * 60_000L } == true
            val priorRefresh = lastRefresh
            if ((!refreshed || overdue) && (manual || attempts >= 3)) {
                runCatching { refresh(context, target) }.onFailure {
                    error = it.javaClass.simpleName
                    CaptureGuard.mark("refreshError")
                }
            }
            if (lastRefresh != priorRefresh && refreshed) {
                // PackageManager sends PACKAGE_CHANGED asynchronously. Let that binding
                // complete before requesting another one from NotificationManager.
                handler.removeCallbacks(rebind)
                handler.postDelayed(rebind, REBIND_INTERVAL_MS)
                return
            }
            runCatching { requestRebind(target) }.onFailure {
                error = it.javaClass.simpleName
                CaptureGuard.mark("rebindError")
            }
        }

        fun repair(context: Context) {
            handler.removeCallbacks(rebind)
            request(context, true)
        }

        private val rebind = Runnable {
            request(App.instance, false)
        }

        fun accessEnabled(context: Context): Boolean {
            val target = ComponentName(context, NoticeListener::class.java)
            if (Build.VERSION.SDK_INT >= 27) {
                return context.getSystemService(NotificationManager::class.java)
                    .isNotificationListenerAccessGranted(target)
            }
            return Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == target }
        }

        fun reconnectIfNeeded(context: Context) {
            handler.removeCallbacks(rebind)
            if (App.captureConnected || !accessEnabled(context)) return resetRetry()
            val now = SystemClock.elapsedRealtime()
            val delay = lastRebind?.let { (it + REBIND_INTERVAL_MS - now).coerceAtLeast(0L) } ?: 0L
            handler.postDelayed(rebind, delay)
        }
    }
}
