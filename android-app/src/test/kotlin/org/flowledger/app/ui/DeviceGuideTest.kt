package org.flowledger.app.ui

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeviceGuideTest {
    @Test fun brandOrManufacturerMatch() {
        val groups = mapOf(
            "vivo iQOO" to "vivo", "Xiaomi REDMI POCO" to "小米",
            "OPPO realme OnePlus" to "OPPO", "HONOR" to "荣耀",
            "HUAWEI" to "华为", "Samsung" to "三星", "Google" to "Google",
            "other" to "通用"
        )
        for ((group, title) in groups) for (name in group.split(" ")) {
            assertTrue(DeviceGuide.forDevice(" $name ", "").first.startsWith(title), name)
            assertTrue(DeviceGuide.forDevice("", name).first.startsWith(title), name)
        }
    }
}