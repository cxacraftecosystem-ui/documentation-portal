package com.fieldrepository.app.data

import com.offlinetracer.models.DenoiseProbe
import com.offlinetracer.models.LearnedCleanPhoto
import java.util.Locale

enum class LearnedStep {
    DOWNLOAD,

    DOWNLOADING,

    READY,
}

fun learnedOfferedIds(
    listing: ModelArtifactListing?,
    remembered: Set<String>,
    measurement: DeviceMeasurement,
    installedIds: Set<String> = emptySet(),
): Set<String> {
    if (listing != null) {
        return imageModelOffers(listing, measurement)
            .filterIsInstance<ImageModelOffer.Offered>()
            .map { it.model.artifactId }
            .toSet()
    }
    return IMAGE_MODELS
        .filter { it.artifactId in remembered }
        .filter { model ->
            val here = if (model.artifactId in installedIds) model.file.bytes else 0L
            imageModelRefusal(model, measurement, alreadyHereBytes = here) == null
        }
        .map { it.artifactId }
        .toSet()
}

fun learnedStep(offered: Boolean, installed: Boolean, downloading: Boolean): LearnedStep? = when {
    !offered -> null
    installed -> LearnedStep.READY
    downloading -> LearnedStep.DOWNLOADING
    else -> LearnedStep.DOWNLOAD
}

fun learnedEdgesShouldLoad(offered: Boolean, installed: Boolean): Boolean = offered && installed

fun learnedDenoiseStep(
    offered: Boolean,
    installed: Boolean,
    downloading: Boolean,
    probe: DenoiseProbe?,
    beneficial: Boolean = LearnedCleanPhoto.BENEFICIAL,
): LearnedStep? {
    if (!beneficial) return null
    val step = learnedStep(offered, installed, downloading) ?: return null
    if (step != LearnedStep.READY) return step
    return if (LearnedCleanPhoto.offered(probe, beneficial)) LearnedStep.READY else null
}

fun learnedProgress(received: Long, total: Long): Float =
    if (total <= 0L) 0f else (received.toDouble() / total.toDouble()).coerceIn(0.0, 1.0).toFloat()

fun learnedDownloadLine(received: Long, total: Long): String =
    "${modelBytesLabel(received)} of ${modelBytesLabel(total)}"

fun learnedTileLine(done: Int, total: Int): String = "Tile $done of $total"

fun modelBytesLabel(bytes: Long?): String {
    if (bytes == null) return "unmeasured"
    val kb = 1000.0
    val mb = kb * 1000.0
    val gb = mb * 1000.0
    val magnitude = kotlin.math.abs(bytes.toDouble())
    return when {
        magnitude >= gb -> String.format(Locale.ROOT, "%.1f GB", bytes / gb)
        magnitude >= mb -> String.format(Locale.ROOT, "%.0f MB", bytes / mb)
        else -> String.format(Locale.ROOT, "%.0f kB", bytes / kb)
    }
}
