package cn.local.subtimer

import android.app.*
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.Display
import android.widget.Toast
import kotlin.math.roundToInt

class TimerService : Service() {
    companion object {
        const val START = "cn.local.subtimer.START"
        const val EDIT = "cn.local.subtimer.EDIT"
        const val STOP = "cn.local.subtimer.STOP"
        const val CHANGED = "cn.local.subtimer.CHANGED"
        internal var onStateChanged: (() -> Unit)? = null
        var running = false
            private set
        var editing = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("point-sampler")
    private lateinit var sampler: Handler
    private lateinit var overlay: Overlay
    private val timers = List(2) { Cooldown() }
    private val detector = Detector()
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val size = Point()
    private var generation = 0
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { stopSelf() }
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (running && width > 0 && height > 0) resize(width, height)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        worker.start()
        sampler = Handler(worker.looper)
        overlay = Overlay(this, timers)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("timer", "替身计时", NotificationManager.IMPORTANCE_LOW)
        )
    }

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (!running) {
                try {
                    // 新会话必须先由用户授权，启动前台服务后才能取得投屏实例。
                    startForeground(1, notification())
                    val data = requireNotNull(intent.getParcelableExtra<Intent>("grant"))
                    projection = requireNotNull(getSystemService(MediaProjectionManager::class.java)
                        .getMediaProjection(Activity.RESULT_OK, data))
                    projection!!.registerCallback(callback, main)
                    running = true
                    updateScreen()
                } catch (_: RuntimeException) {
                    fail("无法开始采集，请重新授权屏幕共享")
                }
            }
            EDIT -> if (running) {
                editing = !editing
                render()
                notifyState()
            } else stopSelf()
            CHANGED -> if (running) render() else stopSelf()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        fun action(name: String, label: String): Notification.Action {
            val command = PendingIntent.getService(this, 0, Intent(this, TimerService::class.java)
                .setAction(name), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Action.Builder(null, label, command).build()
        }
        return Notification.Builder(this, "timer")
            .setSmallIcon(R.drawable.ic_timer).setContentTitle("替身计时器")
            .setContentText(when {
                editing -> "横屏校准中 · 识别已暂停"
                size.x > size.y -> "正在本机识别双方奥义点"
                else -> "等待横屏对局"
            })
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(action(EDIT, if (editing) "取消校准" else "调整与校准"))
            .addAction(action(STOP, "停止")).build()
    }

    private fun notifyState() {
        if (running) getSystemService(NotificationManager::class.java).notify(1, notification())
        onStateChanged?.invoke()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (running) updateScreen()
    }

    @Suppress("DEPRECATION")
    private fun updateScreen() {
        val real = Point()
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(real)
        resize(real.x, real.y)
    }

    private fun resize(width: Int, height: Int) {
        if (size.equals(width, height)) return
        size.set(width, height)
        render()
        notifyState()
    }

    private fun render() {
        if (!Settings.canDrawOverlays(this)) {
            fail("悬浮窗权限已关闭")
            return
        }
        try {
            overlay.show(size.x, size.y, editing) {
                editing = false
                render()
                notifyState()
            }
            resetReader()
            timers.forEach { it.resetBaseline() }
            if (size.x <= size.y || editing) return
            val height = (1280f * size.y / size.x).roundToInt()
            val dpi = (resources.displayMetrics.densityDpi * 1280f / size.x).roundToInt()
            val source = ImageReader.newInstance(1280, height, PixelFormat.RGBA_8888, 3)
            reader = source
            // Android 14 起每次授权只创建一个虚拟屏幕；旋转后复用并替换输出表面。
            val existing = display
            if (existing == null) {
                display = requireNotNull(projection!!.createVirtualDisplay("SubTimer", 1280, height, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, source.surface, null, null))
            } else {
                existing.resize(1280, height, dpi)
                existing.surface = source.surface
            }
            sampleFrames(source, Layout(prefs()), prefs().getInt("seconds", 15), generation)
        } catch (_: RuntimeException) {
            fail("无法显示悬浮窗或采集横屏画面，请检查权限后重试")
        }
    }

    private fun sampleFrames(source: ImageReader, layout: Layout, seconds: Int, session: Int) {
        val trackers = Array(2) { i ->
            val hint = if (layout.auto[i]) timers[i].slots ?: layout.slots[i] else layout.slots[i]
            SlotTracker(i, hint, layout.auto[i])
        }
        // 每次重建采集都重新判断转场，校准和竖屏暂停时间不计入点槽消失时长。
        val round = RoundSampler(timers, seconds)
        // 只分析最新帧；所有图像都在采样线程关闭，主线程只接收点槽读数和单调时间。
        source.setOnImageAvailableListener(object : ImageReader.OnImageAvailableListener {
            private var nextSample = 0L
            override fun onImageAvailable(reader: ImageReader) {
                try {
                    reader.acquireLatestImage()?.use { image ->
                        val now = SystemClock.elapsedRealtime()
                        if (now < nextSample) return
                        // 保留相邻帧的时间余量，避免在 60 Hz 下每次都多等一帧。
                        nextSample = if (now - nextSample >= 66L) now + 66L else nextSample + 66L
                        val plane = image.planes[0]
                        fun points(i: Int) = trackers[i].sample(detector, plane.buffer, image.width, image.height,
                            plane.rowStride, plane.pixelStride, now)
                        val left = points(0)
                        val right = points(1)
                        val bothMissing = !trackers[0].visible && !trackers[1].visible
                        main.post {
                            if (generation != session) return@post
                            round.sample(left, right, now, bothMissing)
                            overlay.refresh()
                        }
                    }
                } catch (_: RuntimeException) {
                    main.post { if (generation == session) fail("屏幕采集已中断，请重新开启") }
                }
            }
        }, sampler)
    }

    private fun resetReader() {
        generation++
        display?.surface = null
        reader?.let { old ->
            old.setOnImageAvailableListener(null, null)
            sampler.post { old.close() }
        }
        reader = null
    }

    private fun fail(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        editing = false
        overlay.clear()
        resetReader()
        display?.release()
        projection?.unregisterCallback(callback)
        projection?.stop()
        worker.quitSafely()
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifyState()
        super.onDestroy()
    }
}
