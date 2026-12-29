package com.wuming.tv.core.design

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeSiteTitleTest {
    @Test fun homeCardBadgesHaveNoHeaderFallback() {
        assertEquals("鲨鱼资源", HomeSiteTitle.badge("(vpn)鲨鱼资源"))
        assertEquals("暴风", HomeSiteTitle.badge("暴风┃三级(vpn)"))
        assertEquals("電影", HomeSiteTitle.badge("電影 ｜ 三級（VPN）"))
        assertEquals("", HomeSiteTitle.badge("三級(vpn)"))
        assertEquals("", HomeSiteTitle.badge(null))
        assertEquals("來源 (HD)", HomeSiteTitle.badge("來源 (HD)"))
    }

    @Test fun hidesOnlyHomeMarkersAndCleansUpTheirDividers() {
        fun title(name: String?) = HomeSiteTitle.display(name, "來源", "無名")
        assertEquals("暴风", title("暴风┃三级(vpn)"))
        assertEquals("電影", title("電影 ｜ 三級（ VPN ）"))
        assertEquals("電影┃高清", title("電影┃三級┃高清(VpN)"))
        assertEquals("電影 高清", title("電影 (vpn) 高清"))
        assertEquals("VPN電影 (HD)", title("VPN電影 (HD)"))
        assertEquals("來源", title("(三級) (vpn)"))
        assertEquals("來源", title(null))
        assertEquals("無名", HomeSiteTitle.display("三级", "", "無名"))
    }
}
