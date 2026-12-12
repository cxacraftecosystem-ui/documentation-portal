package com.fieldrepository.app.data

import com.fieldrepository.app.ui.measuredPhotoScale
import com.fieldrepository.app.ui.trace.TraceScaleFrame
import com.fieldrepository.app.ui.trace.traceDecodeSteps
import com.fieldrepository.app.ui.trace.traceFrameSteps
import com.fieldrepository.app.ui.trace.traceMmPerPx
import com.offlinetracer.export.FrameStep
import com.offlinetracer.export.PhotoScale
import com.offlinetracer.export.ScalePlane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExportScaleTest {

    @Test fun referenceGivesMillimetresPerOriginalPhotoPixel() {
        assertEquals(PhotoScale(0.25, ScalePlane.PHOTO), ExportScale.scaleFromReference(400.0, 100.0))
        assertEquals(210.0 / 812.0, ExportScale.scaleFromReference(812.0, 210.0)!!.mmPerPx, 0.0)
    }

    @Test fun anUnusableReferenceGivesNoScale() {
        listOf(
            0.0 to 100.0,
            -5.0 to 100.0,
            400.0 to 0.0,
            400.0 to -1.0,
            Double.NaN to 100.0,
            400.0 to Double.POSITIVE_INFINITY,
            Double.POSITIVE_INFINITY to 100.0,
        ).forEach { (pixels, mm) -> assertNull("$pixels px, $mm mm", ExportScale.scaleFromReference(pixels, mm)) }
    }

    @Test fun aScalePrintsThePhysicalSize() {
        assertEquals("210 × 148 mm", ExportScale.exportSizeLabel(840.0, 592.0, 0.25))
        assertEquals("7.5 × 4.5 mm", ExportScale.exportSizeLabel(30.0, 18.0, 0.25))
    }

    @Test fun noScaleSaysNotToScale() {
        assertEquals("Not to scale", ExportScale.NOT_TO_SCALE)
        assertEquals("Not to scale", ExportScale.exportSizeLabel(840.0, 592.0, null))
        assertEquals("Not to scale", ExportScale.exportSizeLabel(840.0, 592.0, 0.0))
        assertEquals("Not to scale", ExportScale.exportSizeLabel(840.0, 592.0, -0.25))
        assertEquals("Not to scale", ExportScale.exportSizeLabel(840.0, 592.0, Double.NaN))
        assertEquals("Not to scale", ExportScale.exportSizeLabel(0.0, 592.0, 0.25))
    }

    @Test fun theDecodeDownscaleIsAResizeByTheLongEdgeRatio() {
        assertEquals(listOf(FrameStep.Resize(0.5)), traceDecodeSteps(8192, 6144, 4096, 3072))
        assertEquals(emptyList<FrameStep>(), traceDecodeSteps(1200, 800, 1200, 800))
    }

    @Test fun decodeStraightenCropAndEngineComposeInOrder() {
        val frame = TraceScaleFrame(8192, 6144, 4096, 3072, straightened = true, cropped = true)
        assertEquals(
            listOf(FrameStep.Resize(0.5), FrameStep.Rectify, FrameStep.Crop, FrameStep.Rectify),
            traceFrameSteps(frame, rectified = true),
        )
    }

    @Test fun aPhotoScaleFollowsTheDecodeAndSurvivesACrop() {
        val scale = ExportScale.scaleFromReference(400.0, 100.0)
        val frame = TraceScaleFrame(8192, 6144, 4096, 3072, straightened = false, cropped = true)
        assertEquals(0.5, traceMmPerPx(scale, frame, rectified = false)!!, 1e-12)
    }

    @Test fun anyRectificationLeavesAPhotoScaleMeaningless() {
        val scale = ExportScale.scaleFromReference(400.0, 100.0)
        val plain = TraceScaleFrame(1600, 1200, 1600, 1200, straightened = false, cropped = false)
        assertNull(traceMmPerPx(scale, plain, rectified = true))
        assertNull(traceMmPerPx(scale, plain.copy(straightened = true), rectified = false))
        assertNull(traceMmPerPx(null, plain, rectified = false))
        assertNull(traceMmPerPx(scale, null, rectified = false))
    }

    @Test fun aMeasurementOnAReducedCopyIsCountedInOriginalPixels() {
        val scale = measuredPhotoScale(
            referencePixels = 200.0,
            length = 10.0,
            unit = "cm",
            shownWidth = 2048f,
            shownHeight = 1536f,
            photoWidth = 4096,
            photoHeight = 3072,
        )
        assertEquals(0.25, scale!!.mmPerPx, 1e-12)
        assertNull(measuredPhotoScale(200.0, null, "mm", 2048f, 1536f, 4096, 3072))
        assertNull(measuredPhotoScale(200.0, 10.0, "furlong", 2048f, 1536f, 4096, 3072))
        assertNull(measuredPhotoScale(200.0, 10.0, "mm", 0f, 0f, 4096, 3072))
    }

    @Test fun theScaleIsHeldAgainstItsPhoto() {
        val scale = PhotoScale(0.25, ScalePlane.PHOTO)
        PhotoScaleMemory.keep("content://media/kiln.jpg", scale)
        assertEquals(scale, PhotoScaleMemory.scaleFor("content://media/kiln.jpg"))
        assertNull(PhotoScaleMemory.scaleFor("content://media/other.jpg"))
        assertNull(PhotoScaleMemory.scaleFor(null))
        PhotoScaleMemory.forget("content://media/kiln.jpg")
        assertNull(PhotoScaleMemory.scaleFor("content://media/kiln.jpg"))
    }
}
