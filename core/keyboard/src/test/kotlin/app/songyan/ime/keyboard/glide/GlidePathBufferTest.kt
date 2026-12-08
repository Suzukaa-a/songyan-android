package app.songyan.ime.keyboard.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class GlidePathBufferTest {
    @Test
    fun longGlideKeepsItsWholeShapeWithinCapacity() {
        // 300 px right, then 300 px down, then 300 px left: 900 samples one pixel apart.
        val buffer = GlidePathBuffer(baseSpacing = 1f)
        buffer.reset(0f, 0f)
        for (i in 1..300) buffer.add(i.toFloat(), 0f)
        for (i in 1..300) buffer.add(300f, i.toFloat())
        for (i in 1..300) buffer.add(300f - i, 300f)

        val points = buffer.points()
        assertTrue("bounded: ${points.size}", points.size <= GlidePathBuffer.DEFAULT_CAPACITY)
        assertEquals(GlidePoint(0f, 0f), points.first())
        assertEquals("the lift point is the last sample", GlidePoint(0f, 300f), points.last())
        for ((cx, cy) in listOf(300f to 0f, 300f to 300f)) {
            val nearest = points.minOf { hypot(it.x - cx, it.y - cy) }
            assertTrue("corner ($cx, $cy) survives, nearest sample $nearest px away", nearest <= 8f)
        }
        // Samples stay spread along the whole path, not piled at the start.
        val onLastLeg = points.count { it.y == 300f }
        assertTrue("last leg keeps $onLastLeg samples", onLastLeg >= points.size / 4)
    }

    @Test
    fun closeSamplesAreSkippedAndResetStartsOver() {
        val buffer = GlidePathBuffer(baseSpacing = 2f)
        buffer.reset(10f, 10f)
        assertFalse(buffer.add(11f, 10f))
        assertTrue(buffer.add(12f, 10f))
        assertEquals(2, buffer.size)
        buffer.reset(0f, 0f)
        assertEquals(listOf(GlidePoint(0f, 0f)), buffer.points())
        buffer.clear()
        assertTrue("an empty buffer takes the first sample", buffer.add(5f, 5f))
        assertEquals(1, buffer.size)
    }
}
