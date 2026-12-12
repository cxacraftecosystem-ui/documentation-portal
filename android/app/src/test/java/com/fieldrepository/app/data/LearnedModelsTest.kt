package com.fieldrepository.app.data

import com.fieldrepository.app.ui.trace.TraceLearned
import com.fieldrepository.app.ui.trace.TraceValue
import com.fieldrepository.app.ui.trace.learnedDenoiseEstimate
import com.fieldrepository.app.ui.trace.learnedEdgeChipLabel
import com.fieldrepository.app.ui.trace.learnedEdgePatch
import com.offlinetracer.imaging.EdgeModelRegistry
import com.offlinetracer.imaging.LearnedSpec
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.models.DenoiseProbe
import com.offlinetracer.models.LearnedCleanPhoto
import com.offlinetracer.models.LearnedDenoiseSkipped
import com.offlinetracer.models.LearnedEdges
import com.offlinetracer.models.TensorRunner
import com.offlinetracer.pipeline.EdgeEngine
import com.offlinetracer.pipeline.EdgeParams
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedModelsTest {
    private val mib = 1024L * 1024L

    private fun measured(ramMib: Long, abis: List<String> = listOf("arm64-v8a", "armeabi-v7a")) = DeviceMeasurement(
        totalRamBytes = ramMib * mib,
        lowRamDevice = false,
        freeStorageBytes = 8L * 1024L * mib,
        abis = abis,
    )

    private fun row(model: ImageModel) = ModelArtifactRow(
        artifactId = model.artifactId,
        kind = MODEL_ARTIFACT_KIND_IMAGE,
        role = model.role.wire,
        available = true,
        totalBytes = model.file.bytes,
        files = listOf(
            ModelArtifactManifestFile(
                fileName = model.file.fileName,
                url = "/api/${modelArtifactFilePath(model.artifactId, model.file.fileName)}",
                bytes = model.file.bytes,
                sha256 = model.file.sha256,
                available = true,
            ),
        ),
    )

    private val both = ModelArtifactListing(listOf(row(IMAGE_MODEL_TEED), row(IMAGE_MODEL_NAFNET)))

    private val teed = IMAGE_MODEL_TEED.artifactId

    private val nafnet = IMAGE_MODEL_NAFNET.artifactId

    private val echo = TensorRunner { input, _, _, _ -> input.copyOf() }

    @After
    fun forget() {
        LearnedEdges.unload()
    }

    @Test
    fun aSwitchedOffListingOffersNothing() {
        assertEquals(emptySet<String>(), learnedOfferedIds(ModelArtifactListing(), emptySet(), measured(8_000)))
        assertEquals(emptySet<String>(), learnedOfferedIds(ModelArtifactListing(), setOf(teed, nafnet), measured(8_000)))
        assertEquals(emptySet<String>(), learnedOfferedIds(null, emptySet(), measured(8_000)))
        assertNull(learnedStep(offered = false, installed = true, downloading = false))
        assertNull(learnedDenoiseStep(offered = false, installed = true, downloading = false, probe = null))
    }

    @Test
    fun theGateDecidesWhichListedModelsAreOffered() {
        assertEquals(setOf(teed, nafnet), learnedOfferedIds(both, emptySet(), measured(8_000)))
        assertEquals(setOf(teed), learnedOfferedIds(both, emptySet(), measured(4_000)))
        assertEquals(emptySet<String>(), learnedOfferedIds(both, emptySet(), measured(8_000, listOf("x86_64"))))
        assertEquals(emptySet<String>(), learnedOfferedIds(both, emptySet(), measured(2_000)))
    }

    @Test
    fun offlineTheLastListingStandsButTheGateStillRuns() {
        assertEquals(setOf(teed), learnedOfferedIds(null, setOf(teed), measured(8_000)))
        assertEquals(setOf(teed), learnedOfferedIds(null, setOf(teed, nafnet), measured(4_000)))
        assertEquals(emptySet<String>(), learnedOfferedIds(null, setOf(teed), measured(8_000, listOf("x86_64"))))
    }

    @Test
    fun theStepFollowsTheDownload() {
        assertEquals(LearnedStep.DOWNLOAD, learnedStep(offered = true, installed = false, downloading = false))
        assertEquals(LearnedStep.DOWNLOADING, learnedStep(offered = true, installed = false, downloading = true))
        assertEquals(LearnedStep.READY, learnedStep(offered = true, installed = true, downloading = false))
        assertTrue(learnedEdgesShouldLoad(offered = true, installed = true))
        assertFalse(learnedEdgesShouldLoad(offered = false, installed = true))
        assertFalse(learnedEdgesShouldLoad(offered = true, installed = false))
    }

    @Test
    fun learnedDenoiseIsOfferedOnlyWithinTheAndroidBudget() {
        val budget = LearnedSpec.DENOISE_BUDGET_ANDROID_MS.toLong()
        val quick = DenoiseProbe(12, 800.0, 9_600.0, budget)
        val slow = DenoiseProbe(40, 900.0, 36_000.0, budget)
        assertEquals(30_000L, LearnedCleanPhoto.BUDGET_MS)
        assertEquals(LearnedStep.READY, learnedDenoiseStep(offered = true, installed = true, downloading = false, probe = quick, beneficial = true))
        assertNull(learnedDenoiseStep(offered = true, installed = true, downloading = false, probe = quick))
        assertNull(learnedDenoiseStep(offered = true, installed = true, downloading = false, probe = slow, beneficial = true))
        assertNull(learnedDenoiseStep(offered = true, installed = true, downloading = false, probe = null, beneficial = true))
        assertEquals(LearnedStep.DOWNLOAD, learnedDenoiseStep(offered = true, installed = false, downloading = false, probe = null, beneficial = true))
        assertNull(learnedDenoiseStep(offered = true, installed = false, downloading = false, probe = null))
        assertEquals("About 10 s for this photo", learnedDenoiseEstimate(quick))
    }

    @Test
    fun theEdgeChoiceNamesItsSizeUntilItIsHere() {
        assertEquals("Learned (motifs; weaker on texture) · 255 kB", learnedEdgeChipLabel(TraceLearned(LearnedStep.DOWNLOAD, IMAGE_MODEL_TEED.file.bytes)))
        assertEquals("Learned (motifs; weaker on texture)", learnedEdgeChipLabel(TraceLearned(LearnedStep.READY, IMAGE_MODEL_TEED.file.bytes)))
        assertEquals(
            mapOf("edge.engine" to TraceValue.Choice("MODEL"), "edge.modelId" to TraceValue.Choice(teed)),
            learnedEdgePatch(),
        )
        assertEquals("120 kB of 255 kB", learnedDownloadLine(120_000L, IMAGE_MODEL_TEED.file.bytes))
        assertEquals(0.5f, learnedProgress(50L, 100L), 0f)
    }

    @Test
    fun learnedEdgesRegisterOnlyWhileLoaded() {
        assertNull(EdgeModelRegistry.byId(LearnedSpec.EDGE_MODEL_ID))
        LearnedEdges.attach(echo)
        assertTrue(LearnedEdges.loaded)
        assertNotNull(EdgeModelRegistry.byId(LearnedSpec.EDGE_MODEL_ID))
        assertTrue(LearnedEdges.prepare(LearnedEdges.wanted(EdgeParams(engine = EdgeEngine.MODEL, modelId = teed))) {})
        assertFalse(LearnedEdges.prepare(LearnedEdges.wanted(EdgeParams(engine = EdgeEngine.FDOG))) {})
        assertNotNull(EdgeModelRegistry.byId(LearnedSpec.EDGE_MODEL_ID))
        LearnedEdges.unload()
        assertFalse(LearnedEdges.loaded)
        assertNull(EdgeModelRegistry.byId(LearnedSpec.EDGE_MODEL_ID))
        assertFalse(LearnedEdges.prepare(true) {})
    }

    @Test
    fun theLearnedCleanPhotoRecordsWhatRanAndWhatWasSkipped() {
        val pixels = IntArray(48 * 40) { i -> 0xff000000.toInt() or ((i * 37) and 0xffffff) }
        val image = RgbaImage(48, 40, pixels)

        val ran = LearnedCleanPhoto.run(image, echo)
        assertNotNull(ran.learnedDenoise)
        val record = ran.learnedDenoise!!
        assertEquals(LearnedSpec.DENOISE_METHOD, record.method)
        assertEquals(nafnet, record.modelId)
        assertEquals(IMAGE_MODEL_NAFNET.file.sha256, record.sha256)
        assertEquals(1, record.tiles)
        assertNull(ran.learnedDenoiseSkipped)
        assertFalse(ran.report.params.deblock)
        val json = LearnedCleanPhoto.reportJson(ran)
        assertEquals("CLEAN_PHOTO", json["method"]!!.jsonPrimitive.content)
        assertEquals(LearnedSpec.DENOISE_SHA256, json["learnedDenoise"]!!.jsonObject["sha256"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, json["learnedDenoiseSkipped"])

        val unavailable = LearnedCleanPhoto.run(image, null)
        assertNull(unavailable.learnedDenoise)
        assertEquals(LearnedDenoiseSkipped.UNAVAILABLE, unavailable.learnedDenoiseSkipped)
        assertEquals("UNAVAILABLE", LearnedCleanPhoto.reportJson(unavailable)["learnedDenoiseSkipped"]!!.jsonPrimitive.content)

        val slow = TensorRunner { input, _, _, _ ->
            Thread.sleep(5)
            input.copyOf()
        }
        val skipped = LearnedCleanPhoto.run(image, slow, budgetMs = 1L)
        assertEquals(LearnedDenoiseSkipped.BUDGET, skipped.learnedDenoiseSkipped)
        assertNull(skipped.learnedDenoise)
    }

    @Test
    fun learnedDenoiseIsOfferedBesideEvenOutLightingAndStaysOffUntilChosen() {
        assertTrue(LearnedSpec.DENOISE_OFFERED)
        assertEquals("Learned denoise (camera noise)", LearnedSpec.DENOISE_LABEL)
        assertTrue(CleanPhotoCopy.offersLearnedDenoise())
        assertFalse(CleanPhotoCopy.offersLearnedDenoise(beneficial = false))
        assertNull(learnedDenoiseStep(offered = true, installed = true, downloading = false, probe = null))
        val source = java.io.File("src/main/java/com/fieldrepository/app/ui/trace/CleanPhotoDialog.kt").readText()
        val toggle = source.indexOf("label = CleanPhotoCopy.EVEN_OUT_LIGHTING")
        val slot = source.indexOf("learnedDenoise?.invoke()")
        assertTrue(toggle >= 0 && slot > toggle)
        assertTrue(source.contains("val learnedMounted = CleanPhotoCopy.offersLearnedDenoise()"))
        assertTrue(source.contains("var learned by remember(original.id) { mutableStateOf(false) }"))
        assertTrue(source.contains("learnedDenoise = if (learnedMounted) {"))
        assertTrue(source.contains("LearnedDenoiseOption("))
    }

    @Test
    fun aLearnedCleanKeepsItsModelRecordInTheProvenanceSettings() {
        val base = JsonObject(
            mapOf(
                "method" to JsonPrimitive("CLEAN_PHOTO"),
                "params" to JsonObject(mapOf("mode" to JsonPrimitive("AUTO"))),
            ),
        )
        val record = JsonObject(mapOf("modelId" to JsonPrimitive("nafnet-sidd-width32-opset17")))
        val learned = CleanPhotoCopy.learnedDerivation(base, record)
        assertEquals(record, learned["params"]!!.jsonObject["learnedDenoise"])
        assertEquals(JsonPrimitive("AUTO"), learned["params"]!!.jsonObject["mode"])
        assertEquals(base, CleanPhotoCopy.learnedDerivation(base, null))
    }
}
