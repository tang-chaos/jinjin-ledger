package org.flowledger.app.capture

import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.*
import org.flowledger.app.App

// Only status codes cross the binder. Raw notices and ledger data stay in the main process.
class GuardBridge : Service() {
    companion object {
        const val CHECK = 1
        const val REMOVED = 2
        const val AFTER = 3
        const val UP = 4
        const val DOWN = 5
        const val STOP = 6
        var active = false
            private set
    }

    private var client: Messenger? = null
    private val changed: () -> Unit = { check() }
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
        client = msg.replyTo
        if (!active) {
            active = true
            CaptureGuard.mark("guardStarted")
        }
        val lostAt = msg.peekData()?.getLong("lostAt") ?: 0L
        if (lostAt > 0L && CaptureGuard.enabled(this) && NoticeListener.accessEnabled(this)) {
            CaptureGuard.mark("mainRecovered")
            Outages.waiting(this, disconnected = true, observedAt = lostAt)
        }
        when (msg.what) {
            REMOVED -> {
                CaptureGuard.mark("removed")
                LedgerProbe.taskRemoved()
            }
            AFTER -> CaptureGuard.mark("afterRemoval")
        }
        check()
        true
    })

    override fun onBind(intent: Intent): IBinder {
        App.captureConnectionListeners.add(changed)
        return inbox.binder
    }

    private fun check() {
        val peer = client ?: return
        CaptureGuard.mark("heartbeat")
        val state = when {
            !CaptureGuard.enabled(this) || !NoticeListener.accessEnabled(this) || !CaptureGuard.canNotify(this) -> {
                Outages.pause(this)
                STOP
            }
            App.captureConnected -> {
                Outages.connected(this)
                UP
            }
            else -> {
                Outages.waiting(this)
                NoticeListener.reconnectIfNeeded(this)
                DOWN
            }
        }
        try {
            peer.send(Message.obtain(null, state))
        } catch (_: RemoteException) {
            client = null
            active = false
        }
    }

    override fun onDestroy() {
        App.captureConnectionListeners.remove(changed)
        active = false
        client = null
        CaptureGuard.mark("guardStopped")
        super.onDestroy()
    }
}

class GuardJob : JobService() {
    companion object {
        private const val ID = 714
        fun scheduled(c: Context) = runCatching {
            c.getSystemService(JobScheduler::class.java).getPendingJob(ID) != null
        }.getOrDefault(false)

        fun schedule(c: Context, enable: Boolean) {
            runCatching {
                val jobs = c.getSystemService(JobScheduler::class.java)
                if (!enable) jobs.cancel(ID)
                else if (!scheduled(c)) {
                    val job = JobInfo.Builder(ID, ComponentName(c, GuardJob::class.java))
                        .setPeriodic(15 * 60_000L).setPersisted(true).build()
                    check(jobs.schedule(job) == JobScheduler.RESULT_SUCCESS)
                }
            }.onFailure { CaptureGuard.mark("scheduleError") }
        }
    }

    override fun onStartJob(params: JobParameters): Boolean {
        if (!CaptureGuard.enabled(this)) return false
        CaptureGuard.mark("job")
        if (NoticeListener.accessEnabled(this)) {
            if (!App.captureConnected) {
                Outages.waiting(this)
                NoticeListener.repair(this)
            } else Outages.connected(this)
            CaptureGuard.restore(this)
        } else Outages.pause(this)
        return false
    }
    override fun onStopJob(params: JobParameters) = false
}