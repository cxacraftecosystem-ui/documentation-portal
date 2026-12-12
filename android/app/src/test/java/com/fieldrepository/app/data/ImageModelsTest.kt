package com.fieldrepository.app.data

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageModelsTest {
    private val mib = 1024L * 1024L

    private fun measured(
        ramMib: Long?,
        freeStorage: Long? = 8L * 1024L * mib,
        abis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
        lowRam: Boolean? = false,
    ) = DeviceMeasurement(
        totalRamBytes = ramMib?.let { it * mib },
        lowRamDevice = lowRam,
        freeStorageBytes = freeStorage,
        abis = abis,
    )

    private fun file(model: ImageModel, bytes: Long = model.file.bytes, sha: String = model.file.sha256) =
        ModelArtifactManifestFile(
            fileName = model.file.fileName,
            url = "/api/${modelArtifactFilePath(model.artifactId, model.file.fileName)}",
            bytes = bytes,
            sha256 = sha,
            available = true,
        )

    private fun row(model: ImageModel, files: List<ModelArtifactManifestFile> = listOf(file(model)), kind: String = "image") =
        ModelArtifactRow(
            artifactId = model.artifactId,
            kind = kind,
            role = model.role.wire,
            minDeviceClass = model.minDeviceClass.name,
            requiredAbis = model.requiredAbis,
            available = true,
            totalBytes = model.file.bytes,
            files = files,
        )

    @Test
    fun theDeviceClassThresholdsMatchDesignerPortal() {
        assertEquals(DeviceClass.UNMEASURED, deviceClass(measured(ramMib = null)))
        assertEquals(DeviceClass.LOW_RAM, deviceClass(measured(ramMib = 3_071)))
        assertEquals(DeviceClass.SMALL_4GB, deviceClass(measured(ramMib = 3_072)))
        assertEquals(DeviceClass.MID_6_TO_8GB, deviceClass(measured(ramMib = 5_500)))
        assertEquals(DeviceClass.LARGE_12GB_PLUS, deviceClass(measured(ramMib = 11_000)))
        assertEquals(DeviceClass.LOW_RAM, deviceClass(measured(ramMib = 12_000, lowRam = true)))
    }

    @Test
    fun aDigestMustBeFullAndEqual() {
        val sha = IMAGE_MODEL_TEED.file.sha256
        assertEquals(ModelDigestVerification.VERIFIED, verifyModelDigest(sha, sha.uppercase()))
        assertEquals(ModelDigestVerification.MISMATCH, verifyModelDigest(sha, "0".repeat(64)))
        assertEquals(ModelDigestVerification.NO_PINNED_DIGEST, verifyModelDigest("", sha))
        assertEquals(ModelDigestVerification.MALFORMED, verifyModelDigest(sha, "abc"))
        assertTrue(runCatching { ModelArtifactFile("model.onnx", "abc", 1L) }.isFailure)
        assertTrue(runCatching { ModelArtifactFile("../model.onnx", sha, 1L) }.isFailure)
        assertTrue(runCatching { ModelArtifactFile("model.onnx", sha, 0L) }.isFailure)
    }

    @Test
    fun theCatalogueHoldsTheTwoPinnedExports() {
        assertEquals(listOf("teed-biped-5-opset17", "nafnet-sidd-width32-opset17"), IMAGE_MODELS.map { it.artifactId })
        assertEquals("model.fp32.onnx", IMAGE_MODEL_TEED.file.fileName)
        assertEquals(254_585L, IMAGE_MODEL_TEED.file.bytes)
        assertEquals("model.fp16.onnx", IMAGE_MODEL_NAFNET.file.fileName)
        assertEquals(58_852_486L, IMAGE_MODEL_NAFNET.file.bytes)
        assertEquals(DeviceClass.SMALL_4GB, IMAGE_MODEL_TEED.minDeviceClass)
        assertEquals(DeviceClass.MID_6_TO_8GB, IMAGE_MODEL_NAFNET.minDeviceClass)
        assertEquals(listOf("arm64-v8a"), IMAGE_MODEL_NAFNET.requiredAbis)
        assertEquals(IMAGE_MODEL_NAFNET, imageModel("nafnet-sidd-width32-opset17"))
        assertNull(imageModel("nafnet"))
    }

    @Test
    fun theRoutePathsAreBareSegmentsUnderModelArtifacts() {
        assertEquals(
            "model-artifacts/teed-biped-5-opset17/files/model.fp32.onnx",
            modelArtifactFilePath("teed-biped-5-opset17", "model.fp32.onnx"),
        )
        assertEquals(
            "https://api.example/api/model-artifacts/teed-biped-5-opset17/files/model.fp32.onnx",
            modelArtifactFileUrl("https://api.example/api/", "teed-biped-5-opset17", "model.fp32.onnx"),
        )
        assertTrue(runCatching { modelArtifactFilePath("..", "model.fp32.onnx") }.isFailure)
        assertTrue(runCatching { modelArtifactFilePath("teed", "a/b.onnx") }.isFailure)
    }

    @Test
    fun theListingParsesWithUnknownFieldsIgnored() {
        val body = """
            {"artifacts":[{"artifactId":"teed-biped-5-opset17","kind":"image","role":"edge",
              "minDeviceClass":"SMALL_4GB","requiredAbis":[],"web":{"minDeviceMemoryGb":2,"requiresWebGpu":false},
              "available":true,"totalBytes":254585,
              "files":[{"fileName":"model.fp32.onnx","url":"/api/model-artifacts/teed-biped-5-opset17/files/model.fp32.onnx",
                "mediaType":"application/octet-stream","bytes":254585,
                "sha256":"040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be","available":true}]}]}
        """.trimIndent()
        val listing = ApiClient.json.decodeFromString(ModelArtifactListing.serializer(), body)
        val only = listing.artifacts.single()
        assertEquals("image", only.kind)
        assertEquals("edge", only.role)
        assertEquals("SMALL_4GB", only.minDeviceClass)
        assertEquals(254_585L, only.files.single().bytes)
        assertEquals(ModelManifestVerdict.AGREES, imageModelVerdict(only, IMAGE_MODEL_TEED))
    }

    @Test
    fun theListingMustAgreeWithThePinOnSizeAndDigest() {
        val teed = IMAGE_MODEL_TEED
        assertEquals(ModelManifestVerdict.AGREES, imageModelVerdict(row(teed), teed))
        assertEquals(ModelManifestVerdict.DISAGREES_ON_SIZE, imageModelVerdict(row(teed, listOf(file(teed, bytes = 1L))), teed))
        assertEquals(
            ModelManifestVerdict.DISAGREES_ON_DIGEST,
            imageModelVerdict(row(teed, listOf(file(teed, sha = "0".repeat(64)))), teed),
        )
        assertEquals(ModelManifestVerdict.NOT_PUBLISHED, imageModelVerdict(row(teed, listOf(file(teed, sha = ""))), teed))
        assertEquals(ModelManifestVerdict.FILE_MISSING, imageModelVerdict(row(teed, emptyList()), teed))
        assertEquals(ModelManifestVerdict.ARTIFACT_ABSENT, imageModelVerdict(row(teed, kind = "speech"), teed))
        assertEquals(ModelManifestVerdict.ARTIFACT_ABSENT, imageModelVerdict(null, teed))
        assertEquals(ModelManifestVerdict.NOT_PUBLISHED, imageModelVerdict(row(teed).copy(available = false), teed))
    }

    @Test
    fun nothingIsOfferedWhileTheServerListsNoImageModels() {
        val phone = measured(ramMib = 12_000)
        assertTrue(imageModelOffers(null, phone).isEmpty())
        assertTrue(imageModelOffers(ModelArtifactListing(), phone).isEmpty())
        val speechOnly = ModelArtifactListing(listOf(ModelArtifactRow(artifactId = "speech", kind = "speech", available = true)))
        assertTrue(imageModelOffers(speechOnly, phone).isEmpty())
        val tampered = ModelArtifactListing(listOf(row(IMAGE_MODEL_TEED, listOf(file(IMAGE_MODEL_TEED, bytes = 7L)))))
        assertTrue(imageModelOffers(tampered, phone).isEmpty())
    }

    @Test
    fun theTierGateFollowsTheDeviceClass() {
        val listing = ModelArtifactListing(listOf(row(IMAGE_MODEL_TEED), row(IMAGE_MODEL_NAFNET)))
        fun offered(measurement: DeviceMeasurement) =
            imageModelOffers(listing, measurement).filterIsInstance<ImageModelOffer.Offered>().map { it.model.artifactId }

        assertEquals(emptyList<String>(), offered(measured(ramMib = null)))
        assertEquals(emptyList<String>(), offered(measured(ramMib = 2_000)))
        assertEquals(emptyList<String>(), offered(measured(ramMib = 6_000, lowRam = true)))
        assertEquals(listOf("teed-biped-5-opset17"), offered(measured(ramMib = 4_000)))
        assertEquals(listOf("teed-biped-5-opset17", "nafnet-sidd-width32-opset17"), offered(measured(ramMib = 8_000)))
        assertEquals(listOf("teed-biped-5-opset17", "nafnet-sidd-width32-opset17"), offered(measured(ramMib = 12_000)))

        assertEquals(ModelTierRefusal.FREE_RAM_UNMEASURED, imageModelRefusal(IMAGE_MODEL_TEED, measured(ramMib = null)))
        assertEquals(ModelTierRefusal.DEVICE_TOO_SMALL, imageModelRefusal(IMAGE_MODEL_TEED, measured(ramMib = 2_000)))
        assertEquals(ModelTierRefusal.DEVICE_TOO_SMALL, imageModelRefusal(IMAGE_MODEL_NAFNET, measured(ramMib = 4_000)))
    }

    @Test
    fun bothNeedArm64AndRoom() {
        val big = measured(ramMib = 12_000)
        assertEquals(ModelTierRefusal.ABI_NOT_BUILT_FOR, imageModelRefusal(IMAGE_MODEL_NAFNET, big.copy(abis = listOf("armeabi-v7a"))))
        assertEquals(ModelTierRefusal.ABI_UNMEASURED, imageModelRefusal(IMAGE_MODEL_NAFNET, big.copy(abis = emptyList())))
        assertEquals("arm64-v8a", IMAGE_MODEL_RUNTIME_ABI)
        assertEquals(ModelTierRefusal.ABI_NOT_BUILT_FOR, imageModelRefusal(IMAGE_MODEL_TEED, big.copy(abis = listOf("armeabi-v7a", "armeabi"))))
        assertEquals(ModelTierRefusal.ABI_NOT_BUILT_FOR, imageModelRefusal(IMAGE_MODEL_TEED, big.copy(abis = listOf("x86_64", "x86"))))
        assertEquals(ModelTierRefusal.ABI_UNMEASURED, imageModelRefusal(IMAGE_MODEL_TEED, big.copy(abis = emptyList())))
        assertNull(imageModelRefusal(IMAGE_MODEL_TEED, big.copy(abis = listOf("arm64-v8a"))))
        assertEquals(ModelTierRefusal.FREE_STORAGE_UNMEASURED, imageModelRefusal(IMAGE_MODEL_TEED, big.copy(freeStorageBytes = null)))
        val tight = MODEL_FREE_STORAGE_MARGIN_BYTES + IMAGE_MODEL_NAFNET.file.bytes - 1L
        assertEquals(ModelTierRefusal.NOT_ENOUGH_FREE_STORAGE, imageModelRefusal(IMAGE_MODEL_NAFNET, big.copy(freeStorageBytes = tight)))
        assertNull(imageModelRefusal(IMAGE_MODEL_NAFNET, big.copy(freeStorageBytes = tight), alreadyHereBytes = 1L))
        val refused = imageModelOffers(ModelArtifactListing(listOf(row(IMAGE_MODEL_NAFNET))), big.copy(freeStorageBytes = 0L))
        assertEquals(ModelTierRefusal.NOT_ENOUGH_FREE_STORAGE, (refused.single() as ImageModelOffer.Refused).refusal)
    }

    @Test
    fun resumeContinuesOnlyOnAnHonouredRange() {
        assertEquals(0L, resumeStartFrom(0L, 100L, serverAcceptsRanges = true))
        assertEquals(40L, resumeStartFrom(40L, 100L, serverAcceptsRanges = true))
        assertEquals(0L, resumeStartFrom(40L, 100L, serverAcceptsRanges = false))
        assertEquals(0L, resumeStartFrom(100L, 100L, serverAcceptsRanges = true))
        assertEquals(0L, resumeStartFrom(140L, 100L, serverAcceptsRanges = true))

        assertEquals(40L, resumeStartAfterResponse(206, "bytes 40-99/100", askedFrom = 40L))
        assertEquals(0L, resumeStartAfterResponse(200, null, askedFrom = 40L))
        assertEquals(0L, resumeStartAfterResponse(206, "bytes 0-99/100", askedFrom = 40L))
        assertEquals(0L, resumeStartAfterResponse(206, null, askedFrom = 40L))
        assertEquals(0L, resumeStartAfterResponse(200, null, askedFrom = 0L))
    }

    @Test
    fun theDigestIsTheSha256OfTheBytes() {
        val dir = Files.createTempDirectory("dw-image-digest").toFile()
        try {
            val abc = File(dir, "abc.bin").apply { writeText("abc") }
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256OfFile(abc))
            val empty = File(dir, "empty.bin").apply { writeBytes(ByteArray(0)) }
            assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256OfFile(empty))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun onlyAVerifiedPartIsPromoted() {
        val root = Files.createTempDirectory("dw-image-store").toFile()
        try {
            val payload = "abc".toByteArray()
            val model = IMAGE_MODEL_TEED.copy(
                file = ModelArtifactFile(
                    fileName = "model.fp32.onnx",
                    sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                    bytes = payload.size.toLong(),
                ),
            )
            val store = ImageModelStore(root)
            store.dirFor(model).mkdirs()

            store.partFor(model).writeBytes("abd".toByteArray())
            assertEquals(ImageModelInstallOutcome.DIGEST_MISMATCH, store.promote(model))
            assertFalse(store.partFor(model).exists())
            assertNull(store.installedFile(model))

            store.partFor(model).writeBytes("ab".toByteArray())
            assertEquals(2L, store.partialBytes(model))
            assertEquals(ImageModelInstallOutcome.DIGEST_MISMATCH, store.promote(model))

            store.partFor(model).writeBytes(payload)
            assertEquals(ImageModelInstallOutcome.INSTALLED, store.promote(model))
            assertTrue(store.verifyInstalled(model))
            assertEquals(
                ImageModelInstallOutcome.ALREADY_INSTALLED,
                runBlocking { store.install(okhttp3.OkHttpClient(), "http://127.0.0.1:9/api/", model) },
            )

            store.fileFor(model).writeBytes("abd".toByteArray())
            assertFalse(store.verifyInstalled(model))
            store.remove(model)
            assertNull(store.installedFile(model))
        } finally {
            root.deleteRecursively()
        }
    }
}
