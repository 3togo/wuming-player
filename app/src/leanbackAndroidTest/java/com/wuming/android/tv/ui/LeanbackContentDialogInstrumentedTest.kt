package com.wuming.android.tv.ui

import android.view.KeyEvent
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.pressKey
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wuming.android.tv.R
import com.wuming.android.tv.ui.activity.SettingActivity
import com.wuming.android.tv.ui.dialog.ContentDialog
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LeanbackContentDialogInstrumentedTest {
    @Test fun synopsisIsVisibleAndBackDismisses() {
        TestActivityLauncher.launch(SettingActivity::class.java).use { scenario ->
            scenario.onActivity { ContentDialog.show(it, "Synopsis regression") }
            onView(withText("Synopsis regression")).check(matches(isDisplayed()))
            pressBack()
            onView(withText("Synopsis regression")).check(doesNotExist())
            scenario.onActivity { ContentDialog.show(it, "   ") }
            onView(withText(R.string.error_empty)).check(matches(isDisplayed()))
            onView(withText(R.string.error_empty)).perform(pressKey(KeyEvent.KEYCODE_DPAD_DOWN))
            onView(withText(R.string.dialog_close)).perform(pressKey(KeyEvent.KEYCODE_DPAD_CENTER))
            onView(withText(R.string.error_empty)).check(doesNotExist())
        }
    }

    @Test fun longSynopsisScrollsWithRemoteAndCanClose() {
        val synopsis = (1..100).joinToString("\n") { line -> "Synopsis line $line" }
        TestActivityLauncher.launch(SettingActivity::class.java).use { scenario ->
            scenario.onActivity { ContentDialog.show(it, synopsis) }
            onView(withId(R.id.text)).check(matches(isDisplayed()))
            repeat(5) { onView(withId(R.id.text)).perform(pressKey(KeyEvent.KEYCODE_DPAD_DOWN)) }
            onView(withId(R.id.text)).check { view, error ->
                if (error != null) throw error
                val scroll = view.parent as androidx.core.widget.NestedScrollView
                org.junit.Assert.assertTrue("Remote must scroll the synopsis", scroll.scrollY > 0)
            }
            pressBack()
            onView(withText(synopsis)).check(doesNotExist())
        }
    }
}
