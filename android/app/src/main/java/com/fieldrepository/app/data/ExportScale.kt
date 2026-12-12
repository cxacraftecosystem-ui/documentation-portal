package com.fieldrepository.app.data

import com.offlinetracer.export.PhotoScale
import com.offlinetracer.export.ScalePlane
import com.offlinetracer.export.TrueScale

object ExportScale {

    const val NOT_TO_SCALE: String = "Not to scale"

    fun scaleFromReference(referencePixels: Double, lengthMm: Double): PhotoScale? {
        if (!referencePixels.isFinite() || referencePixels <= 0.0) return null
        if (!lengthMm.isFinite() || lengthMm <= 0.0) return null
        val mmPerPx = lengthMm / referencePixels
        return if (TrueScale.isScale(mmPerPx)) PhotoScale(mmPerPx, ScalePlane.PHOTO) else null
    }

    fun exportSizeLabel(widthPx: Double, heightPx: Double, mmPerPx: Double?): String {
        if (mmPerPx == null || !TrueScale.isScale(mmPerPx)) return NOT_TO_SCALE
        if (!widthPx.isFinite() || !heightPx.isFinite() || widthPx <= 0.0 || heightPx <= 0.0) return NOT_TO_SCALE
        return TrueScale.formatPhysicalSize(TrueScale.physicalSize(widthPx, heightPx, mmPerPx))
    }
}
