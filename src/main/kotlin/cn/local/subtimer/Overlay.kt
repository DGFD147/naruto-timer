package cn.local.subtimer

import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.os.SystemClock
import android.view.*
import android.widget.*
import kotlin.math.roundToInt

internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
internal fun Context.prefs() = getSharedPreferences("timer", Context.MODE_PRIVATE)
internal val mint = Color.rgb(98, 219, 175)

internal class Layout(prefs: SharedPreferences) {
    val auto = BooleanArray(2) { prefs.getBoolean("auto$it", true) }
    val slots = Array(2) { i ->
        val default = Slots.default(i)
        Slots(prefs.getFloat("x$i", default.x), prefs.getFloat("y$i", default.y),
            prefs.getFloat("step$i", default.spacing), if (prefs.getInt("capacity$i", 4) == 6) 6 else 4)
    }
    val centers = Array(2) { i ->
        PointF(prefs.getFloat("cx$i", if (i == 0) .215f else .785f), prefs.getFloat("cy$i", .29f))
    }

    fun save(prefs: SharedPreferences) {
        prefs.edit().apply {
            for (i in 0..1) {
                putBoolean("auto$i", auto[i]).putInt("capacity$i", slots[i].capacity)
                putFloat("x$i", slots[i].x).putFloat("y$i", slots[i].y).putFloat("step$i", slots[i].spacing)
                putFloat("cx$i", centers[i].x).putFloat("cy$i", centers[i].y)
            }
        }.apply()
    }
}

