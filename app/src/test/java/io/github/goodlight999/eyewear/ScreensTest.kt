package io.github.goodlight999.eyewear

import android.os.Looper
import io.github.goodlight999.eyewear.ui.DiagnosticsActivity
import io.github.goodlight999.eyewear.ui.MainActivity
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** 画面を開いて描いても落ちないか（権限がないまま開いた場合も含む）。 */
@RunWith(RobolectricTestRunner::class)
class ScreensTest {
    @Test fun mainScreenOpensWithoutPermissions() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(c.get().isFinishing)
        c.pause().stop().destroy()
    }

    @Test fun diagnosticsScreenOpensAndClosesTheInputTest() {
        val c = Robolectric.buildActivity(DiagnosticsActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(c.get().isFinishing)
        c.pause().stop().destroy()
        assertFalse(AppState.inputTest.value)
    }
}
