package org.flowledger.app.ui

import android.content.Context
import android.view.View
import android.widget.ImageView

internal fun Context.sticker(name: String): ImageView =
    ImageView(this).apply {
        // Resources are linked by aapt2 independently of the Kotlin build.
        setImageResource(resources.getIdentifier(name, "drawable", packageName))
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

internal fun Context.mascot(): ImageView = sticker("jinjin_mascot")

internal fun Context.categoryArt(category: String): ImageView {
    val (asset, tint) = when (category.substringBefore('/')) {
        "餐饮" -> "food" to C.goldSoft
        "购物" -> "shopping" to 0xFFFBEAE3.toInt()
        "交通" -> "transit" to 0xFFE8F2EC.toInt()
        "生活缴费", "通讯" -> "bills" to 0xFFEAF2F7.toInt()
        "居住" -> "home" to 0xFFF3EEE2.toInt()
        "娱乐" -> "leisure" to 0xFFE9F2F8.toInt()
        "医疗" -> "health" to C.accentSoft
        "教育" -> "study" to 0xFFE8EFE4.toInt()
        "人情" -> "gift" to 0xFFFAECEE.toInt()
        "金融费用" -> "bank" to 0xFFEDF0E1.toInt()
        "工资" -> "salary" to C.goldSoft
        "理财收益" -> "growth" to C.brandSoft
        "收款" -> "income" to 0xFFF9F0DD.toInt()
        "退款" -> "refund" to C.brandSoft
        "其他收入" -> "coins" to C.goldSoft
        else -> "receipt" to 0xFFF4EEE5.toInt()
    }
    return sticker("jinjin_cat_$asset").apply {
        val padding = dp(4)
        setPadding(padding, padding, padding, padding)
        background = rrect(tint, 14)
    }
}
