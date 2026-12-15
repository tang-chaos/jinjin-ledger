package org.flowledger.app.ui

import android.annotation.TargetApi
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import java.util.function.Consumer

fun Context.glassSurface(radiusDp: Int, translucent: Boolean): GradientDrawable =
    GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        if (translucent) intArrayOf(0xBFFFFFFF.toInt(), 0xDFE6F4EB.toInt())
        else intArrayOf(0xFFFCFFFD.toInt(), 0xFFEAF4ED.toInt())
    ).apply {
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(1), if (translucent) 0xE8FFFFFF.toInt() else C.line)
    }

/** 只录制导航所覆盖的区域及模糊半径，文本与图标由上层照常绘制。 */
@TargetApi(31)
class GlassBackdrop(context: Context) {
    private val radius = context.dp(13)
    private val margin = radius * 2
    private val node = RenderNode("Ledger navigation backdrop").apply {
        setRenderEffect(RenderEffect.createBlurEffect(radius.toFloat(), radius.toFloat(), Shader.TileMode.CLAMP))
    }
    private val sourceLocation = IntArray(2)
    private val glassLocation = IntArray(2)

    fun draw(canvas: Canvas, source: View, glass: View): Boolean {
        if (!canvas.isHardwareAccelerated || source.width == 0 || source.height == 0 ||
            glass.width == 0 || glass.height == 0
        ) return false

        source.getLocationInWindow(sourceLocation)
        glass.getLocationInWindow(glassLocation)
        node.setPosition(-margin, -margin, glass.width + margin, glass.height + margin)
        val recording = node.beginRecording()
        try {
            recording.drawColor(C.paper)
            recording.translate(
                (margin + sourceLocation[0] - glassLocation[0]).toFloat(),
                (margin + sourceLocation[1] - glassLocation[1]).toFloat()
            )
            source.draw(recording)
        } finally {
            node.endRecording()
        }
        canvas.drawRenderNode(node)
        return true
    }
}

/** 系统可能在节电模式下关闭窗口模糊，届时加深弹窗底色。 */
fun Activity.frostedDialog(): Dialog {
    val theme = resources.getIdentifier("LedgerGlassDialog", "style", packageName)
    val dialog = Dialog(this, theme)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val window = dialog.window ?: return dialog
    window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    window.setBackgroundDrawable(glassSurface(26, translucent = false))
    window.setDimAmount(0.38f)
    if (Build.VERSION.SDK_INT >= 31) observeWindowBlur(window)
    return dialog
}

@TargetApi(31)
private fun Activity.observeWindowBlur(window: Window) {
    val manager = getSystemService(WindowManager::class.java)
    val listener = Consumer<Boolean> { enabled ->
        window.setBackgroundDrawable(glassSurface(26, translucent = enabled))
        window.setBackgroundBlurRadius(if (enabled) dp(24) else 0)
        window.setDimAmount(if (enabled) 0.28f else 0.38f)
    }
    window.decorView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            manager.addCrossWindowBlurEnabledListener(listener)
        }

        override fun onViewDetachedFromWindow(view: View) {
            manager.removeCrossWindowBlurEnabledListener(listener)
        }
    })
}
