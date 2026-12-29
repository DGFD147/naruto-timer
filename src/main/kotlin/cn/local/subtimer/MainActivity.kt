package cn.local.subtimer

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.*
import android.widget.*

class MainActivity : Activity() {
    private lateinit var state: TextView
    private lateinit var start: Button
    private lateinit var edit: Button
    private lateinit var permission: Button
    private lateinit var content: LinearLayout
    private lateinit var panels: List<Panel>
    private val settings by lazy { prefs() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            if (Build.VERSION.SDK_INT >= 30) {
                if (Build.VERSION.SDK_INT < 35) window.setDecorFitsSystemWindows(false)
                setOnApplyWindowInsetsListener { view, insets ->
                    val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                    insets
                }
            }
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(28))
        }
        scroll.addView(content, FrameLayout.LayoutParams(
            minOf(dp(560), resources.displayMetrics.widthPixels), -2, Gravity.CENTER_HORIZONTAL))
        setContentView(scroll)
        content.addView(label("替身计时器", 25).apply {
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_timer, 0, 0, 0)
            compoundDrawablePadding = dp(10)
        })
        state = label("", 14, 0xffb4bbbf.toInt())
        content.addView(state, -1, dp(42))
        val preview = row().apply {
            gravity = Gravity.CENTER
            background = shape(0xff30363a.toInt())
        }
        panels = List(2) { i ->
            val timer = Cooldown()
            repeat(3) { timer.sample(3 - i, it * 67L, 15) }
            Panel(this, i, timer).also { preview.addView(it) }
        }
        preview.addOnLayoutChangeListener { v, l, _, r, _, oldL, _, oldR, _ ->
            if (r - l != oldR - oldL) updatePreview(v.width)
        }
        content.addView(preview, -1, dp(100))
        start = command("") {
            when {
                TimerService.running -> stopService(Intent(this, TimerService::class.java))
                !Settings.canDrawOverlays(this) -> overlayPermission()
                Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED -> requestPermissions(
                        arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
                else -> requestCapture()
            }
        }
        content.addView(start, block(16))
        section("计时设置")
        slider("替身冷却", "seconds", 5, 60, 15, " 秒")
        val enemy = Switch(this).apply {
            setText(R.string.enemy_only)
            textSize = 16f
            isChecked = settings.getBoolean("enemy", false)
            setOnCheckedChangeListener { _, checked ->
                settings.edit().putBoolean("enemy", checked).apply()
                updatePreview()
                changed()
            }
        }
        content.addView(enemy, -1, dp(52))
        section("悬浮窗")
        slider("面板大小", "size", 70, 150, 100, "%")
        slider("不透明度", "opacity", 30, 80, 75, "%")
        edit = command("调整位置与校准") {
            send(TimerService.EDIT)
            if (!TimerService.editing) moveTaskToBack(true)
        }
        content.addView(edit, block(8))
        section("系统权限")
        permission = command("") { overlayPermission() }
        content.addView(permission, block(0))
        content.addView(label("屏幕共享仅用于本机识别，不录制、不上传。", 13, 0xffb4bbbf.toInt())
            .apply { setPadding(0, dp(12), 0, 0) })
    }

    private fun updatePreview(width: Int = (panels.first().parent as View).width) {
        if (width == 0) return
        val size = width * 30 * settings.getInt("size", 100) / 10000
        panels.forEachIndexed { i, panel ->
            panel.visibility = if (i == 0 && settings.getBoolean("enemy", false)) View.GONE else View.VISIBLE
            panel.alpha = settings.getInt("opacity", 75) / 100f
            panel.layoutParams = LinearLayout.LayoutParams(size, size * 50 / 132).apply {
                setMargins(width / 50, 0, width / 50, 0)
            }
        }
    }

    private fun refresh() {
        val allowed = Settings.canDrawOverlays(this)
        val running = TimerService.running
        state.text = when {
            TimerService.editing -> "校准中 · 切换到横屏对局"
            running -> "已开启 · 横屏自动识别"
            !allowed -> "未开启 · 需要悬浮窗权限"
            else -> "未开启 · 等待屏幕共享授权"
        }
        start.text = when {
            running -> "停止计时"
            !allowed -> "授权悬浮窗"
            else -> "开启计时"
        }
        start.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (running) 0xffff999a.toInt() else mint)
        start.setTextColor(Color.rgb(20, 28, 28))
        permission.text = if (allowed) "悬浮窗权限 · 已允许" else "悬浮窗权限 · 未允许"
        edit.text = if (TimerService.editing) "取消校准" else "调整位置与校准"
        edit.isEnabled = running
        edit.alpha = if (running) 1f else .45f
    }

    override fun onStart() {
        super.onStart()
        TimerService.onStateChanged = ::refresh
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStop() {
        TimerService.onStateChanged = null
        super.onStop()
    }

    private fun overlayPermission() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, names, results)
        // 通知被拒绝时仍可通过主界面停止，屏幕授权仍需单独确认。
        if (code == 2) requestCapture()
    }

    @Suppress("DEPRECATION")
    private fun requestCapture() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34)
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else manager.createScreenCaptureIntent()
        startActivityForResult(intent, 1)
    }

    @Deprecated("系统屏幕采集授权结果")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK || data == null) return
        if (Settings.canDrawOverlays(this) && !TimerService.running) {
            startForegroundService(Intent(this, TimerService::class.java)
                .setAction(TimerService.START).putExtra("grant", data))
        }
    }

    private fun send(action: String) = startService(Intent(this, TimerService::class.java).setAction(action))
    private fun changed() {
        if (TimerService.running) send(TimerService.CHANGED)
    }

    private fun slider(title: String, key: String, low: Int, high: Int, initial: Int, unit: String) {
        val value = settings.getInt(key, initial)
        val number = label("$value$unit", 16, mint)
        content.addView(row().apply {
            addView(label(title, 16), LinearLayout.LayoutParams(0, -2, 1f))
            addView(number)
        }, -1, dp(30))
        content.addView(SeekBar(this).apply {
            contentDescription = title
            min = low
            max = high
            progress = value
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private var dragging = false
                override fun onProgressChanged(bar: SeekBar, n: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    number.text = getString(R.string.value_unit, n, unit)
                    settings.edit().putInt(key, n).apply()
                    updatePreview()
                    if (!dragging) changed()
                }
                override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(bar: SeekBar) { dragging = false; changed() }
            })
        }, -1, dp(48))
    }

    private fun section(title: String) {
        content.addView(View(this).apply { setBackgroundColor(0xff35383b.toInt()) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(18) })
        content.addView(label(title, 14, mint), -1, dp(48))
    }

    private fun label(value: String, sp: Int, color: Int = Color.WHITE) = TextView(this).apply {
        text = value
        textSize = sp.toFloat()
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun block(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun shape(fill: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(8).toFloat()
    }
    private fun command(title: String, action: () -> Unit) = Button(this).apply {
        text = title
        textSize = 16f
        isAllCaps = false
        minHeight = dp(50)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x44ffffff), shape(0xff2a2e30.toInt()), null)
        setOnClickListener { action() }
    }
}
