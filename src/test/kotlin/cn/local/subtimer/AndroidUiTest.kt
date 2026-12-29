package cn.local.subtimer

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.Switch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidUiTest {
    private fun children(view: View): List<View> = if (view is ViewGroup)
        (0 until view.childCount).flatMap { children(view.getChildAt(it)) }
    else listOf(view)

    @Test fun settingsAndPreview() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val views = children(activity.window.decorView)
        assertTrue(views.filterIsInstance<Button>().any { it.text == "授权悬浮窗" })
        val panels = views.filterIsInstance<Panel>()
        assertEquals(2, panels.size)
        views.filterIsInstance<Switch>().single().performClick()
        assertTrue(activity.prefs().getBoolean("enemy", false))
        assertEquals(View.GONE, panels.first().visibility)
        assertEquals(View.VISIBLE, panels.last().visibility)
        controller.pause().stop().destroy()
        assertNull(TimerService.onStateChanged)
    }

    @Test @Config(qualifiers = "w890dp-h400dp-land")
    fun gameWindowsAndCalibration() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(WindowManager::class.java)
        val wm = Shadow.extract<ShadowWindowManagerImpl>(manager)
        val overlay = Overlay(app, List(2) { Cooldown() })
        fun params() = wm.views.map { it.layoutParams as WindowManager.LayoutParams }
        overlay.show(2800, 1260, false) {}
        assertEquals(2, params().size)
        params().forEach {
            assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, it.type)
            assertTrue(it.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
            assertTrue(it.alpha <= .8f)
            assertTrue(it.y > 140)
        }
        app.prefs().edit().putBoolean("enemy", true).apply()
        overlay.show(2800, 1260, false) {}
        assertTrue(params().single().x > 1400)
        var finished = false
        overlay.show(2800, 1260, true) { finished = true }
        assertEquals(0, params().single().flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        val buttons = children(wm.views.single()).filterIsInstance<Button>()
        buttons.single { it.text == "间距 +" }.performClick()
        buttons.single { it.text == "保存" }.performClick()
        assertTrue(finished)
        assertEquals(Slots.default(0).spacing + .5f, Layout(app.prefs()).slots[0].spacing, .001f)
        overlay.show(1260, 2800, false) {}
        assertTrue(wm.views.isEmpty())
    }
}
