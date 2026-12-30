package cn.local.subtimer

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

// 坐标以用户录屏的 1280 x 576 内容区域为基准，顺序从头像往屏幕中心。
data class Slots(val x: Float, val y: Float, val spacing: Float = 16.333334f, val capacity: Int = 4) {
    fun center(index: Int, side: Int) = x + (if (side == 0) 1 else -1) * index * spacing

    fun matches(other: Slots) = capacity == other.capacity && abs(x - other.x) <= 3 &&
        abs(y - other.y) <= 3 && abs(spacing - other.spacing) <= 1

    companion object {
        fun default(side: Int) = Slots(if (side == 0) 194f else 1087f, 64f)
    }
}

internal data class Reading(val slots: Slots, val points: Int?, val confidence: Int = 0)

class Detector {
    private val red = IntArray(35)
    private val green = IntArray(35)
    private val blue = IntArray(35)

    // 空槽与亮豆都参与定位，红金变色不改变点数。
    private fun classify(r: Int, g: Int, b: Int): Int = when {
        r < 90 && g < 125 && b < 165 && b - r > 25 -> 0
        r < 175 && g > 145 && b > 176 && b - r > 55 -> 1
        r > 165 && g > 115 && r - b > 70 && b < 180 -> 1
        r > 175 && r - g > 70 && r - b > 80 -> 1
        else -> -1
    }

    /** 从 RGBA 平面直接采样，避开行尾填充，不复制整帧。 */
    fun read(
        buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        side: Int, slots: Slots
    ): Int? = readRow(buffer, width, height, rowStride, pixelStride, side, slots)?.points

    // 只有整排消失才返回 null，局部遮挡时保留位置并将点数标为未知。
    internal fun readRow(
        buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        side: Int, slots: Slots
    ): Reading? {
        val y = (slots.y * height / 576).roundToInt()
        // 无法安全采样时不推断转场。
        if (y !in 3 until height - 3 || pixelStride < 3) return Reading(slots, null)
        val halfStep = (slots.spacing * width / 2560).roundToInt()
        var visible = false
        var valid = true
        var lit = 0
        for (i in 0 until slots.capacity) {
            val x = (slots.center(i, side) * width / 1280).roundToInt()
            if (x !in 2 until width - 2) return Reading(slots, null)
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
            when (classify(r, g, b)) {
                1 -> {
                    // 从外向内连续点亮才有效，中间有空槽通常是特效干扰。
                    if (lit != i) valid = false
                    lit++
                }
                -1 -> {
                    // 单槽被遮挡时继续检查其余槽，避免把局部特效当作换人。
                    valid = false
                    continue
                }
            }
            if (!visible) {
                // 比较槽中心和槽间隙的颜色，纯色转场即使符合空槽颜色也没有轮廓。
                val gapX = x + if (side == 0) halfStep else -halfStep
                if (gapX !in 0 until width) return Reading(slots, null)
                var edges = 0
                for (dy in -3..3 step 3) {
                    val p = buffer.position() + (y + dy) * rowStride + gapX * pixelStride
                    val contrast = maxOf(abs(r - (buffer.get(p).toInt() and 255)),
                        abs(g - (buffer.get(p + 1).toInt() and 255)),
                        abs(b - (buffer.get(p + 2).toInt() and 255)))
                    if (contrast >= 20) edges++
                }
                visible = edges >= 2
            }
        }
        if (!visible) return null
        return Reading(slots, if (valid) lit else null)
    }

    // 两侧共用一块局部特征图，右侧翻转后同样从头像向内搜索。边缘留出轮廓采样距离。
    // 第四槽最远在 390，按最大间距为六豆的最后两槽留出复核范围。
    private val lastSlotX = 390 + 2 * 26
    private val scanStride = lastSlotX - 90 + 1 + 2 * 14
    private val colors = IntArray(scanStride * (100 - 35 + 1 + 2 * 14))
    private val shapes = IntArray(colors.size)

