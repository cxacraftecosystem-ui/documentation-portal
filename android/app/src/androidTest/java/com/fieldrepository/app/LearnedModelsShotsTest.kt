package com.fieldrepository.app

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldrepository.app.data.IMAGE_MODEL_NAFNET
import com.fieldrepository.app.data.IMAGE_MODEL_TEED
import com.fieldrepository.app.data.MODEL_ARTIFACT_KIND_IMAGE
import com.fieldrepository.app.data.ModelArtifactManifestFile
import com.fieldrepository.app.data.DeviceMeasurement
import com.fieldrepository.app.data.ImageModel
import com.fieldrepository.app.data.ModelArtifactListing
import com.fieldrepository.app.data.ModelArtifactRow
import com.fieldrepository.app.data.learnedDenoiseStep
import com.fieldrepository.app.data.learnedOfferedIds
import com.fieldrepository.app.data.learnedStep
import com.fieldrepository.app.data.modelArtifactFilePath
import com.fieldrepository.app.ui.FieldRepositoryTheme
import com.fieldrepository.app.ui.trace.TRACE_EDGE_ENGINE_CONTROL
import com.fieldrepository.app.ui.trace.LearnedDenoiseRow
import com.fieldrepository.app.ui.trace.LearnedTileProgress
import com.fieldrepository.app.ui.trace.TracePanelLabel
import com.fieldrepository.app.ui.trace.TraceChoiceRow
import com.fieldrepository.app.ui.trace.TraceLearned
import com.fieldrepository.app.ui.field
import com.offlinetracer.models.DenoiseProbe
import com.offlinetracer.models.LearnedCleanPhoto
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LearnedModelsShotsTest {
    @get:Rule
    val compose = createComposeRule()

    private val mib = 1024L * 1024L

    private val device = DeviceMeasurement(
        totalRamBytes = 8_000L * mib,
        lowRamDevice = false,
        freeStorageBytes = 16L * 1024L * mib,
        abis = listOf("arm64-v8a"),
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

    private val offered = learnedOfferedIds(
        ModelArtifactListing(listOf(row(IMAGE_MODEL_TEED), row(IMAGE_MODEL_NAFNET))),
        emptySet(),
        device,
    )

    private val probe = DenoiseProbe(12, 780.0, 9_360.0, LearnedCleanPhoto.BUDGET_MS)

    private fun edges(installed: Boolean, downloading: Boolean, received: Long = 0L): TraceLearned {
        val model = IMAGE_MODEL_TEED
        val step = learnedStep(model.artifactId in offered, installed, downloading)!!
        return TraceLearned(step, model.file.bytes, received)
    }

    private fun denoise(installed: Boolean, downloading: Boolean, received: Long = 0L): TraceLearned {
        val model = IMAGE_MODEL_NAFNET
        val step = learnedDenoiseStep(model.artifactId in offered, installed, downloading, probe, beneficial = true)!!
        return TraceLearned(step, model.file.bytes, received)
    }

    @Composable
    private fun Card(content: @Composable ColumnScope.() -> Unit) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.field.surface100, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }

    private fun shoot(name: String, widthDp: Int, heightDp: Int, density: Float, body: @Composable ColumnScope.() -> Unit) {
        compose.setContent {
            FieldRepositoryTheme(darkTheme = false) {
                CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                    Box(
                        Modifier
                            .requiredSize(widthDp.dp, heightDp.dp)
                            .background(MaterialTheme.colorScheme.background)
                            .testTag("design.frame"),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Column(
                            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            content = body,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        Thread.sleep(400)
        compose.waitForIdle()
        val bitmap = compose.onNodeWithTag("design.frame").captureToImage().asAndroidBitmap()
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "design-fidelity/AndroidLearnedModels")
        root.mkdirs()
        File(root, "impl-android-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun edgeStates(name: String, widthDp: Int, heightDp: Int, density: Float, states: List<Pair<String, TraceLearned>>) {
        assertEquals(setOf(IMAGE_MODEL_TEED.artifactId, IMAGE_MODEL_NAFNET.artifactId), offered)
        val control = TRACE_EDGE_ENGINE_CONTROL!!
        shoot(name, widthDp, heightDp, density) {
            states.forEach { (selected, learned) ->
                Card {
                    TracePanelLabel(control.group)
                    TraceChoiceRow(control, selected, selected == "MODEL", true, null, {}, learned)
                }
            }
        }
    }

    private val download get() = "FDOG" to edges(installed = false, downloading = false)

    private val downloading get() = "FDOG" to edges(installed = false, downloading = true, received = 131_072L)

    private val ready get() = "MODEL" to edges(installed = true, downloading = false)

    private fun denoiseStates(name: String, widthDp: Int, heightDp: Int, density: Float) {
        shoot(name, widthDp, heightDp, density) {
            Card { LearnedDenoiseRow(denoise(installed = false, downloading = false), null, false, true) {} }
            Card { LearnedDenoiseRow(denoise(installed = false, downloading = true, received = 21_400_000L), null, false, true) {} }
            Card { LearnedDenoiseRow(denoise(installed = true, downloading = false), probe, true, true) {} }
            Card { LearnedTileProgress(5, 12) }
        }
    }

    @Test fun edgesPhone() = edgeStates("edges-phone", 390, 844, 2f, listOf(download))

    @Test fun edgesDownloadingPhone() = edgeStates("edges-downloading-phone", 390, 844, 2f, listOf(downloading))

    @Test fun edgesReadyPhone() = edgeStates("edges-ready-phone", 390, 844, 2f, listOf(ready))

    @Test fun edgesTablet() = edgeStates("edges-tablet", 1280, 1000, 1f, listOf(download, downloading, ready))

    @Test fun denoisePhone() = denoiseStates("denoise-phone", 390, 844, 2f)

    @Test fun denoiseTablet() = denoiseStates("denoise-tablet", 1280, 800, 1f)
}
