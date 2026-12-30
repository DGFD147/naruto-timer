package cn.local.subtimer

import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.nio.ByteBuffer
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class DetectorTest {
    private val stride = 1280 * 4 + 32
    private val detector = Detector()

    // 合成带行尾填充的顶部区域，包含两条连续色带和可选的左右豆排。
    private fun frame(vararg rows: Pair<Slots, Int>, gold: Boolean = false): ByteBuffer {
        val pixels = ByteBuffer.allocate(stride * 115)
        for (y in 32..41) for (x in 105..355) {
            pixels.putInt(y * stride + x * 4, 0xee3311ff.toInt())
            pixels.putInt(y * stride + (1279 - x) * 4, 0x74eeffff)
        }
        for ((slots, points) in rows) {
            val radius = (slots.spacing * .48f).roundToInt()
            val side = if (slots.x < 640) 0 else 1
            for (i in 0 until slots.capacity) {
                val color = when {
                    i >= points -> 0x143158ff
                    gold || i >= 4 -> 0xffcc22ff.toInt()
                    slots.capacity == 6 -> 0xe34123ff.toInt()
                    else -> 0x74eeffff
                }
                val cx = slots.center(i, side).roundToInt()
                for (dy in -radius..radius) for (dx in -radius..radius) {
                    if (abs(dx) + abs(dy) <= radius)
                        pixels.putInt((slots.y.roundToInt() + dy) * stride + (cx + dx) * 4, color)
                }
            }
        }
        return pixels
    }

    @Test fun capacityDependsOnOutlinesNotLitCount() {
        for (side in 0..1) {
            fun locate(pixels: ByteBuffer) =
                detector.locate(pixels, 1280, 576, stride, 4, side, Slots.default(side))
            assertNull(locate(frame()))
            for (spacing in listOf(9f, 16.5f, 26f)) for (capacity in listOf(4, 6)) {
                val slots = Slots(if (side == 0) 222f else 1025f, 68f, spacing, capacity)
                for (points in 0..capacity) {
                    val result = locate(frame(slots to points))
                    assertTrue("预期 $slots 点数 $points，实际 $result", result != null &&
                        result.slots.matches(slots) && result.points == points)
                }
            }
        }
    }

    private fun checkAutoDrop(row: Slots, initial: Int) {
        for (side in 0..1) {
            val slots = if (side == 0) row else row.copy(x = 1280f - row.x)
            val tracker = SlotTracker(side, Slots.default(side), true)
            val timer = Cooldown()
            val before = frame(slots to initial)
            val after = frame(slots to initial - 1)
            for (i in 0..12) {
                val now = i * 67L
                val value = tracker.sample(detector, if (i < 10) before else after, 1280, 576, stride, 4, now)
                timer.accept(value, now, 15)
                if (i == 9) {
                    assertEquals("$slots", slots.capacity, timer.slots?.capacity)
                    assertEquals("$slots", initial, timer.points)
                }
                assertEquals("$slots", if (i < 12) 0L else 15670L, timer.endMs)
            }
        }
    }

    @Test fun wideDiamondsAreNotSplitIntoTwoSlots() {
        checkAutoDrop(Slots(222f, 68f, 19f), 1)
        checkAutoDrop(Slots(222f, 68f, 22f), 2)
    }

    @Test fun sixSlotsExtendPastSearchBoundary() {
        checkAutoDrop(Slots(300f, 64f, 26f, 6), 6)
    }

    @Test fun defaultHintDoesNotHideSixSlotsWithDifferentSpacing() {
        checkAutoDrop(Slots(194f, 64f, 10f, 6), 6)
        checkAutoDrop(Slots(194f, 64f, 20f, 6), 4)
    }

    @Test fun redBarDoesNotRaiseBaselineOrTriggerOnRecovery() {
        val slots = Slots.default(0)
        val tracker = SlotTracker(0, slots, true)
        val timer = Cooldown()
        val three = frame(slots to 3)
        val covered = frame(slots to 3)
        for (y in 58..69) for (x in 180..319) covered.putInt(y * stride + x * 4, 0xee3311ff.toInt())
        val four = frame(slots to 4)
        for (i in 0..23) {
            val pixels = when (i) {
                in 10..13 -> covered
                in 18..20 -> four
                else -> three
            }
            val now = i * 67L
            timer.accept(tracker.sample(detector, pixels, 1280, 576, stride, 4, now), now, 15)
            if (i in 9..17) assertEquals(3, timer.points)
            if (i == 20) assertEquals(4, timer.points)
            assertEquals(if (i < 23) 0L else 15000 + 21 * 67L, timer.endMs)
        }
    }

    @Test fun independentLocksAndReacquisition() {
        val left = Slots(215f, 66f, 16.5f, 6)
        val right = Slots(1050f, 55f, 16.5f, 6)
        val trackers = List(2) { SlotTracker(it, Slots.default(it), true) }
        val timers = List(2) { Cooldown() }
        var now = 0L
        fun play(pixels: ByteBuffer, frames: Int) = repeat(frames) {
            for (side in 0..1) {
                val value = trackers[side].sample(detector, pixels, 1280, 576, stride, 4, now)
                timers[side].accept(value, now, 15)
            }
            now += 67
        }
        play(frame(left to 6, right to 6), 6)
        assertNull(timers[0].points)
        play(frame(left to 6, right to 6), 3)
        assertEquals(listOf(6, 6), timers.map { it.points })
        play(frame(left to 6, right to 6, gold = true), 3)
        assertEquals(0L, timers[0].endMs)
        val trigger = now
        play(frame(left to 5, right to 2), 3)
        assertEquals(trigger + 15000, timers[0].endMs)
        assertEquals(0L, timers[1].endMs)
        play(frame(left to 4), 10)
        assertEquals(4, timers[0].points)
        assertEquals(6, timers[0].slots?.capacity)
        assertNull(timers[1].points)
        play(frame(left.copy(capacity = 4) to 3, right to 1), 22)
        assertEquals(listOf(3, 1), timers.map { it.points })
        assertEquals(4, timers[0].slots?.capacity)
        assertEquals(trigger + 15000, timers[0].endMs)
        assertEquals(0L, timers[1].endMs)
    }

    @Test fun ambiguousTailAndOcclusionDoNotSpendPoints() {
        val slots = Slots(196f, 64f, 16f, 6)
        val hidden = frame(slots to 6)
        for (y in 54..74) for (x in 268..285) hidden.putInt(y * stride + x * 4, 0)
        assertNull(detector.locate(hidden, 1280, 576, stride, 4, 0, slots))
        val tracker = SlotTracker(0, slots, true)
        val timer = Cooldown()
        val full = frame(slots to 6)
        val partial = frame(slots to 5)
        for (i in 0..35) {
            val pixels = when (i) {
                in 12..16 -> hidden
                in 0..20 -> full
                else -> partial
            }
            val now = i * 67L
            timer.accept(tracker.sample(detector, pixels, 1280, 576, stride, 4, now), now, 15)
            if (i in 10..22) {
                assertEquals(6, timer.slots?.capacity)
                assertEquals(0L, timer.endMs)
            }
        }
        assertEquals(5, timer.points)
        assertEquals(15000 + 21 * 67L, timer.endMs)
    }

    @Test fun manualLockAndLayoutSwitchNeverCompareDifferentRows() {
        val row = Slots(195f, 60f, 16.5f)
        val pixels = frame(row to 4)
        val manual = SlotTracker(0, row, false)
        assertEquals(4, manual.sample(detector, pixels, 1280, 576, stride, 4, 0)?.points)
        val tracker = SlotTracker(0, row, true)
        val timer = Cooldown()
        val changed = frame(row.copy(capacity = 6) to 3)
        for (i in 0..25) {
            val now = i * 67L
            val result = tracker.sample(detector, if (i < 10) pixels else changed, 1280, 576, stride, 4, now)
            timer.accept(result, now, 15)
            assertEquals(0L, timer.endMs)
        }
        assertEquals(6, timer.slots?.capacity)
        assertEquals(3, timer.points)
    }

    @Test fun eachSinglePointDropTriggersOnceAfterConfirmation() {
        val row = Slots(196f, 64f, 16.5f, 6)
        for (initial in 1..6) {
            val timer = Cooldown()
            val tracker = SlotTracker(0, row, true)
            val before = frame(row to initial)
            val after = frame(row to initial - 1)
            for (i in 0..12) {
                val now = i * 67L
                val value = tracker.sample(detector, if (i < 10) before else after, 1280, 576, stride, 4, now)
                timer.accept(value, now, 15)
                assertEquals(if (i < 12) 0L else 15670L, timer.endMs)
            }
        }
    }

    @Test fun referenceScreenshots() {
        val paths = System.getenv("SUBTIMER_SCREENSHOTS")
        assumeNotNull(paths)
        val failures = mutableListOf<String>()
        paths!!.split(File.pathSeparator).forEachIndexed { index, path ->
            val process = ProcessBuilder("python", "src/test/replay.py", path, "--image")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val pixels = process.inputStream.use { it.readBytes() }
            assertEquals(0, process.waitFor())
            val expected = if (index == 0) listOf(Slots(227f, 62f), Slots(1019f, 54f))
                else listOf(Slots(196f, 51f, capacity = 6), Slots(1086f, 53f))
            val buffer = ByteBuffer.allocate(1280 * 115 * 4)
            for (mirror in 0..1) {
                buffer.clear()
                for (y in 0..114) for (x in 0..1279) {
                    buffer.put(pixels, (y * 1280 + if (mirror == 0) x else 1279 - x) * 4, 4)
                }
                buffer.flip()
                for (side in 0..1) {
                    val target = expected[side xor mirror]
                    val slots = if (mirror == 0) target else target.copy(x = 1279 - target.x)
                    val tracker = SlotTracker(side, Slots.default(side), true)
                    val timer = Cooldown()
                    var result: Reading? = null
                    for (i in 0..23) {
                        val now = i * 67L
                        result = tracker.sample(detector, buffer, 1280, 576, 5120, 4, now)
                        timer.accept(result, now, 15)
                        if (i >= 9) assertEquals(slots.capacity, timer.points)
                    }
                    println("图${index + 1} 镜像=$mirror 侧=$side $result")
                    if (result == null || !slots.matches(result.slots) || result.points != slots.capacity)
                        failures.add("预期 $slots，实际 $result")
                }
            }
        }
        assertTrue(failures.joinToString(), failures.isEmpty())
    }

    @Test fun confirmationAndExpiry() {
        val timer = Cooldown()
        fun stable(n: Int, t: Long) = repeat(3) { timer.sample(n, t + 67 * it, 15) }
        stable(4, 0)
        timer.sample(3, 200, 15)
        timer.sample(null, 267, 15)
        timer.sample(3, 334, 15)
        assertEquals(0L, timer.endMs)
        stable(4, 401)
        stable(0, 602)
        stable(3, 803)
        assertEquals(0L, timer.endMs)
        stable(2, 1004)
        stable(1, 1205)
        assertEquals(16004L, timer.endMs)
        assertFalse(timer.ready(16003))
        assertTrue(timer.ready(16004))
        assertFalse(timer.ready(17004))
        stable(0, 18000)
        assertEquals(16004L, timer.endMs)
    }

    @Test fun roundChangeClearsBothTimersAndAllowsFirstSubstitution() {
        val timers = List(2) { Cooldown() }
        val round = RoundSampler(timers, 15)
        fun stable(n: Int, t: Long) = repeat(3) {
            round.sample(Reading(Slots.default(0), n), Reading(Slots.default(1), n), t + 67 * it)
        }
        stable(4, 0)
        stable(3, 200)
        for (t in 400L..1800L step 100L) round.sample(null, null, t)
        round.sample(null, null, 1899)
        timers.forEach { assertEquals(15200L, it.endMs) }
        round.sample(null, null, 1900)
        timers.forEach {
            assertNull(it.points)
            assertEquals(0L, it.endMs)
            assertEquals(0L, it.lengthMs)
            assertFalse(it.ready(15200))
        }

        // 开局比上一局少一点也只建立基准，首次真实消耗才开始新的倒计时。
        stable(2, 2000)
        timers.forEach { assertEquals(0L, it.endMs) }
        repeat(3) { round.sample(Reading(Slots.default(0), 2), Reading(Slots.default(1), 1), 2200L + 67 * it) }
        assertEquals(0L, timers[0].endMs)
        assertEquals(17200L, timers[1].endMs)
        for (t in 2400L..4400L step 100L) round.sample(null, null, t)
        assertEquals(0L, timers[1].endMs)
    }

    @Test fun autoTrackingDistinguishesObscuredSixSlotsFromRoundChange() {
        val slots = Slots(196f, 64f, 16f, 6)
        val trackers = List(2) { SlotTracker(it, Slots.default(it), true) }
        val timers = List(2) { Cooldown() }
        val round = RoundSampler(timers, 15)
        var now = 0L
        fun play(pixels: ByteBuffer, frames: Int) = repeat(frames) {
            fun read(side: Int) = trackers[side].sample(detector, pixels, 1280, 576, stride, 4, now)
            val left = read(0)
            val right = read(1)
            round.sample(left, right, now, !trackers[0].visible && !trackers[1].visible)
            now += 67
        }
        play(frame(slots to 6), 10)
        play(frame(slots to 5), 3)
        assertEquals(15670L, timers[0].endMs)

        // 末槽被遮挡导致定位失效，但其余槽仍可见，不能累计转场时间。
        val hidden = frame(slots to 5)
        for (y in 54..74) for (x in 268..285) hidden.putInt(y * stride + x * 4, 0)
        play(hidden, 30)
        assertNull(timers[0].points)
        assertEquals(15670L, timers[0].endMs)
        play(frame(), 23)
        assertEquals(15670L, timers[0].endMs)
        play(frame(), 1)
        assertEquals(0L, timers[0].endMs)
    }

    @Test fun interruptionsAndVisibleEmptySlotsKeepCooldown() {
        val timers = List(2) { Cooldown() }
        val round = RoundSampler(timers, 15)
        val left = Reading(Slots.default(0), 0)
        val right = Reading(Slots.default(1), 0)
        repeat(3) { round.sample(left.copy(points = 3), right.copy(points = 3), 67L * it) }
        repeat(3) { round.sample(left.copy(points = 2), right.copy(points = 2), 200L + 67 * it) }
        for (t in 400L..1400L step 100L) round.sample(null, null, t)
        for (t in 1500L..3100L step 100L) round.sample(null, right, t)
        for (t in 3200L..4800L step 100L) round.sample(left, null, t)
        for (t in 4900L..6500L step 100L) round.sample(left, right, t)
        for (t in 6600L..7600L step 100L) round.sample(null, null, t)
        // 断帧和重建采集不能把两段短遮挡拼成一次转场。
        for (t in 9600L..10600L step 100L) round.sample(null, null, t)
        val resumed = RoundSampler(timers, 15)
        for (t in 10700L..11700L step 100L) resumed.sample(null, null, t)
        timers.forEach { assertEquals(15200L, it.endMs) }
    }

    // 用实际像素走完整的识别和转场判断，覆盖左右镜像和行尾填充。
    private fun sampleScene(mask: Int? = null, background: Int = 0, points: Int? = 2): List<Cooldown> {
        val detector = Detector()
        val timers = List(2) { Cooldown() }
        val round = RoundSampler(timers, 15)
        val stride = 1280 * 4 + 32
        val pixels = ByteBuffer.allocate(stride * 68)
        fun draw(n: Int, hidden: Int? = null) {
            for (side in 0..1) for (i in 0..3) {
                val x = Slots.default(side).center(i, side).toInt()
                val color = when {
                    i == hidden -> 0xffffffff.toInt()
                    i < n -> 0x74eeffff
                    else -> 0x143158ff
                }
                for (y in 61..67) for (dx in -3..3) pixels.putInt(y * stride + (x + dx) * 4, color)
            }
        }
        fun play(start: Int, frames: Int) {
            fun read(side: Int) = detector.readRow(pixels, 1280, 576, stride, 4, side, Slots.default(side))
            repeat(frames) { round.sample(read(0), read(1), (start + it) * 67L) }
        }
        draw(3)
        play(0, 3)
        draw(2)
        play(3, 3)
        timers.forEach { assertEquals(15201L, it.endMs) }
        for (p in 0 until pixels.capacity() step 4) pixels.putInt(p, background)
        if (points != null) draw(points, mask)
        play(6, 31)
        return timers
    }

    @Test fun partialOcclusionKeepsBothCooldowns() {
        for (slot in 0..3) sampleScene(mask = slot).forEach {
            assertNull(it.points)
            assertEquals(15201L, it.endMs)
        }
    }

    @Test fun emptySlotsAndSolidBackgroundAreDistinct() {
        sampleScene(points = 0).forEach {
            assertEquals(0, it.points)
            assertEquals(15201L, it.endMs)
        }
        for (color in listOf(0x143158ff, 0)) sampleScene(background = color, points = null).forEach {
            assertNull(it.points)
            assertEquals(0L, it.endMs)
        }
    }

    @Test fun bothSidesAndPaddedRows() {
        val pixels = ByteBuffer.allocate(stride * 72)
        val timers = List(2) { Cooldown() }
        for (i in 0..5) {
            for (side in 0..1) {
                val slots = Slots.default(side)
                val points = 3 - side - i / 3
                for (slot in 0..3) {
                    val color = if (slot < points) 0x74eeffff else 0x143158ff
                    for (y in 61..67) for (x in -3..3) {
                        pixels.putInt(y * stride + (slots.center(slot, side).toInt() + x) * 4, color)
                    }
                }
                val result = detector.read(pixels, 1280, 576, stride, 4, side, slots)
                assertEquals(points, result)
                timers[side].sample(result, 67L * i + side, 15)
            }
        }
        assertEquals(15201L, timers[0].endMs)
        assertEquals(15202L, timers[1].endMs)
    }

    @Test fun trainingVideo() {
        val path = System.getProperty("replay")
        assumeNotNull(path)
        val process = ProcessBuilder("python", "src/test/replay.py", path)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val stride = 1280 * 4
        val bytes = ByteArray(stride * 115)
        val buffer = ByteBuffer.allocate(bytes.size)
        val timers = List(8) { Cooldown() }
        val trackers = List(8) { i ->
            val side = i / 2 % 2
            SlotTracker(side, Slots.default(side), true)
        }
        var frames = 0
        process.inputStream.buffered().use { stream ->
            while (stream.readNBytes(bytes, 0, bytes.size) == bytes.size) {
                for (mirror in 0..1) {
                    buffer.clear()
                    if (mirror == 0) buffer.put(bytes)
                    else for (y in 0..114) for (x in 1279 downTo 0) buffer.put(bytes, y * stride + x * 4, 4)
                    buffer.rewind()
                    for (side in 0..1) {
                        val index = 4 * mirror + 2 * side + frames % 2
                        val timer = timers[index]
                        val now = frames * 1000L / 30
                        val result = trackers[index].sample(detector, buffer, 1280, 576, stride, 4, now)
                        timer.accept(result, now, 15)
                        if (frames < 1100 || side != mirror) assertEquals(0L, timer.endMs)
                    }
                }
                frames++
            }
        }
        assertEquals(0, process.waitFor())
        assertEquals(1355, frames)
        for (i in listOf(0, 1, 6, 7)) {
            assertTrue(timers[i].endMs in 51533L..51567L)
            assertEquals(3, timers[i].points)
        }
    }
}