    internal fun locate(
        buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int,
        side: Int, hint: Slots
    ): Reading? {
        if (pixelStride < 3 || width < 16 || height < 16) return null
        val direction = if (side == 0) 1 else -1
        val origin = if (side == 0) 0 else 1280
        val preferredX = ((hint.x - origin) * direction).roundToInt()
        val preferredY = hint.y.roundToInt()
        val stride = scanStride
        for (y in 21..114) {
            val row = buffer.position() + (y * height / 576f).roundToInt() * rowStride
            for (x in 76..lastSlotX + 14) {
                val p = row + ((origin + direction * x) * width / 1280f).roundToInt() * pixelStride
                val r = buffer.get(p).toInt() and 255
                val g = buffer.get(p + 1).toInt() and 255
                val b = buffer.get(p + 2).toInt() and 255
                // 保留亮度差，金色光晕连成一片时仍可区分中心与槽间的暗部。
                colors[(y - 21) * stride + x - 76] = when (classify(r, g, b)) {
                    0 -> 90 + b - r
                    1 -> 80 + (r + g + b) / 3
                    else -> 0
                }
            }
        }

        fun hasNeighbor(x: Int, p: Int, spacing: Float, index: Int): Boolean {
            val center = x + (index * spacing).roundToInt()
            val margin = (spacing * .25f).roundToInt()
            return (maxOf(90, center - margin)..minOf(lastSlotX, center + margin))
                .any { shapes[p + it - x] >= 5 }
        }

        fun search(local: Boolean): Reading? {
            val xs = if (local) maxOf(90, preferredX - 5)..minOf(390, preferredX + 5) else 90..390
            val ys = if (local) maxOf(35, preferredY - 5)..minOf(100, preferredY + 5) else 35..100
            var best: Slots? = null
            var bestScore = 0
            // 按间距分三组复用轮廓分数，避免每种间距都重新读取像素。
            for (radius in 4..10 step 3) {
                val vertical = (radius - 1) * stride
                val outer = (radius + 3) * stride
                for (y in ys) for (x in 90..lastSlotX) {
                    val p = (y - 21) * stride + x - 76
                    val c = colors[p]
                    shapes[p] = 0
                    if (c == 0 || colors[p - 1] == 0 || colors[p + 1] == 0 ||
                        colors[p - 2 * stride] == 0 || colors[p + 2 * stride] == 0) continue
                    // 菱形上下收窄；连续血条在同一高度左右没有落差。
                    val top = p - vertical
                    val bottom = p + vertical
                    val taper = 2 * (colors[top] + colors[bottom]) -
                        colors[top - radius] - colors[top + radius] -
                        colors[bottom - radius] - colors[bottom + radius]
                    val gap = 2 * c - colors[p - radius] - colors[p + radius]
                    val edge = 2 * c - colors[p - outer] - colors[p + outer]
                    if (edge > 40 && (taper > 50 || gap > 40)) {
                        shapes[p] = 1 + (taper.coerceAtLeast(0) + gap.coerceAtLeast(0) + edge) / 40
                    }
                }
                val steps = when (radius) {
                    4 -> 18..25
                    7 -> 26..39
                    else -> 40..52
                }
                for (y in ys) for (x in xs) {
                    val p = (y - 21) * stride + x - 76
                    if (shapes[p] == 0) continue
                    for (step in steps) {
                        val spacing = step * .5f
                        if (x + 3 * spacing > 390) break
                        var score = 0
                        var count = 0
                        var strong = 0
                        var valleys = 0
                        for (i in 0..5) {
                            val offset = (i * step + 1) / 2
                            if (x + offset > lastSlotX || colors[p + offset] == 0) break
                            val shape = shapes[p + offset]
                            if (i >= 4 && shape < 5) break
                            if (shape >= 5) strong++
                            score += shape
                            // 相邻中心之间应出现凹谷，避免把同一颗大豆的两边当成两个槽。
                            if (i > 0) {
                                val middle = p + offset - (step + 2) / 4
                                val valley = 2 * colors[p + offset] - colors[middle - 2 * stride] -
                                    colors[middle + 2 * stride]
                                if (valley > 40) valleys++
                                score += valley / 32
                            }
                            count++
                        }
                        if (count < 4 || strong < count - 1) continue
                        // 六豆的五个间隔中至少三个应有凹谷，排除把宽豆按半间距重复计数的候选。
                        if (count == 6 && valleys < 3) continue
                        // 在相邻槽的近邻内复核，避免间距的小误差把残缺的六豆截成四豆。
                        if (hasNeighbor(x, p, spacing, -1)) continue
                        if (count == 4 && (hasNeighbor(x, p, spacing, 4) || hasNeighbor(x, p, spacing, 5))) continue
                        val rank = score - (abs(spacing - 16.333334f) * 2).roundToInt()
                        if (rank > bestScore) {
                            bestScore = rank
                            best = Slots((origin + direction * x).toFloat(), y.toFloat(), spacing, count)
                        }
                    }
                }
            }
            val slots = best ?: return null
            // 五个清晰轮廓意味着容量有歧义，等待遮挡消失。
            if (slots.capacity == 5) return null
            val points = read(buffer, width, height, rowStride, pixelStride, side, slots) ?: return null
            return Reading(slots, points, bestScore)
        }
        // 旧位置附近也要比较所有间距，避免把紧密的六豆按旧间距截成四豆。
        val local = search(true)
        // 按每槽平均分判断是否需要扩大搜索。全区域包含局部候选，统一按同一分数择优。
        if (local != null && local.confidence >= 25 * local.slots.capacity) return local
        return search(false)
    }
}

