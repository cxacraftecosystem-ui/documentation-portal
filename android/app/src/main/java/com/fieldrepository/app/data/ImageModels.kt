package com.fieldrepository.app.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs

private const val MIB: Long = 1024L * 1024L

const val LOW_RAM_CEILING_BYTES: Long = 3L * 1024L * MIB

const val FOUR_GB_CEILING_BYTES: Long = 5_500L * MIB

const val EIGHT_GB_CEILING_BYTES: Long = 11_000L * MIB

const val MODEL_FREE_STORAGE_MARGIN_BYTES: Long = 1024L * MIB

enum class DeviceClass {
    UNMEASURED,

    LOW_RAM,

    SMALL_4GB,

    MID_6_TO_8GB,

    LARGE_12GB_PLUS,
}

data class DeviceMeasurement(
    val totalRamBytes: Long? = null,
    val lowRamDevice: Boolean? = null,
    val freeStorageBytes: Long? = null,
    val abis: List<String> = emptyList(),
)

fun deviceClass(measurement: DeviceMeasurement): DeviceClass {
    if (measurement.lowRamDevice == true) return DeviceClass.LOW_RAM
    val total = measurement.totalRamBytes
    if (total == null || total <= 0L) return DeviceClass.UNMEASURED
    return when {
        total < LOW_RAM_CEILING_BYTES -> DeviceClass.LOW_RAM
        total < FOUR_GB_CEILING_BYTES -> DeviceClass.SMALL_4GB
        total < EIGHT_GB_CEILING_BYTES -> DeviceClass.MID_6_TO_8GB
        else -> DeviceClass.LARGE_12GB_PLUS
    }
}

fun measureDevice(context: Context): DeviceMeasurement {
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memory = manager?.let { ActivityManager.MemoryInfo().also(it::getMemoryInfo) }
    val free = runCatching { StatFs(context.noBackupFilesDir.absolutePath).availableBytes }.getOrNull()
    return DeviceMeasurement(
        totalRamBytes = memory?.totalMem?.takeIf { it > 0L },
        lowRamDevice = manager?.isLowRamDevice,
        freeStorageBytes = free,
        abis = Build.SUPPORTED_ABIS.toList(),
    )
}

fun deviceClassAtLeast(actual: DeviceClass, minimum: DeviceClass): Boolean =
    actual != DeviceClass.UNMEASURED && actual.ordinal >= minimum.ordinal

const val IMAGE_MODEL_RUNTIME_ABI: String = "arm64-v8a"

enum class ImageModelRole(val wire: String) {
    EDGE("edge"),

    DENOISE("denoise"),
}

data class ImageModel(
    val artifactId: String,
    val role: ImageModelRole,
    val file: ModelArtifactFile,
    val minDeviceClass: DeviceClass,
    val requiredAbis: List<String> = emptyList(),
) {
    init {
        require(isBarePathSegment(artifactId)) { "“$artifactId” is not a bare artifact id" }
        require(minDeviceClass != DeviceClass.UNMEASURED) { "$artifactId needs a measured minimum device class" }
    }

    val files: List<ModelArtifactFile> get() = listOf(file)
}

val IMAGE_MODEL_TEED: ImageModel = ImageModel(
    artifactId = "teed-biped-5-opset17",
    role = ImageModelRole.EDGE,
    file = ModelArtifactFile(
        fileName = "model.fp32.onnx",
        sha256 = "040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be",
        bytes = 254_585L,
    ),
    minDeviceClass = DeviceClass.SMALL_4GB,
)

val IMAGE_MODEL_NAFNET: ImageModel = ImageModel(
    artifactId = "nafnet-sidd-width32-opset17",
    role = ImageModelRole.DENOISE,
    file = ModelArtifactFile(
        fileName = "model.fp16.onnx",
        sha256 = "2ebb2a0b6787aac210c26b7e4fa971bf4bfafa29623d076844b75c3f913f3246",
        bytes = 58_852_486L,
    ),
    minDeviceClass = DeviceClass.MID_6_TO_8GB,
    requiredAbis = listOf("arm64-v8a"),
)

val IMAGE_MODELS: List<ImageModel> = listOf(IMAGE_MODEL_TEED, IMAGE_MODEL_NAFNET)

fun imageModel(artifactId: String): ImageModel? = IMAGE_MODELS.firstOrNull { it.artifactId == artifactId }

fun imageModelVerdict(row: ModelArtifactRow?, pinned: ImageModel): ModelManifestVerdict =
    modelArtifactVerdict(row, pinned.artifactId, MODEL_ARTIFACT_KIND_IMAGE, pinned.files)

enum class ModelTierRefusal {
    FREE_RAM_UNMEASURED,

    DEVICE_TOO_SMALL,

    ABI_UNMEASURED,

    ABI_NOT_BUILT_FOR,

    FREE_STORAGE_UNMEASURED,

    NOT_ENOUGH_FREE_STORAGE,
}

fun imageModelRefusal(
    model: ImageModel,
    measurement: DeviceMeasurement,
    alreadyHereBytes: Long = 0L,
): ModelTierRefusal? {
    val deviceClass = deviceClass(measurement)
    if (deviceClass == DeviceClass.UNMEASURED) return ModelTierRefusal.FREE_RAM_UNMEASURED
    if (!deviceClassAtLeast(deviceClass, model.minDeviceClass)) return ModelTierRefusal.DEVICE_TOO_SMALL
    if (measurement.abis.isEmpty()) return ModelTierRefusal.ABI_UNMEASURED
    if (IMAGE_MODEL_RUNTIME_ABI !in measurement.abis) return ModelTierRefusal.ABI_NOT_BUILT_FOR
    if (model.requiredAbis.isNotEmpty() && model.requiredAbis.none { it in measurement.abis }) {
        return ModelTierRefusal.ABI_NOT_BUILT_FOR
    }
    val free = measurement.freeStorageBytes ?: return ModelTierRefusal.FREE_STORAGE_UNMEASURED
    val need = (model.file.bytes - alreadyHereBytes).coerceAtLeast(0L) + MODEL_FREE_STORAGE_MARGIN_BYTES
    if (free < need) return ModelTierRefusal.NOT_ENOUGH_FREE_STORAGE
    return null
}

sealed interface ImageModelOffer {
    val model: ImageModel

    data class Offered(override val model: ImageModel, val row: ModelArtifactRow) : ImageModelOffer

    data class Refused(override val model: ImageModel, val refusal: ModelTierRefusal) : ImageModelOffer
}

fun imageModelOffers(
    listing: ModelArtifactListing?,
    measurement: DeviceMeasurement,
): List<ImageModelOffer> {
    val rows = listing?.artifacts.orEmpty().filter { it.kind == MODEL_ARTIFACT_KIND_IMAGE }
    return IMAGE_MODELS.mapNotNull { pinned ->
        val row = rows.firstOrNull { it.artifactId == pinned.artifactId } ?: return@mapNotNull null
        if (imageModelVerdict(row, pinned) != ModelManifestVerdict.AGREES) return@mapNotNull null
        val refusal = imageModelRefusal(pinned, measurement)
        if (refusal == null) ImageModelOffer.Offered(pinned, row) else ImageModelOffer.Refused(pinned, refusal)
    }
}
