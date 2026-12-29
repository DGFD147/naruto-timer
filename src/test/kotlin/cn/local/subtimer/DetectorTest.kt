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
