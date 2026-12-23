package com.wuming.android.tv.edition

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wuming.android.tv.BuildConfig
import com.wuming.tv.core.source.EngineCompanionProtocol
import com.wuming.tv.engine.bridge.EngineClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in two-APK checks. A missing companion is an explicit skip, not native playback evidence. */
@RunWith(AndroidJUnit4::class)
class EngineCompanionInstrumentedTest {
    @Test fun matchingCompanionAnswersOverTheSignedBridgeWithoutAToken() {
        val client = EngineClient(InstrumentationRegistry.getInstrumentation().targetContext,
            BuildConfig.BUILD_TYPE == "verification")
        try {
            assumeTrue("Install the matching private companion before this two-APK check", client.available())
            assertEquals("ready", client.request(EngineCompanionProtocol.PING))
            assertThrows(java.io.IOException::class.java) {
                client.request(EngineCompanionProtocol.FETCH, "https://example.invalid/not-an-engine")
            }
            // A rejected request does not break the bound service.
            assertEquals("ready", client.request(EngineCompanionProtocol.PING))
        } finally { client.dispose() }
    }
    @Test fun playerUsesPublicUpdateHostingForEitherInstalledIdentity() {
        assertEquals("3togo/wuming-player", BuildConfig.UPDATE_REPOSITORY)
    }
}
