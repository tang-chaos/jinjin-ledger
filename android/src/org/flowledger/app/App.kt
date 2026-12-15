package org.flowledger.app

import android.app.Application
import org.flowledger.app.capture.CaptureGuard
import org.flowledger.app.capture.Outages
import org.flowledger.app.capture.NoticeListener
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

import org.flowledger.app.data.IngestResult
import org.flowledger.app.data.LedgerRepository
import org.flowledger.parse.RawNotice
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Only the main process owns the ledger, preferences and capture callbacks.
        val process = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
            else getSystemService(android.app.ActivityManager::class.java).runningAppProcesses
                ?.firstOrNull { it.pid == android.os.Process.myPid() }?.processName
        if (process == "$packageName:watch" || (process == null &&
            runCatching { File("/proc/self/cmdline").readText().substringBefore(0.toChar()) }.getOrNull() == "$packageName:watch")) return
        CaptureGuard.mark("start")

        // 兜底：任何未捕获异常都落一份可读报告，界面里能直接看到
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            recordCrash(thread.name, error)
            previous?.uncaughtException(thread, error)
        }

        val created = runCatching { LedgerRepository(this) }
        created.exceptionOrNull()?.let {
            initError = it
            recordCrash("Application", it)
        }
        repoRef = created.getOrNull()
    }

    private fun recordCrash(thread: String, error: Throwable) {
        runCatching {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            File(filesDir, "last-crash.txt").writeText(
                buildString {
                    appendLine("time=$stamp")
                    appendLine("device=${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine("thread=$thread")
                    appendLine(Log.getStackTraceString(error))
                },
                Charsets.UTF_8
            )
        }
    }

    companion object {
        lateinit var instance: App
            private set

        /** 采集与服务都在这个单线程上写库，避免并发归并。 */
        val io: ExecutorService = Executors.newSingleThreadExecutor { r ->
            Thread(r, "ledger-io").apply { isDaemon = true }
        }

        @Volatile
        var captureConnected: Boolean = false
            private set

        // NotificationListenerService delivers connection callbacks on the main thread.
        val captureConnectionListeners = mutableSetOf<() -> Unit>()
        val captureResultListeners = mutableSetOf<(Boolean) -> Unit>()
        private val main = Handler(Looper.getMainLooper())

        fun updateCaptureConnection(connected: Boolean) {
            if (captureConnected == connected) return
            captureConnected = connected
            if (connected) Outages.connected(instance)
            else if (CaptureGuard.enabled(instance) && NoticeListener.accessEnabled(instance))
                Outages.waiting(instance, disconnected = true)
            else Outages.pause(instance)
            CaptureGuard.mark(if (connected) "connected" else "lost")
            captureConnectionListeners.toList().forEach { it() }
        }

        fun ingestCapture(
            notice: RawNotice,
            fromNotification: Boolean,
            legacyNoticeId: String? = null,
            recovered: Boolean = false
        ) {
            io.execute {
                val result = runCatching {
                    repo.ingest(notice, notice.sourcePackage, fromNotification, legacyNoticeId, recovered)
                }
                    .getOrElse {
                        if (fromNotification) runCatching { repo.recordNotification(notice, "ERROR") }
                        null
                    }
                val changed = (result as? IngestResult.Accepted)?.inserted == true
                if (changed && fromNotification) CaptureGuard.mark(if (recovered) "recovered" else "liveSaved")
                if (changed || (fromNotification && !recovered)) main.post {
                    captureResultListeners.toList().forEach { it(changed) }
                }
            }
        }

        /** 初始化失败时留一份，界面会把它显示出来，而不是白屏。 */
        @Volatile
        var initError: Throwable? = null

        private var repoRef: LedgerRepository? = null

        val repo: LedgerRepository
            get() = repoRef ?: throw IllegalStateException("本地数据库初始化失败", initError)

        fun readCrashReport(): String? = runCatching {
            val f = File(instance.filesDir, "last-crash.txt")
            if (f.exists()) f.readText(Charsets.UTF_8) else null
        }.getOrNull()
    }
}
