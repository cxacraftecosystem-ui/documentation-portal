package com.fieldrepository.app.ui.trace

import androidx.compose.runtime.Immutable
import com.offlinetracer.imaging.PageCornerGuess
import com.offlinetracer.imaging.PageGrey
import com.offlinetracer.imaging.PagePoint
import com.offlinetracer.imaging.PageRectify

@Immutable
data class TracePageCorner(val x: Double, val y: Double)

const val TRACE_PAGE_NOT_FOUND: String = "No page found in this photo. Crop it by hand instead."

class TraceStraightRgba(val rgba: ByteArray, val width: Int, val height: Int)

class TraceStraightArgb(val argb: IntArray, val width: Int, val height: Int)

class TraceFramedPixels(val rgba: ByteArray, val width: Int, val height: Int, val note: String)

fun traceGreyFromArgb(pixels: IntArray, width: Int, height: Int): PageGrey {
    val data = ByteArray(width * height)
    for (index in data.indices) {
        val pixel = pixels[index]
        val red = (pixel shr 16) and 0xFF
        val green = (pixel shr 8) and 0xFF
        val blue = pixel and 0xFF
        data[index] = PageRectify.clampToByte((red * 299 + green * 587 + blue * 114) / 1000.0).toByte()
    }
    return PageGrey(data, width, height)
}

fun traceGuessPage(argb: IntArray, width: Int, height: Int): List<TracePageCorner>? {
    if (width < 1 || height < 1 || argb.size < width * height) return null
    val found = PageCornerGuess.guess(traceGreyFromArgb(argb, width, height)) ?: return null
    return found.corners.map { TracePageCorner(it.x / width, it.y / height) }
}

fun tracePageCornersIn(page: List<TracePageCorner>, width: Int, height: Int): List<PagePoint> =
    page.map { PagePoint(it.x * width, it.y * height) }

fun tracePageSize(page: List<TracePageCorner>, width: Int, height: Int): Pair<Int, Int>? {
    if (page.size != 4 || width < 1 || height < 1) return null
    val size = PageRectify.rectifiedSize(tracePageCornersIn(page, width, height), maxEdge = maxOf(width, height))
        ?: return null
    if (size.first < 2 || size.second < 2) return null
    return size
}

private inline fun traceStraightenChannels(
    width: Int,
    height: Int,
    page: List<TracePageCorner>,
    outWidth: Int,
    outHeight: Int,
    read: (index: Int, channel: Int) -> Int,
    write: (index: Int, channel: Int, value: Int) -> Unit,
): Boolean {
    val corners = tracePageCornersIn(page, width, height)
    val plane = PageGrey(ByteArray(width * height), width, height)
    for (channel in 0 until 3) {
        for (index in plane.data.indices) plane.data[index] = read(index, channel).toByte()
        val straight = PageRectify.rectifyPlane(plane, corners, outWidth, outHeight) ?: return false
        for (index in straight.data.indices) write(index, channel, straight.at(index))
    }
    return true
}

fun traceStraightenRgba(rgba: ByteArray, width: Int, height: Int, page: List<TracePageCorner>): TraceStraightRgba? {
    if (width < 1 || height < 1 || rgba.size.toLong() < width.toLong() * height.toLong() * 4L) return null
    val (outWidth, outHeight) = tracePageSize(page, width, height) ?: return null
    return try {
        val out = ByteArray(outWidth * outHeight * 4)
        val done = traceStraightenChannels(
            width,
            height,
            page,
            outWidth,
            outHeight,
            read = { index, channel -> rgba[index * 4 + channel].toInt() and 0xFF },
            write = { index, channel, value -> out[index * 4 + channel] = value.toByte() },
        )
        if (!done) return null
        for (index in 0 until outWidth * outHeight) out[index * 4 + 3] = 0xFF.toByte()
        TraceStraightRgba(out, outWidth, outHeight)
    } catch (exhausted: OutOfMemoryError) {
        null
    }
}

fun traceStraightenArgb(argb: IntArray, width: Int, height: Int, page: List<TracePageCorner>): TraceStraightArgb? {
    if (width < 1 || height < 1 || argb.size < width * height) return null
    val (outWidth, outHeight) = tracePageSize(page, width, height) ?: return null
    return try {
        val out = IntArray(outWidth * outHeight) { 0xFF shl 24 }
        val done = traceStraightenChannels(
            width,
            height,
            page,
            outWidth,
            outHeight,
            read = { index, channel -> (argb[index] shr (16 - channel * 8)) and 0xFF },
            write = { index, channel, value -> out[index] = out[index] or (value shl (16 - channel * 8)) },
        )
        if (!done) return null
        TraceStraightArgb(out, outWidth, outHeight)
    } catch (exhausted: OutOfMemoryError) {
        null
    }
}

fun traceFrameRgba(rgba: ByteArray, width: Int, height: Int, frame: TraceFrameChoice): TraceFramedPixels? {
    val page = frame.page
    val straight = if (page == null) null else traceStraightenRgba(rgba, width, height, page) ?: return null
    val baseRgba = straight?.rgba ?: rgba
    val baseWidth = straight?.width ?: width
    val baseHeight = straight?.height ?: height
    val cropped = traceCropRgba(baseRgba, baseWidth, baseHeight, traceCropIn(frame, baseWidth, baseHeight))
        ?: return null
    val cropNote = traceCropNote(cropped.rect, baseWidth, baseHeight)
    val note = if (straight == null) {
        cropNote
    } else {
        listOf("Straightened the page on the device to ${baseWidth}x$baseHeight.", cropNote)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
    }
    return TraceFramedPixels(cropped.rgba, cropped.rect.width, cropped.rect.height, note)
}

fun traceStraightFrameSize(page: List<TracePageCorner>, sourceWidth: Int, sourceHeight: Int): Pair<Int, Int>? {
    val (width, height) = tracePageSize(page, sourceWidth, sourceHeight) ?: return null
    return traceWorkingSize(width, height)
}

fun traceFrameSummary(applied: TraceFrameChoice?): String = when {
    applied == null -> "The whole photograph."
    applied.page == null ->
        "${applied.rect.width}×${applied.rect.height} of ${applied.frameWidth}×${applied.frameHeight}."
    traceIsWholeFrame(applied.rect, applied.frameWidth, applied.frameHeight) -> "The straightened page."
    else -> "${applied.rect.width}×${applied.rect.height} of the straightened page."
}

fun tracePageReadout(rect: TraceCropRect, width: Int, height: Int, straightened: Boolean): String =
    if (straightened && width >= 1 && height >= 1 && traceIsWholeFrame(traceClampCrop(rect, width, height), width, height)) {
        "The straightened page, $width×$height."
    } else {
        traceCropReadout(rect, width, height)
    }
