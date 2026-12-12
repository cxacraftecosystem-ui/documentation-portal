package com.fieldrepository.app.ui.trace

import androidx.compose.runtime.Immutable
import com.offlinetracer.export.FrameStep
import com.offlinetracer.export.PhotoScale
import com.offlinetracer.export.TrueScale

@Immutable
data class TraceScaleFrame(
    val photoWidth: Int,
    val photoHeight: Int,
    val decodedWidth: Int,
    val decodedHeight: Int,
    val straightened: Boolean,
    val cropped: Boolean,
)

fun traceDecodeSteps(photoWidth: Int, photoHeight: Int, decodedWidth: Int, decodedHeight: Int): List<FrameStep> {
    val photoEdge = maxOf(photoWidth, photoHeight)
    val decodedEdge = maxOf(decodedWidth, decodedHeight)
    if (photoEdge <= 0 || decodedEdge <= 0 || photoEdge == decodedEdge) return emptyList()
    return listOf(FrameStep.Resize(decodedEdge.toDouble() / photoEdge.toDouble()))
}

fun traceFrameSteps(frame: TraceScaleFrame, rectified: Boolean): List<FrameStep> {
    val steps = ArrayList<FrameStep>()
    steps += traceDecodeSteps(frame.photoWidth, frame.photoHeight, frame.decodedWidth, frame.decodedHeight)
    if (frame.straightened) steps += FrameStep.Rectify
    if (frame.cropped) steps += FrameStep.Crop
    steps += TrueScale.engineSteps(rectified)
    return steps
}

fun traceMmPerPx(scale: PhotoScale?, frame: TraceScaleFrame?, rectified: Boolean): Double? {
    if (scale == null || frame == null) return null
    return TrueScale.workingScale(scale, traceFrameSteps(frame, rectified))
}
