package org.flowledger.app.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.ScrollView

import org.flowledger.app.capture.NoticeListener
import org.flowledger.app.capture.ScreenReader

class SetupActivity : Activity() {

    override fun onResume() {
        super.onResume()
        val authorized = NoticeListener.accessEnabled(this)
        val reading = getSystemService(AccessibilityManager::class.java)
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any {
                val service = it.resolveInfo.serviceInfo
                service.packageName == packageName && service.name == ScreenReader::class.java.name
            } == true

        val scroll = ScrollView(this).apply { setBackgroundColor(C.paper) }
        val box = column { setPadding(dp(16), dp(16), dp(16), dp(24)) }
        box.putCard(row {
            background = rrect(C.goldSoft, 24)
            setPadding(dp(15), dp(13), dp(13), dp(12))
            put(column {
                put(tv("设置向导", 23f, C.brandDeep, true).apply {
                    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
                })
                space(7)
                put(tv("开启通知使用权后，斤斤才能读取支付通知。", 14f, C.ink2))
            }, 0, weight = 1f)
            hspace(6)
            put(mascot(), dp(78), dp(78))
        })
        box.putCard(option(
            "通知使用权", "用于识别微信、支付宝和银行的动账通知。",
            "jinjin_cat_bills", if (authorized) "已授权" else "未授权", authorized
        ) { openSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) })
        box.putCard(option(
            "补全商户名", "可选。用于补全受支持的支付完成页上的商户名。",
            "jinjin_cat_receipt", if (reading) "已开启" else "未开启", reading
        ) { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) })
        box.putCard(option(
            "后台运行指南", "如果锁屏或划掉应用后频繁漏记，可以查看对应机型的设置。",
            "jinjin_cat_study", "查看", false
        ) {
            val guide = DeviceGuide.forDevice(Build.BRAND, Build.MANUFACTURER)
            Dialogs.show(this, guide.first + " 设置指南", guide.second,
                actions = listOf(Dialogs.Action("关闭"), Dialogs.Action("系统设置", primary = true) {
                    openSettings(Settings.ACTION_SETTINGS)
                }))
        })
        box.space(4)
        box.put(tv("返回账本", 14f, Color.WHITE, true, Gravity.CENTER).apply {
            background = rrect(C.brand, 16)
            minimumHeight = dp(48)
            pressFeedback()
            setOnClickListener {
                getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("onboarded", true).apply()
                finish()
            }
        })
        scroll.addView(box)
        applyLedgerInsets(scroll)
        setContentView(scroll)
    }

    private fun option(title: String, body: String, asset: String, status: String, active: Boolean,
        action: () -> Unit): View = card {
        put(row {
            put(sticker(asset).apply { background = rrect(C.paper, 13) }, dp(43), dp(43))
            hspace(10)
            put(column {
                put(tv(title, 15f, C.ink, true))
                space(4)
                put(tv(body, 12f, C.ink2))
            }, 0, weight = 1f)
            hspace(8)
            put(tv("$status ›", 12f, if (active) C.brand else C.ink2, active, Gravity.END))
        })
        minimumHeight = dp(52)
        pressFeedback()
        setOnClickListener { action() }
    }

    private fun openSettings(action: String) {
        runCatching { startActivity(Intent(action)) }
            .onFailure { Snack.show(this, "这台设备打不开这个设置页") }
    }
}
