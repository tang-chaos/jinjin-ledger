package org.flowledger.app.capture

import android.app.*
import android.content.*
import android.os.*
import org.flowledger.app.App
import org.flowledger.app.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.*

class CaptureGuard : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var shown: String? = null
    private var bridge: Messenger? = null
    private var bound = false
    private var delay = 5000L
    private var removed = false
    private var mainLostAt = 0L
    private val unanswered = Runnable {
        if (bridge != null) {
            showState("监听进程未响应")
            schedule(60000L)
        }
    }
    private val tick = Runnable { ping() }
    private val afterRemoval = Runnable {
        val visible = runCatching {
            getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == 710 }
        }.getOrDefault(true)
        if (!visible) shown = null
        ping(GuardBridge.AFTER)
    }

    private val reply = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (bridge == null) return@Handler true
        main.removeCallbacks(unanswered)
        when (msg.what) {
            GuardBridge.STOP -> stopSelf()
            GuardBridge.UP -> {
                delay = 5000L
                showState("已连接")
                schedule(60000L)
            }
            GuardBridge.DOWN -> {
                showState("等待连接 · 正在重试")
                schedule(delay)
                delay = minOf(delay * 2, 60000L)
            }
        }
        true
    })

    private val link = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            bridge = Messenger(service)
            ping()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            bridge = null
            mainLostAt = System.currentTimeMillis()
            showState("等待监听进程恢复")
            // Android keeps the binding and reconnects it when the service returns.
        }
        override fun onBindingDied(name: ComponentName) {
            if (!bound) return
            unbindService(this)
            bound = false
            bridge = null
            showState("正在重新连接")
            schedule(5000L)
        }
    }

    private fun schedule(ms: Long) {
        main.removeCallbacks(tick)
        main.postDelayed(tick, ms)
    }

    private fun ping(event: Int = GuardBridge.CHECK) {
        if (!bound) {
            bound = runCatching {
                bindService(Intent(this, GuardBridge::class.java), link, BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!bound) schedule(30000L)
            return
        }
        val target = bridge ?: return
        try {
            target.send(Message.obtain(null, if (removed) GuardBridge.REMOVED else event).apply {
                replyTo = reply
                if (mainLostAt != 0L) data.putLong("lostAt", mainLostAt)
            })
            mainLostAt = 0L
            main.removeCallbacks(unanswered)
            main.postDelayed(unanswered, 15000L)
            removed = false
        } catch (_: RemoteException) {
            showState("等待监听进程恢复")
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "自动记账守护", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        if (shown == null) showState("检查中")
        ping()
        return START_STICKY
    }

    private fun showState(state: String) {
        if (shown == state) return
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notice = Notification.Builder(this, CHANNEL)
            .setContentTitle("自动记账 · $state")
            .setContentText("在「我的 → 后台守护」管理服务")
            .setContentIntent(open).setSmallIcon(android.R.drawable.stat_notify_more)
            .setOnlyAlertOnce(true).setOngoing(true).build()
        try {
            startForeground(710, notice)
            shown = state
        } catch (_: RuntimeException) {
            stopSelf()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        removed = true
        ping()
        main.removeCallbacks(afterRemoval)
        main.postDelayed(afterRemoval, 3000L)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        bridge = null
        if (bound) unbindService(link)
        bound = false
        super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "ledger_guard"
        val running get() = GuardBridge.active
        private fun prefs(c: Context) = c.getSharedPreferences("capture_guard", Context.MODE_PRIVATE)
        fun enabled(c: Context) = prefs(c).getBoolean("enabled", false)
        fun mark(key: String) {
            prefs(App.instance).edit().putLong(key, System.currentTimeMillis()).apply()
        }
        fun canNotify(c: Context): Boolean {
            val manager = c.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
        fun setEnabled(c: Context, value: Boolean) {
            prefs(c).edit().putBoolean("enabled", value).apply()
            if (value) restore(c) else {
                GuardJob.schedule(c, false)
                Outages.pause(c)
                c.stopService(Intent(c, CaptureGuard::class.java))
            }
        }
        private fun failure(c: Context, e: RuntimeException) {
            prefs(c).edit().putString("error", e.javaClass.simpleName).apply()
            mark("failed")
        }
        fun restore(c: Context) {
            if (!enabled(c)) return
            GuardJob.schedule(c, true)
            if (running || !NoticeListener.accessEnabled(c) || !canNotify(c)) return
            try {
                c.startForegroundService(Intent(c, CaptureGuard::class.java))
            } catch (e: RuntimeException) { failure(c, e) }
        }

        fun diagnostics(c: Context): String = buildString {
            val data = prefs(c)
            val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
            fun stamp(key: String) = data.getLong(key, 0).takeIf { it > 0 }?.let { fmt.format(Date(it)) } ?: "暂无"
            appendLine("后台守护  " + when {
                !enabled(c) -> "关闭"
                !NoticeListener.accessEnabled(c) -> "需要通知使用权"
                !canNotify(c) -> "请允许守护通知"
                running -> "运行中"
                else -> "未运行"
            })
            appendLine("守护心跳  ${stamp("heartbeat")}")
            appendLine("主进程恢复  ${stamp("mainRecovered")}")
            appendLine("系统巡检  ${stamp("job")}")
            appendLine("定时任务  " + if (GuardJob.scheduled(c)) "已安排" else "未安排")
            appendLine(Outages.summary(c))
            appendLine("本次启动  ${stamp("start")}")
            appendLine("上次连接  ${stamp("connected")}")
            appendLine("断开回调  ${stamp("lost")}")
            appendLine("上次重试  ${stamp("retry")}")
            if (NoticeListener.accessEnabled(c)) appendLine(NoticeListener.retryStatus())
            appendLine("组件刷新  ${stamp("componentRefresh")}")
            if (data.contains("refreshError")) appendLine("刷新异常  ${stamp("refreshError")}")
            if (data.contains("rebindError")) appendLine("请求异常  ${stamp("rebindError")}")
            appendLine("守护启动  ${stamp("guardStarted")}")
            appendLine("守护停止回调  ${stamp("guardStopped")}")
            appendLine("任务划掉回调  ${stamp("removed")}")
            appendLine("划掉后复查  ${stamp("afterRemoval")}")
            appendLine("实时通知写入  ${stamp("liveSaved")}")
            appendLine("重连补录  ${stamp("recovered")}")
            if (data.contains("failed")) appendLine("曾启动失败  ${stamp("failed")} ${data.getString("error","")}")
            if (Build.VERSION.SDK_INT >= 30) {
                val exit = runCatching { c.getSystemService(ActivityManager::class.java)
                    .getHistoricalProcessExitReasons(c.packageName, 0, 8).firstOrNull { it.processName == c.packageName } }.getOrNull()
                if (exit != null) {
                    val reason = when (exit.reason) {
                        ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足"
                        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "崩溃"
                        ApplicationExitInfo.REASON_ANR -> "无响应"
                        ApplicationExitInfo.REASON_USER_REQUESTED -> "用户或系统请求停止"
                        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "应用更新"
                        else -> "系统代码 ${exit.reason}"
                    }
                    appendLine("最近进程退出  ${fmt.format(Date(exit.timestamp))} $reason")
                }
            }
            val restricted = Build.VERSION.SDK_INT >= 28 && c.getSystemService(ActivityManager::class.java).isBackgroundRestricted
            val exempt = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
            appendLine(if (restricted) "系统限制后台运行" else if (exempt) "已豁免电池优化" else "未豁免电池优化")
            append("厂商后台设置请查看健康中心的设备指南。进程退出与监听断开可能发生在不同时间。")
        }
    }
}

class GuardRestore : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            CaptureGuard.restore(context)
    }
}