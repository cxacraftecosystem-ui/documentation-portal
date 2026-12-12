package com.fieldrepository.app.ui.trace

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TracePageStraightenTest {

    private val width = 480
    private val height = 360

    private val sheet = listOf(70.0 to 40.0, 420.0 to 70.0, 400.0 to 320.0, 50.0 to 290.0)

    private fun inside(x: Int, y: Int): Boolean {
        var sign = 0
        for (index in sheet.indices) {
            val (ax, ay) = sheet[index]
            val (bx, by) = sheet[(index + 1) % sheet.size]
            val cross = (bx - ax) * (y - ay) - (by - ay) * (x - ax)
            val current = if (cross > 0) 1 else if (cross < 0) -1 else 0
            if (current == 0) continue
            if (sign == 0) sign = current else if (sign != current) return false
        }
        return true
    }

    private fun argb(red: Int, green: Int, blue: Int): Int = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue

    private fun photoArgb(): IntArray = IntArray(width * height) { index ->
        if (inside(index % width, index / width)) argb(240, 225, 200) else argb(60, 50, 45)
    }

    private fun photoRgba(): ByteArray {
        val pixels = photoArgb()
        val out = ByteArray(pixels.size * 4)
        for (index in pixels.indices) {
            out[index * 4] = (pixels[index] shr 16).toByte()
            out[index * 4 + 1] = (pixels[index] shr 8).toByte()
            out[index * 4 + 2] = pixels[index].toByte()
            out[index * 4 + 3] = 0xFF.toByte()
        }
        return out
    }

    @Test
    fun findsTheTiltedPageAsFractionsOfThePhotograph() {
        val found = traceGuessPage(photoArgb(), width, height)
        assertNotNull(found)
        val page = found!!
        assertEquals(4, page.size)
        sheet.forEachIndexed { index, (x, y) ->
            assertTrue("corner $index x", abs(page[index].x * width - x) < 12.0)
            assertTrue("corner $index y", abs(page[index].y * height - y) < 12.0)
        }
    }

    @Test
    fun refusesAPhotographWithNoPage() {
        assertNull(traceGuessPage(IntArray(width * height) { argb(90, 90, 90) }, width, height))
        assertNull(traceGuessPage(IntArray(4), 2, 2))
        assertNull(traceGuessPage(IntArray(3), 2, 2))
    }

    @Test
    fun straightensTheColourPhotographIntoTheUprightPage() {
        val page = traceGuessPage(photoArgb(), width, height)!!
        val made = traceStraightenRgba(photoRgba(), width, height, page)
        assertNotNull(made)
        val straight = made!!
        assertEquals(tracePageSize(page, width, height), straight.width to straight.height)
        assertEquals(straight.width * straight.height * 4, straight.rgba.size)
        var paper = 0
        for (index in 0 until straight.width * straight.height) {
            val red = straight.rgba[index * 4].toInt() and 0xFF
            val blue = straight.rgba[index * 4 + 2].toInt() and 0xFF
            assertEquals(0xFF, straight.rgba[index * 4 + 3].toInt() and 0xFF)
            if (red > 200 && blue in 170..230) paper += 1
        }
        assertTrue("the plate is the page, not the table", paper.toDouble() / (straight.width * straight.height) > 0.9)
    }

    @Test
    fun theArgbAndRgbaPathsAgreeOnEveryPixel() {
        val page = traceGuessPage(photoArgb(), width, height)!!
        val fromRgba = traceStraightenRgba(photoRgba(), width, height, page)!!
        val fromArgb = traceStraightenArgb(photoArgb(), width, height, page)!!
        assertEquals(fromRgba.width, fromArgb.width)
        assertEquals(fromRgba.height, fromArgb.height)
        val repacked = ByteArray(fromArgb.argb.size * 4)
        for (index in fromArgb.argb.indices) {
            repacked[index * 4] = (fromArgb.argb[index] shr 16).toByte()
            repacked[index * 4 + 1] = (fromArgb.argb[index] shr 8).toByte()
            repacked[index * 4 + 2] = fromArgb.argb[index].toByte()
            repacked[index * 4 + 3] = (fromArgb.argb[index] ushr 24).toByte()
        }
        assertArrayEquals(fromRgba.rgba, repacked)
    }

    @Test
    fun aFrameWithoutAPageIsJustTheCrop() {
        val rgba = photoRgba()
        val whole = traceFrameRgba(rgba, width, height, TraceFrameChoice(traceWholeFrame(width, height), width, height))!!
        assertSame(rgba, whole.rgba)
        assertEquals("", whole.note)

        val rect = TraceCropRect(10, 20, 100, 50)
        val cropped = traceFrameRgba(rgba, width, height, TraceFrameChoice(rect, width, height))!!
        assertEquals(100, cropped.width)
        assertEquals(50, cropped.height)
        assertEquals(traceCropNote(rect, width, height), cropped.note)
    }

    @Test
    fun aFrameWithAPageIsStraightenedBeforeItIsCropped() {
        val rgba = photoRgba()
        val page = traceGuessPage(photoArgb(), width, height)!!
        val (pageWidth, pageHeight) = tracePageSize(page, width, height)!!

        val whole = traceFrameRgba(
            rgba,
            width,
            height,
            TraceFrameChoice(traceWholeFrame(pageWidth, pageHeight), pageWidth, pageHeight, page),
        )!!
        assertEquals(pageWidth, whole.width)
        assertEquals(pageHeight, whole.height)
        assertEquals("Straightened the page on the device to ${pageWidth}x$pageHeight.", whole.note)

        val half = TraceCropRect(0, 0, pageWidth / 2, pageHeight)
        val cropped = traceFrameRgba(rgba, width, height, TraceFrameChoice(half, pageWidth, pageHeight, page))!!
        assertEquals(pageWidth / 2, cropped.width)
        assertEquals(pageHeight, cropped.height)
        assertTrue(cropped.note.startsWith("Straightened the page on the device to ${pageWidth}x$pageHeight. Cropped"))
    }

    @Test
    fun refusesToStraightenADegeneratePage() {
        val line = listOf(TracePageCorner(0.1, 0.1), TracePageCorner(0.2, 0.2), TracePageCorner(0.3, 0.3), TracePageCorner(0.4, 0.4))
        assertNull(traceStraightenRgba(photoRgba(), width, height, line))
        assertNull(traceStraightenArgb(photoArgb(), width, height, line))
        assertNull(traceFrameRgba(photoRgba(), width, height, TraceFrameChoice(traceWholeFrame(width, height), width, height, line)))
        assertNull(tracePageSize(line.take(3), width, height))
    }

    @Test
    fun theSummaryAndReadoutNameTheStraightenedPage() {
        assertEquals("The whole photograph.", traceFrameSummary(null))
        assertEquals("100×50 of 480×360.", traceFrameSummary(TraceFrameChoice(TraceCropRect(0, 0, 100, 50), 480, 360)))
        val page = listOf(TracePageCorner(0.1, 0.1), TracePageCorner(0.9, 0.1), TracePageCorner(0.9, 0.9), TracePageCorner(0.1, 0.9))
        assertEquals("The straightened page.", traceFrameSummary(TraceFrameChoice(traceWholeFrame(300, 200), 300, 200, page)))
        assertEquals(
            "100×50 of the straightened page.",
            traceFrameSummary(TraceFrameChoice(TraceCropRect(0, 0, 100, 50), 300, 200, page)),
        )
        assertEquals("The straightened page, 300×200.", tracePageReadout(traceWholeFrame(300, 200), 300, 200, true))
        assertEquals(
            traceCropReadout(traceWholeFrame(300, 200), 300, 200),
            tracePageReadout(traceWholeFrame(300, 200), 300, 200, false),
        )
    }
}