internal class Panel @JvmOverloads constructor(
    context: Context, private val side: Int = 0, private val timer: Cooldown = Cooldown()
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mono = Typeface.create("monospace", Typeface.BOLD)
    private val digits = "00.00".toCharArray()
    private val player = "${side + 1}P"

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.elapsedRealtime()
        val ms = timer.endMs - now
        val ready = timer.ready(now)
        val color = when {
            ms > 8000 -> mint
            ms > 3000 -> 0xffffd36b.toInt()
            ms > 0 || ready -> 0xffff7379.toInt()
            else -> Color.WHITE
        }
        canvas.scale(width / 132f, height / 50f)
        paint.color = 0xdf12161b.toInt()
        canvas.drawRoundRect(1f, 1f, 131f, 49f, 10f, 10f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.3f
        paint.color = 0x99ffffff.toInt()
        canvas.drawRoundRect(1f, 1f, 131f, 49f, 10f, 10f, paint)
        paint.style = Paint.Style.FILL
        paint.color = if (side == 0) 0xff69d6ff.toInt() else 0xffff9286.toInt()
        canvas.drawCircle(11f, 13f, 2.7f, paint)
        paint.typeface = mono
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 13f
        paint.color = Color.WHITE
        canvas.drawText(player, 18f, 18f, paint)
        val capacity = timer.slots?.capacity ?: 4
        for (i in 0 until capacity) {
            paint.style = if (i < (timer.points ?: 0)) Paint.Style.FILL else Paint.Style.STROKE
            canvas.drawCircle(12f + (if (capacity == 6) 7f else 9f) * i, 30f, 2.7f, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.textAlign = Paint.Align.RIGHT
        paint.textSize = 23f
        if (ms > 0) {
            val ticks = ((ms + 9) / 10).toInt()
            digits[0] = '0' + ticks / 1000
            digits[1] = '0' + ticks / 100 % 10
            digits[3] = '0' + ticks / 10 % 10
            digits[4] = '0' + ticks % 10
            canvas.drawText(digits, 0, 5, 122f, 32f, paint)
        } else {
            canvas.drawText(if (ready) "好了" else timer.points?.toString() ?: "--", 122f, 32f, paint)
        }
        val fraction = when {
            ms > 0 -> ms.toFloat() / timer.lengthMs
            ready -> 1f
            else -> (timer.points ?: 0).toFloat() / capacity
        }
        paint.color = 0x44ffffff
        canvas.drawRoundRect(9f, 40f, 123f, 43f, 1.5f, 1.5f, paint)
        paint.color = color
        canvas.drawRoundRect(9f, 40f, 9f + fraction * 114, 43f, 1.5f, 1.5f, paint)
        if (ms > 0 || ready) postInvalidateOnAnimation()
    }
}

/** 正常模式只创建两个独立的小窗口。全屏可交互窗口只用于用户主动校准。 */
internal class Overlay(private val context: Context, private val timers: List<Cooldown>) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val views = mutableListOf<View>()
    private val prefs = context.prefs()

    fun clear() {
        views.forEach { if (it.parent != null) wm.removeViewImmediate(it) }
        views.clear()
    }

    fun refresh() = views.forEach { it.invalidate() }

    private fun params(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
    }

    private fun add(view: View, params: WindowManager.LayoutParams) {
        wm.addView(view, params)
        views.add(view)
    }

    fun show(width: Int, height: Int, edit: Boolean, finish: () -> Unit) {
        clear()
        if (width <= height) return
        val layout = Layout(prefs)
        val detected = Array(2) { i -> timers[i].slots ?: layout.slots[i] }
        for (i in 0..1) {
            if (layout.auto[i]) layout.slots[i] = detected[i]
        }
        val w = (width * .124f * prefs.getInt("size", 100) / 100).roundToInt()
        val h = (w * 50f / 132).roundToInt()
        val opacity = prefs.getInt("opacity", 75) / 100f
        val panels = Array(2) { Panel(context, it, timers[it]) }
        fun left(i: Int) = (layout.centers[i].x * width - w / 2).roundToInt()
            .coerceIn(i * width / 2, (i + 1) * width / 2 - w)
        fun top(i: Int) = (layout.centers[i].y * height - h / 2).roundToInt()
            .coerceIn((layout.slots[i].y * height / 576).roundToInt() + height / 32, height - h)
        if (!edit) {
            for (i in 0..1) {
                if (i == 0 && prefs.getBoolean("enemy", false)) continue
                add(panels[i], params(w, h).apply {
                    flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    alpha = opacity.coerceAtMost(.8f)
                    x = left(i)
                    y = top(i)
                })
            }
            return
        }

        val editor = FrameLayout(context)
        val guides = object : View(context) {
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = context.dp(1).toFloat()
                color = mint
            }
            override fun onDraw(canvas: Canvas) {
                layout.slots.forEachIndexed { i, slots ->
                    for (j in 0 until slots.capacity) {
                        canvas.drawCircle(slots.center(j, i) * width / 1280, slots.y * height / 576,
                            width * .0055f, pen)
                    }
                }
            }
        }
        editor.addView(guides)
        fun position() {
            panels.forEachIndexed { i, panel ->
                panel.x = left(i).toFloat()
                panel.y = top(i).toFloat()
            }
            guides.invalidate()
        }
        panels.forEachIndexed { i, panel ->
            panel.alpha = opacity
            editor.addView(panel, w, h)
            drag(panel) { dx, dy ->
                layout.centers[i].set((panel.x + dx + w / 2) / width, (panel.y + dy + h / 2) / height)
                position()
            }
        }
        var selected = 0
        val tools = LinearLayout(context).apply { setBackgroundColor(0xed181a1d.toInt()) }
        fun button(label: String, action: Button.() -> Unit): Button {
            return Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                text = label
                setTextColor(mint)
                setOnClickListener { action() }
                tools.addView(this)
            }
        }
        fun modeLabel(): String {
            val mode = when {
                layout.auto[selected] -> "自动识别"
                layout.slots[selected].capacity == 4 -> "锁定四豆"
                else -> "锁定六豆"
            }
            return "${selected + 1}P $mode"
        }
        val mode = button(modeLabel()) {
            val slot = layout.slots[selected]
            when {
                layout.auto[selected] -> {
                    layout.auto[selected] = false
                    layout.slots[selected] = slot.copy(capacity = 4)
                }
                slot.capacity == 4 -> layout.slots[selected] = slot.copy(capacity = 6)
                else -> {
                    layout.auto[selected] = true
                    layout.slots[selected] = detected[selected]
                }
            }
            text = modeLabel()
            position()
        }
        drag(guides, { x ->
            selected = if (x < width / 2) 0 else 1
            mode.text = modeLabel()
        }) { dx, dy ->
            val slot = layout.slots[selected]
            val low = if (selected == 0) 12f else 740f
            layout.slots[selected] = slot.copy(x = (slot.x + dx * 1280 / width).coerceIn(low, low + 528),
                y = (slot.y + dy * 576 / height).coerceIn(12f, 172f))
            position()
        }
        fun spacing(delta: Float) {
            val s = layout.slots[selected]
            layout.slots[selected] = s.copy(spacing = (s.spacing + delta).coerceIn(9f, 26f))
            guides.invalidate()
        }
        button("间距 −") { spacing(-.5f) }
        button("间距 +") { spacing(.5f) }
        button("重置") {
            for (i in 0..1) {
                layout.auto[i] = true
                layout.slots[i] = Slots.default(i)
                layout.centers[i].set(if (i == 0) .215f else .785f, .29f)
            }
            mode.text = modeLabel()
            position()
        }
        button("取消") { finish() }
        button("保存") { layout.save(prefs); finish() }
        editor.addView(tools, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = context.dp(20) })
        position()
        add(editor, params(-1, -1))
    }

    private fun drag(view: View, down: (Float) -> Unit = {}, move: (Float, Float) -> Unit) {
        var x = 0f
        var y = 0f
        var moved = false
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    moved = false
                    down(event.rawX)
                }
                MotionEvent.ACTION_MOVE -> {
                    moved = true
                    move(event.rawX - x, event.rawY - y)
                }
                MotionEvent.ACTION_UP -> if (!moved) target.performClick()
            }
            x = event.rawX
            y = event.rawY
            true
        }
    }
}
