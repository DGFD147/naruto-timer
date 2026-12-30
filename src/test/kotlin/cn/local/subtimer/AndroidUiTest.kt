package cn.local.subtimer

import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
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

    @Test fun panelUsesDetectedCapacity() {
        for (capacity in listOf(4, 6)) {
            val timer = Cooldown()
            val slots = Slots.default(0).copy(capacity = capacity)
            repeat(3) { timer.accept(Reading(slots, 3, 100), it * 67L, 15) }
            val panel = Panel(RuntimeEnvironment.getApplication(), 0, timer)
            val dots = mutableListOf<Paint.Style>()
            var barWidth = 0f
            panel.layout(0, 0, 132, 50)
            panel.draw(object : Canvas() {
                override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
                    if (cy == 30f) dots.add(paint.style)
                }
                override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float,
                                           rx: Float, ry: Float, paint: Paint) {
                    if (top == 40f) barWidth = right - left
                }
            })
            assertEquals(capacity, dots.size)
            assertEquals(3, dots.count { it == Paint.Style.FILL })
            assertEquals(114f * 3 / capacity, barWidth, .01f)
        }
    }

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
        val timers = List(2) { Cooldown() }
        val detected = Slots(224f, 62f, 16.5f, 6)
        timers[0].accept(Reading(detected, 5, 100), 0, 15)
        val overlay = Overlay(app, timers)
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
        val mode = buttons.single { it.text == "1P 自动识别" }
        val guides = (wm.views.single() as ViewGroup).getChildAt(0)
        fun select(x: Float) {
            val event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, 300f, 0)
            guides.dispatchTouchEvent(event)
            event.recycle()
        }
        select(2400f)
        assertEquals("2P 自动识别", mode.text)
        mode.performClick()
        assertEquals("2P 锁定四豆", mode.text)
        mode.performClick()
        assertEquals("2P 锁定六豆", mode.text)
        select(100f)
        assertEquals("1P 自动识别", mode.text)
        buttons.single { it.text == "间距 +" }.performClick()
        buttons.single { it.text == "保存" }.performClick()
        assertTrue(finished)
        val saved = Layout(app.prefs())
        assertTrue(saved.auto[0])
        assertEquals(detected.copy(spacing = 17f), saved.slots[0])
        assertFalse(saved.auto[1])
        assertEquals(6, saved.slots[1].capacity)
        overlay.show(2800, 1260, true) {}
        val reopened = children(wm.views.single()).filterIsInstance<Button>()
        reopened.single { it.text == "重置" }.performClick()
        reopened.single { it.text == "取消" }.performClick()
        assertFalse(Layout(app.prefs()).auto[1])
        overlay.show(1260, 2800, false) {}
        assertTrue(wm.views.isEmpty())
    }
}
