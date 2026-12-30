package cn.local.subtimer

import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.nio.ByteBuffer

class DetectorTest {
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
        fun stable(n: Int, t: Long) = repeat(3) { round.sample(SlotRow(n), SlotRow(n), t + 67 * it) }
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
        repeat(3) { round.sample(SlotRow(2), SlotRow(1), 2200L + 67 * it) }
        assertEquals(0L, timers[0].endMs)
        assertEquals(17200L, timers[1].endMs)
        for (t in 2400L..4400L step 100L) round.sample(null, null, t)
        assertEquals(0L, timers[1].endMs)
    }

    @Test fun interruptionsAndVisibleEmptySlotsKeepCooldown() {
        val timers = List(2) { Cooldown() }
        val round = RoundSampler(timers, 15)
        repeat(3) { round.sample(SlotRow(3), SlotRow(3), 67L * it) }
        repeat(3) { round.sample(SlotRow(2), SlotRow(2), 200L + 67 * it) }
        for (t in 400L..1400L step 100L) round.sample(null, null, t)
        for (t in 1500L..3100L step 100L) round.sample(null, SlotRow(0), t)
        for (t in 3200L..4800L step 100L) round.sample(SlotRow(0), null, t)
        for (t in 4900L..6500L step 100L) round.sample(SlotRow(0), SlotRow(0), t)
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
        val detector = Detector()
        val stride = 1280 * 4 + 32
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
        val detector = Detector()
        val stride = 1280 * 4
        val bytes = ByteArray(stride * 7)
        val buffer = ByteBuffer.allocate(68 * stride)
        val timers = List(8) { Cooldown() }
        var frames = 0
        process.inputStream.buffered().use { stream ->
            while (stream.readNBytes(bytes, 0, bytes.size) == bytes.size) {
                for (mirror in 0..1) {
                    buffer.position(61 * stride)
                    if (mirror == 0) buffer.put(bytes)
                    else for (y in 0..6) for (x in 1279 downTo 0) buffer.put(bytes, y * stride + x * 4, 4)
                    buffer.rewind()
                    for (side in 0..1) {
                        val timer = timers[4 * mirror + 2 * side + frames % 2]
                        val result = detector.read(buffer, 1280, 576, stride, 4, side, Slots.default(side))
                        timer.sample(result, frames * 1000L / 30, 15)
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