/** 每侧独立跟踪豆排，所有图像操作都在采样线程完成。 */
internal class SlotTracker(private val side: Int, private var hint: Slots, private val auto: Boolean) {
    var visible = false
        private set
    private var locked: Reading? = if (auto) null else Reading(hint, null, 0)
    private var candidate: Slots? = null
    private var hits = 0
    private var nextSearch = 0L
    private var lastValid = 0L

    fun sample(
        detector: Detector, buffer: ByteBuffer, width: Int, height: Int,
        rowStride: Int, pixelStride: Int, now: Long
    ): Reading? {
        // 自动定位尚未锁定时也要检查轮廓，不能把等待复核的时间算作转场。
        val row = detector.readRow(buffer, width, height, rowStride, pixelStride, side, candidate ?: hint)
        visible = row != null
        val current = locked
        if (current != null) {
            val points = row?.points
            if (!auto) return current.copy(points = points)

            // 短暂特效不改变容量。失效超过半秒时，旧位置的点数不再作为消耗依据。
            if (now - lastValid <= 500) {
                if (points == null) return current.copy(points = null)
                // 增减豆都要复核轮廓，防止红色遮挡抬高基准，消失后误报替身。
                if (now >= nextSearch || points != current.points) {
                    val check = detector.locate(buffer, width, height, rowStride, pixelStride, side, hint)
                    if (check == null) return current.copy(points = null)
                    if (!hint.matches(check.slots) || check.points != points) {
                        locked = null
                        candidate = check.slots
                        hits = 1
                        nextSearch = now + 200
                        return null
                    }
                    nextSearch = now + 1000
                }
                lastValid = now
                return current.copy(points = points).also { locked = it }
            }
            locked = null
            nextSearch = now
        }

        if (now < nextSearch) return null
        nextSearch = now + 200
        val found = detector.locate(buffer, width, height, rowStride, pixelStride, side, candidate ?: hint)
        if (found == null) {
            hits = 0
            candidate = null
            return null
        }
        visible = true
        // 连续三次位置和容量一致才交给计时器，点数变化不打断定位。
        if (candidate?.matches(found.slots) != true) {
            candidate = found.slots
            hits = 0
        }
        if (++hits < 3) return null
        locked = found
        hint = found.slots
        candidate = null
        hits = 0
        lastValid = now
        nextSearch = now + 1000
        return found
    }
}

internal class RoundSampler(private val timers: List<Cooldown>, private val seconds: Int) {
    private var missingSince = -1L
    private var lastMissing = -1L
    private var waitingForRound = false

    fun sample(left: Reading?, right: Reading?, now: Long, bothMissing: Boolean = left == null && right == null) {
        if (bothMissing) {
            // 同一段转场只清一次，断帧前后的遮挡不能累加。
            if (waitingForRound) return
            if (missingSince < 0 || now - lastMissing > 500L) missingSince = now
            lastMissing = now
            if (now - missingSince >= 1500L) {
                timers.forEach { it.resetRound() }
                waitingForRound = true
                return
            }
        } else {
            // 任一侧仍有点槽轮廓，即使点数暂时不可读也要中断转场判断。
            missingSince = -1L
            waitingForRound = false
        }
        timers[0].accept(left, now, seconds)
        timers[1].accept(right, now, seconds)
    }
}

class Cooldown {
    var slots: Slots? = null
        private set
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

    internal fun accept(reading: Reading?, now: Long, seconds: Int) {
        // 重新定位只清除点数基准，保留上次位置供校准使用，正在运行的冷却继续。
        if (reading == null) {
            resetBaseline()
            return
        }
        if (slots != reading.slots) resetBaseline()
        slots = reading.slots
        sample(reading.points, now, seconds)
    }

    // 换人后从新点数建立基准，同时取消上一小局的倒计时和就绪提示。
    internal fun resetRound() {
        resetBaseline()
        lastValid = -1L
        firstSeen = 0L
        endMs = 0L
        lengthMs = 0L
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
