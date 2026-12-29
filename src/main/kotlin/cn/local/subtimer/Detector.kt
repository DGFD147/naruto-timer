package cn.local.subtimer

import java.nio.ByteBuffer
import kotlin.math.roundToInt

// 坐标以用户录屏的 1280 x 576 内容区域为基准，顺序从头像往屏幕中心。
data class Slots(val x: Float, val y: Float, val spacing: Float = 16.333334f) {
    fun center(index: Int, side: Int) = x + (if (side == 0) 1 else -1) * index * spacing

    companion object {
        fun default(side: Int) = Slots(if (side == 0) 194f else 1087f, 64f)
    }
}

class Detector {
    private val red = IntArray(35)
    private val green = IntArray(35)
    private val blue = IntArray(35)

    /** 从 RGBA 平面直接采样，避开行尾填充，不复制整帧。 */
    fun read(
        buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        side: Int, slots: Slots
    ): Int? {
        val y = (slots.y * height / 576).roundToInt()
        if (y !in 3 until height - 3 || pixelStride < 3) return null
        var lit = 0
        var gold = 0
        for (i in 0..3) {
            val x = (slots.center(i, side) * width / 1280).roundToInt()
            if (x !in 2 until width - 2) return null
            var n = 0
            for (dy in -3..3) {
                var p = buffer.position() + (y + dy) * rowStride + (x - 2) * pixelStride
                for (dx in -2..2) {
                    red[n] = buffer.get(p).toInt() and 255
                    green[n] = buffer.get(p + 1).toInt() and 255
                    blue[n++] = buffer.get(p + 2).toInt() and 255
                    p += pixelStride
                }
            }
            red.sort()
            green.sort()
            blue.sort()
            val r = red[17]
            val g = green[17]
            val b = blue[17]
            when {
                r > 165 && g > 115 && b < 140 -> gold++
                r < 175 && g > 145 && b > 176 && b - r > 55 -> {
                    // 从外向内连续点亮才有效，中间有空槽通常是特效干扰。
                    if (lit != i) return null
                    lit++
                }
                r < 90 && g < 125 && b < 165 && b - r > 25 -> Unit
                else -> return null
            }
        }
        // 满点会由蓝色切到金色，过渡帧不能当成消耗。
        return when {
            gold == 4 -> 4
            gold == 0 && lit < 4 -> lit
            else -> null
        }
    }
}

class Cooldown {
    var points: Int? = null
        private set
    var endMs = 0L
        private set
    var lengthMs = 0L
        private set
    private var lastValid = -1L
    private var candidate: Int? = null
    private var firstSeen = 0L
    private var count = 0

    fun resetBaseline() {
        points = null
        candidate = null
        count = 0
    }

    fun sample(value: Int?, now: Long, seconds: Int) {
        // 遮挡或断帧后仅重新建立基准，已经开始的冷却不受影响。
        if (now - lastValid > 500) resetBaseline()
        if (value == null) {
            count = 0
            return
        }
        lastValid = now
        if (candidate != value || count == 0) {
            firstSeen = now
            candidate = value
            count = 0
        }
        if (++count != 3) return
        val previous = points
        points = value
        if (previous != null && previous - value == 1 && firstSeen >= endMs) {
            lengthMs = seconds * 1000L
            endMs = firstSeen + lengthMs
        }
    }

    fun ready(now: Long) = endMs > 0 && now in endMs until endMs + 1000
}
