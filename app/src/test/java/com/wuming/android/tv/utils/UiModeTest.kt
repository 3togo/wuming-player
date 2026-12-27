package com.wuming.android.tv.utils

import com.wuming.android.tv.BuildConfig
import com.wuming.android.tv.ProductCore
import org.junit.Assert.assertEquals
import org.junit.Test

class UiModeTest {
    @Test fun bothTvPackagesUseRemoteControlsAndMobileUsesTouchLayouts() {
        val tv = when (BuildConfig.FLAVOR_mode) {
            "leanback", "leanback_lite" -> true
            "mobile" -> false
            else -> error("Specify input and layout behavior for the new mode")
        }
        assertEquals(if (tv) 0 else 1, ProductCore.getDeviceType())
        assertEquals(tv, Util.isLeanback())
        assertEquals(!tv, Util.isMobile())
    }
}
