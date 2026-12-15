package org.flowledger.app.ui

object DeviceGuide {
    fun forDevice(brand: String, manufacturer: String): Pair<String, String> {
        val names = setOf(brand.lowercase().trim(), manufacturer.lowercase().trim())
        fun has(vararg values: String) = values.any { it in names }
        return when {
            has("vivo", "iqoo") -> "vivo / iQOO" to "搜索「自启动」，允许本应用启动。\n在「后台耗电管理」中允许后台耗电。\n若多任务卡片支持锁定，可锁定本应用。"
            has("xiaomi", "redmi", "poco") -> "小米 / Redmi" to "检查「自启动」或「后台自启动」。\n查看本应用的省电策略，频繁断线时可选择无限制。\n检查最近任务中的应用锁定。"
            has("oppo", "realme", "oneplus") -> "OPPO 系列" to "检查应用启动管理中的「自启动」。\n在应用耗电管理中检查「允许后台活动」或「允许后台运行」。"
            has("honor") -> "荣耀" to "搜索「应用启动管理」，检查本应用。若自动管理影响监听，可改手动管理，允许自启动和后台活动。"
            has("huawei") -> "华为" to "在「应用启动管理」中检查自启动和后台活动。\n如频繁断线，检查「电池优化」对本应用的限制。"
            has("samsung") -> "三星" to "在电池设置中检查「后台使用限制」。\n从休眠和深度休眠列表中移除本应用，必要时加入从不休眠列表。"
            has("google") -> "Google" to "在应用详情中查看「应用耗电量」，允许后台使用。若频繁断线，可检查电池用量是否受限。"
            else -> "通用 Android" to "在应用详情中检查电池与后台运行限制。\n如果系统提供自启动管理，请检查本应用的自启动权限。"
        }
    }
}