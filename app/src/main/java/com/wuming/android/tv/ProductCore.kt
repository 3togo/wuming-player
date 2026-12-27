package com.wuming.android.tv

import com.wuming.android.tv.utils.FontScale

/** Product identity must be available before any activity or grid is created. */
abstract class ProductCore {
    companion object {
        @JvmStatic fun isTv(): Boolean = BuildConfig.FLAVOR_mode == "leanback" || BuildConfig.FLAVOR_mode == "leanback_lite"

        @JvmStatic fun isMobile(): Boolean = !isTv()

        @JvmStatic fun getDeviceType(): Int = if (isTv()) 0 else 1

        @JvmStatic fun getNameTextSize(): Int = if (isTv()) FontScale.vodNameTv() else FontScale.vodName()

        @JvmStatic fun getBadgeTextSize(): Int = if (isTv()) FontScale.vodBadgeTv() else FontScale.vodBadge()
    }
}
