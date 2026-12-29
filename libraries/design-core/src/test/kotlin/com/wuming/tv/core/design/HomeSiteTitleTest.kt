package com.wuming.tv.core.design

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeSiteTitleTest {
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
