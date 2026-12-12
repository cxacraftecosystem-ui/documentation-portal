package com.fieldrepository.app.data

import androidx.compose.runtime.mutableStateMapOf
import com.offlinetracer.export.PhotoScale

object PhotoScaleMemory {

    private val scales = mutableStateMapOf<String, PhotoScale>()

    fun keep(photoKey: String, scale: PhotoScale) {
        if (photoKey.isNotEmpty()) scales[photoKey] = scale
    }

    fun forget(photoKey: String) {
        scales.remove(photoKey)
    }

    fun scaleFor(photoKey: String?): PhotoScale? =
        if (photoKey.isNullOrEmpty()) null else scales[photoKey]
}
