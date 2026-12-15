package org.flowledger.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 正文可以滚动，操作按钮始终留在底部。 */
object Dialogs {

    data class Action(
        val label: String,
        val primary: Boolean = false,
        /** 破坏性操作（删除、清空）用红色，iOS 的惯例。 */
        val destructive: Boolean = false,
        /** 点完是否自动关闭。校验失败需要保留对话框时传 false。 */
        val dismiss: Boolean = true,
        val onClick: (Dialog) -> Unit = {}
    )

    fun show(
        activity: Activity,
        title: String? = null,
        message: String? = null,
        content: View? = null,
        actions: List<Action> = emptyList()
    ): Dialog {
        val card = activity.column { }

        val body = activity.column {
            setPadding(activity.dp(22), activity.dp(22), activity.dp(22), activity.dp(18))
        }
        if (!title.isNullOrEmpty()) {
            body.put(activity.tv(title, 20f, C.ink, true))
        }
        if (!message.isNullOrEmpty()) {
            if (!title.isNullOrEmpty()) body.space(8)
            body.put(
                activity.tv(message, 14f, C.ink2).apply {
                    setLineSpacing(activity.dp(4).toFloat(), 1f)
                }
            )
        }
        if (content != null) {
            if (!title.isNullOrEmpty() || !message.isNullOrEmpty()) body.space(14)
            body.put(content)
        }
        val scroll = ScrollView(activity).apply {
            addView(body)
        }
        // WRAP_CONTENT keeps short alerts compact. The weight lets the body shrink
        // first when the window is constrained, including when the keyboard is up.
        card.put(scroll, weight = 1f)

        val dialog = activity.frostedDialog()

        if (actions.isNotEmpty()) {
            card.rule(0x4D92AB9B)
            val footer = activity.column {
                setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(16))
            }
            if (actions.size == 2) {
                footer.put(activity.row { gravity = Gravity.TOP }.apply {
                    put(actionButton(activity, dialog, actions[0]), 0, weight = 1f)
                    hspace(8)
                    put(actionButton(activity, dialog, actions[1]), 0, weight = 1f)
                })
            } else {
                actions.forEachIndexed { index, action ->
                    if (index > 0) footer.space(8)
                    footer.put(actionButton(activity, dialog, action))
                }
            }
            card.put(footer)
        }

        dialog.window?.apply {
            @Suppress("DEPRECATION")
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setContentView(card)
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        val availableWidth = activity.window.decorView.width.takeIf { it > 0 }
            ?: activity.resources.displayMetrics.widthPixels
        val width = minOf(activity.dp(380), (availableWidth * 0.90f).toInt())
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        return dialog
    }

    private fun actionButton(activity: Activity, dialog: Dialog, action: Action): View {
        val background = when {
            action.destructive -> C.accent
            action.primary -> C.brand
            else -> 0xBFFFFFFF.toInt()
        }
        val color = if (action.primary || action.destructive) Color.WHITE else C.ink2
        return activity.tv(action.label, 14f, color, true, Gravity.CENTER).apply {
            minimumHeight = activity.dp(48)
            setPadding(activity.dp(10), activity.dp(10), activity.dp(10), activity.dp(10))
            setBackground(activity.rrect(background, 13))
            pressFeedback()
            setOnClickListener {
                action.onClick(dialog)
                if (action.dismiss) dialog.dismiss()
            }
        }
    }

    /** 列表型对话框：每行约 48dp 触达高度，行间细线，点完即关。 */
    fun list(
        activity: Activity,
        title: String,
        items: List<String>,
        onPick: (Int) -> Unit
    ): Dialog {
        var picker: ((Int) -> Unit)? = null
        val list = activity.column { }
        items.forEachIndexed { index, label ->
            list.put(
                activity.tv(label, 14f, C.ink).apply {
                    setPadding(activity.dp(2), activity.dp(14), activity.dp(2), activity.dp(14))
                    pressFeedback()
                    setOnClickListener { picker?.invoke(index) }
                }
            )
            if (index != items.lastIndex) list.rule()
        }

        val dialog = show(activity, title = title, content = list)
        // 只能在 show 之后才拿得到 dialog；用户能点到的时候它一定已经赋值
        picker = { which ->
            dialog.dismiss()
            onPick(which)
        }
        return dialog
    }
}

/**
 * 应用内轻提示。
 *
 * 不用系统 `Toast` 的理由：它跟随系统主题的圆角与底色，和界面不是一套；
 * 而且系统 Toast 在部分 ROM 上会带图标、位置也飘忽。
 * 这里固定成一枚深色药丸，停在底部导航上方，2.2 秒后自动淡出。
 */
object Snack {

    private const val DURATION_MS = 2200L

    fun show(activity: Activity, message: String) {
        showIn(activity.window?.decorView as? ViewGroup, activity, message)
    }

    /** 对话框打开时的提示必须挂在对话框自己的窗口上，否则会被对话框挡住。 */
    fun showInDialog(dialog: Dialog, activity: Activity, message: String) {
        showIn(dialog.window?.decorView as? ViewGroup, activity, message)
    }

    private fun showIn(decor: ViewGroup?, activity: Activity, message: String) {
        if (decor == null) return
        val pill = TextView(activity).apply {
            text = message
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setBackground(activity.rrect(0xF2171B1E.toInt(), 22))
            setPadding(activity.dp(18), activity.dp(11), activity.dp(18), activity.dp(11))
            alpha = 0f
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        ).apply { bottomMargin = activity.dp(84) }

        decor.addView(pill, lp)
        pill.animate().alpha(1f).setDuration(160).start()
        pill.postDelayed({
            pill.animate().alpha(0f).setDuration(220).withEndAction {
                decor.removeView(pill)
            }.start()
        }, DURATION_MS)
    }
}
