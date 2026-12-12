package com.fieldrepository.app.data

import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CleanPhoto
import com.offlinetracer.pipeline.CleanPhotoOptions
import com.offlinetracer.pipeline.CleanPhotoReport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class CleanPhotoOutcome(val image: RgbaImage, val derivation: JsonObject)

interface CleanPhotoEngine {
    val supportsFlatten: Boolean
    val jpegQuality: Int
    fun clean(image: RgbaImage, evenOutLighting: Boolean, cancel: CancellationToken): CleanPhotoOutcome
}

object CleanPhotoEngines {
    val EVEN_LIGHTING_APPLIED: Boolean = CleanPhoto.CAPABILITIES.evenLighting

    val current: CleanPhotoEngine = EngineCleanPhoto
}

private val reportJson = Json { encodeDefaults = true }

internal fun cleanPhotoDerivation(report: CleanPhotoReport): JsonObject =
    CleanPhotoCopy.derivation(reportJson.encodeToJsonElement(CleanPhotoReport.serializer(), report).jsonObject)

private object EngineCleanPhoto : CleanPhotoEngine {
    override val supportsFlatten: Boolean = CleanPhotoEngines.EVEN_LIGHTING_APPLIED

    override val jpegQuality: Int = CleanPhoto.JPEG_QUALITY

    override fun clean(image: RgbaImage, evenOutLighting: Boolean, cancel: CancellationToken): CleanPhotoOutcome {
        val result = CleanPhoto.run(image, CleanPhotoOptions(evenLighting = evenOutLighting && supportsFlatten), cancel)
        return CleanPhotoOutcome(result.image, cleanPhotoDerivation(result.report))
    }
}
