package com.fieldrepository.app.explorer.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldrepository.app.ui.FieldRepositoryTheme
import com.fieldrepository.app.ui.trace.TraceExportCard
import com.fieldrepository.app.ui.trace.TraceExporterUnavailable
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TraceExportScaleShotsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(variant: String, widthDp: Int, heightDp: Int, density: Float, mmPerPx: Double?) {
        compose.setContent {
            FieldRepositoryTheme(darkTheme = false) {
                CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                        Box(
                            Modifier
                                .requiredSize(widthDp.dp, heightDp.dp)
                                .background(MaterialTheme.colorScheme.surface)
                                .testTag("design.frame"),
                        ) {
                            TraceExportCard(
                                traceSvg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1600\" height=\"1200\"/>",
                                geometry = null,
                                documentWidth = 1600,
                                documentHeight = 1200,
                                documentBackground = null,
                                sourceName = "Block-print-motif.jpg",
                                shapeCount = 42,
                                nodeCount = 910,
                                isPreview = false,
                                exporter = TraceExporterUnavailable(),
                                busy = false,
                                onBusyChange = {},
                                onError = {},
                                mmPerPx = mmPerPx,
                                scaleSet = mmPerPx != null,
                                onSetScale = {},
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("trace-export-size", useUnmergedTree = true)
            .assertTextEquals(if (mmPerPx == null) "Not to scale" else "400 × 300 mm")
        compose.onNodeWithText(if (mmPerPx == null) "Set scale" else "Change scale").assertExists()
        Thread.sleep(300)
        compose.waitForIdle()

        val bitmap = compose.onNodeWithTag("design.frame").captureToImage().asAndroidBitmap()
        val root = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "design-fidelity/AndroidTraceScale",
        )
        root.mkdirs()
        File(root, "impl-android-$variant.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun phoneNotToScale() = shoot("not-to-scale", 390, 844, 2f, null)

    @Test fun phoneScaled() = shoot("scaled", 390, 844, 2f, 0.25)

    @Test fun tabletNotToScale() = shoot("not-to-scale-tablet", 1280, 800, 1f, null)

    @Test fun tabletScaled() = shoot("scaled-tablet", 1280, 800, 1f, 0.25)
}
