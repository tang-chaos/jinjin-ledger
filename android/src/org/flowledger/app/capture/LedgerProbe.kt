package org.flowledger.app.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import org.flowledger.app.App
import org.flowledger.app.data.IngestResult
import org.flowledger.app.data.LedgerRepository
import org.flowledger.parse.Channel
import org.flowledger.parse.Direction
import org.flowledger.parse.RawNotice
import java.time.Instant
import java.util.UUID

// Only our own notifications with this run's random tag reach the temporary ledger.
object LedgerProbe {
    const val CHANNEL = "ledger_self_test"
    private val main = Handler(Looper.getMainLooper())
    private val manager get() = App.instance.getSystemService(NotificationManager::class.java)
    private val examples = mapOf(801 to "您在测试面包店快捷支付23.60元", 802 to "微信支付收款1.00元")
    private val messages = mutableMapOf<Int, RawNotice>()
    private var tag: String? = null
    var status = "尚未测试"
        private set
    val running get() = tag != null
    val observers = mutableSetOf<() -> Unit>()
    private val timeout = Runnable {
        finish(if (messages.size < 2) "仅收到 ${messages.size}/2 条测试通知，请检查通知权限和监听连接" else "临时账本处理超时，请重试")
    }

    private val prefs get() = App.instance.getSharedPreferences("exit_probe", 0)
    private var armed = false
    private var testingExit = false
    val exitStatus: String get() = prefs.getString("result", "").orEmpty()
    private fun saveExit(text: String) {
        val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date())
        prefs.edit().putString("result", "划掉测试 $time\n$text").apply()
        observers.toList().forEach { it() }
    }
    private val expire = Runnable {
        if (armed) {
            armed = false
            saveExit("未收到划掉任务回调，请检查守护是否运行")
        }
    }
    fun armExit() {
        if (running || testingExit) return
        if (!CaptureGuard.running || !App.captureConnected)
            return saveExit("请先开启后台守护并等待监听连接")
        armed = true
        main.removeCallbacks(expire)
        main.postDelayed(expire, 60000)
        saveExit("请在 60 秒内从最近任务上划清掉本应用，保持亮屏，30 秒后再打开查看。若仍显示此提示，测试未完成。")
    }
    fun taskRemoved() {
        if (!armed) return
        armed = false
        main.removeCallbacks(expire)
        testingExit = true
        saveExit("收到移除回调，10 秒后测试。若结果未更新，测试可能中断。")
        main.postDelayed({
            if (!testingExit) return@postDelayed
            testingExit = false
            if (!CaptureGuard.running || !App.captureConnected || !NoticeListener.accessEnabled(App.instance)) {
                saveExit("划掉后守护或监听已断开")
            } else {
                testingExit = true
                sendExamples()
            }
        }, 10000)
    }
    fun foreground() {
        if (!testingExit) return
        testingExit = false
        saveExit("测试完成前已返回应用，请重新测试")
        if (running) finish("测试已取消")
    }

    private fun update(text: String) {
        status = text
        observers.toList().forEach { it() }
    }

    private fun finish(text: String) {
        main.removeCallbacks(timeout)
        val key = tag
        tag = null
        messages.clear()
        examples.keys.forEach { runCatching { manager.cancel(key, it) } }
        if (testingExit) {
            testingExit = false
            saveExit(text)
        }
        update(text)
    }

    fun start() {
        if (running || testingExit || armed) return
        if (!NoticeListener.accessEnabled(App.instance) || !App.captureConnected)
            return update("请先开启通知使用权，待监听连接后再测试")
        sendExamples()
    }

    private fun sendExamples() {
        val key = UUID.randomUUID().toString()
        tag = key
        try {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "模拟记账测试", NotificationManager.IMPORTANCE_LOW))
            if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL)?.importance == 0)
                return finish("请在应用通知设置中允许「模拟记账测试」")
            update("等待通知回调，最多 15 秒…")
            main.postDelayed(timeout, 15_000)
            examples.forEach { (id, body) ->
                manager.notify(key, id, Notification.Builder(App.instance, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_notify_more)
                    .setContentTitle("模拟记账 · 不计入账本").setContentText(body)
                    .setTimeoutAfter(15000).build())
            }
        } catch (_: RuntimeException) { finish("测试通知发送失败，请检查应用通知设置") }
    }

    fun receive(posted: StatusBarNotification, body: String) {
        val key = tag ?: return
        val id = posted.id
        if (posted.tag != key || id !in examples || id in messages) return
        val channel = if (id == 801) Channel.BANK else Channel.WECHAT
        messages[id] = RawNotice(id = posted.key, channel = channel, text = body,
            sourcePackage = posted.packageName, postedAt = Instant.ofEpochMilli(posted.postTime))
        if (messages.size != 2) return
        val batch = messages.values.toList()
        App.io.execute {
            val result = runCatching {
                LedgerRepository.withTestLedger(App.instance) { repo ->
                    for (notice in batch) {
                        fun insert() = repo.ingest(notice, notice.sourcePackage, fromNotification = true) as? IngestResult.Accepted
                        check(insert()?.inserted == true) { "测试通知解析或写入失败" }
                        check(insert()?.inserted == false) { "重复通知未被拦截" }
                    }
                    val legs = repo.allLegs()
                    check(legs.size == 2 && repo.flows().size == 2) { "凭证或流水数量异常" }
                    check(legs.any { it.amountCents == 2360L && it.direction == Direction.OUT } &&
                        legs.any { it.amountCents == 100L && it.direction == Direction.IN }) { "金额或方向识别异常" }
                    "测试通过 · 收到 2 条通知\n支出 ¥23.60，收入 ¥1.00\n临时写入和去重通过，测试数据已清除"
                }
            }.getOrElse { if (it is IllegalStateException) it.message ?: "测试失败" else "临时账本异常，请重试" }
            main.post { if (key == tag) finish(result) }
        }
    }
}