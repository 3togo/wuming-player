package com.wuming.android.tv.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wuming.android.tv.R
import com.wuming.android.tv.api.SiteApi
import com.wuming.android.tv.event.ConfigEvent
import com.wuming.android.tv.setting.DisplaySettings
import com.wuming.android.tv.setting.PlayerSettings
import com.wuming.android.tv.ui.activity.SettingActivity
import com.wuming.android.tv.ui.activity.VideoActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LeanbackWallpaperPreviewInstrumentedTest {
    @Test fun defaultWallpaperButtonChangesVisibleBackground() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        // Keep these tests in their own target-app tasks. The TV firmware can
        // stop the verification process while AndroidX's for-result host is foregrounded.
        val intent = Intent(context, SettingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        ActivityScenario.launch<SettingActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val original = DisplaySettings.getWall()
                val type = DisplaySettings.getWallType()
                try {
                    DisplaySettings.putWall(1)
                    DisplaySettings.putWallType(0)
                    ConfigEvent.wall()
                    val wall = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                    fun pixels(): IntArray {
                        val bitmap = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bitmap)
                        canvas.scale(64f / wall.width, 36f / wall.height)
                        wall.draw(canvas)
                        val result = IntArray(64 * 36)
                        bitmap.getPixels(result, 0, 64, 0, 0, 64, 36)
                        bitmap.recycle()
                        return result
                    }
                    assertTrue(wall.width > 0 && wall.height > 0)
                    val before = pixels()
                    assertTrue(activity.findViewById<View>(R.id.wallDefault).performClick())
                    assertEquals(2, DisplaySettings.getWall())
                    assertFalse("Opaque tint hid the wallpaper change", before.contentEquals(pixels()))
                } finally {
                    DisplaySettings.putWall(original)
                    DisplaySettings.putWallType(type)
                    ConfigEvent.wall()
                }
            }
        }
    }

    @Test fun previewHidesInformationAndClockAfterFullscreenAndRefresh() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(context, VideoActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            .putExtra("key", SiteApi.PUSH).putExtra("id", "http://127.0.0.1:1/preview-test.mp4")
            .putExtra("name", "Preview overlay regression")
        ActivityScenario.launch<VideoActivity>(intent).use { scenario ->
            awaitPreview(scenario)
            scenario.onActivity { activity ->
                val mode = PlayerSettings.getVideoInfo()
                fun invoke(name: String) {
                    VideoActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
                }
                try {
                    PlayerSettings.putVideoInfo(0)
                    val preview = activity.findViewById<View>(R.id.video)
                    fun assertWhiteFocusBorder() {
                        assertTrue(preview.requestFocus())
                        assertSame(preview, activity.currentFocus)
                        val border = requireNotNull(preview.foreground)
                        border.state = preview.drawableState
                        val bitmap = Bitmap.createBitmap(200, 120, Bitmap.Config.ARGB_8888)
                        try {
                            val originalBounds = android.graphics.Rect(border.bounds)
                            try {
                                border.setBounds(0, 0, bitmap.width, bitmap.height)
                                border.draw(Canvas(bitmap))
                                for ((x, y) in listOf(100 to 0, 0 to 60, 199 to 60, 100 to 119)) {
                                    assertEquals("Preview border at ($x,$y)", Color.WHITE, bitmap.getPixel(x, y))
                                }
                            } finally { border.bounds = originalBounds }
                        } finally { bitmap.recycle() }
                    }
                    assertWhiteFocusBorder()
                    repeat(3) {
                        invoke("enterFullscreen")
                        assertNull("Fullscreen must have no preview border", preview.foreground)
                        invoke("exitFullscreen")
                        assertWhiteFocusBorder()
                    }
                    fun assertHidden() {
                        assertEquals(View.GONE, activity.findViewById<View>(R.id.videoInfo).visibility)
                        assertEquals(View.GONE, activity.findViewById<View>(R.id.videoClock).visibility)
                    }
                    assertHidden()
                    invoke("updateVideoInfo")
                    assertHidden()
                    invoke("hideInfo")
                    assertHidden()
                } finally { PlayerSettings.putVideoInfo(mode) }
            }
        }
    }

    private fun awaitPreview(scenario: ActivityScenario<VideoActivity>) {
        // RESUMED can precede asynchronous detail delivery and the first content layout.
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var details = ""
        do {
            var ready = false
            scenario.onActivity { activity ->
                val preview = activity.findViewById<View>(R.id.video)
                ready = preview.isShown && preview.width > 0 && preview.height > 0
                details = "shown=${preview.isShown}, size=${preview.width}x${preview.height}"
            }
            if (ready) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Preview did not become visible and laid out ($details)")
    }
}
