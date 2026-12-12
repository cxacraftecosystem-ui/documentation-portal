package com.fieldrepository.app.ui.trace

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldrepository.app.AndroidSavedMediaPreview
import com.fieldrepository.app.data.CleanPhotoCopy
import com.fieldrepository.app.data.CleanPhotoEngines
import com.fieldrepository.app.data.MediaFileDto
import com.fieldrepository.app.explorer.portal.DesignTheme
import com.fieldrepository.app.ui.MediaViewerContent
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class CleanPhotoShotsTest {
    @get:Rule
    val compose = createComposeRule()

    private val board = "clean-AndroidCleanPhoto"
    private val width = 720
    private val height = 540
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun photo(): IntArray {
        val random = Random(11)
        val palette = arrayOf(intArrayOf(176, 62, 44), intArrayOf(32, 54, 96), intArrayOf(222, 196, 150))
        return IntArray(width * height) { i ->
            val x = i % width
            val y = i / width
            val base = palette[(y / 60) % palette.size]
            val shade = if ((x / 30 + y / 30) % 2 == 0) 1.0 else 0.8
            val grain = random.nextGaussian() * 16
            fun channel(v: Int) = (v * shade + grain).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (channel(base[0]) shl 16) or (channel(base[1]) shl 8) or channel(base[2])
        }
    }

    private fun bitmap(pixels: IntArray, w: Int, h: Int): Bitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)

    private fun jpeg(name: String, image: Bitmap): Uri {
        val dir = File(context.cacheDir, "clean-shots").apply { mkdirs() }
        val file = File(dir, name)
        file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return Uri.fromFile(file)
    }

    private fun save(name: String, bitmap: Bitmap) {
        val root = File(context.getExternalFilesDir(null), "design-fidelity/$board")
        root.mkdirs()
        File(root, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shoot(variant: String, tablet: Boolean, settle: Long = 600, content: @Composable () -> Unit) {
        val widthDp = if (tablet) 1280 else 390
        val heightDp = if (tablet) 800 else 844
        compose.setContent {
            DesignTheme(false) {
                CompositionLocalProvider(LocalDensity provides Density(if (tablet) 1f else 2f, 1f)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                        Box(
                            Modifier.requiredSize(widthDp.dp, heightDp.dp).background(MaterialTheme.colorScheme.background).testTag("design.frame"),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            content()
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        Thread.sleep(settle)
        compose.waitForIdle()
        val suffix = listOfNotNull(variant, if (tablet) "tablet" else null).joinToString("-")
        save("impl-android-$suffix", compose.onNodeWithTag("design.frame").captureToImage().asAndroidBitmap())
    }

    private fun cleaned(lit: Boolean = false): CleanPlates {
        val source = photo()
        val outcome = CleanPhotoEngines.current.clean(RgbaImage(width, height, source.copyOf()), lit, CancellationToken())
        assertTrue(outcome.derivation.containsKey("sigmaY_before"))
        return CleanPlates(
            before = bitmap(source, width, height).asImageBitmap(),
            after = bitmap(outcome.image.pixels, outcome.image.width, outcome.image.height).asImageBitmap(),
            width = outcome.image.width,
            height = outcome.image.height,
            derivation = outcome.derivation,
        )
    }

    private fun media(id: String, uri: Uri, derivedFromId: String? = null, copies: List<String> = emptyList(), name: String) = MediaFileDto(
        id = id,
        originalFilename = name,
        mediaType = "IMAGE",
        mimeType = "image/jpeg",
        url = uri.toString(),
        linkedRecordType = "product",
        linkedRecordId = "p-1",
        derivedFromId = derivedFromId,
        derivedCopyIds = copies,
    )

    @Composable
    private fun viewer(uri: Uri) {
        MediaViewerContent(
            uri = uri,
            mediaType = "IMAGE",
            onSave = {},
            offlinePreview = null,
            onDismiss = {},
            expand = null,
            onClean = {},
        )
    }

    @Composable
    private fun wipe(plates: CleanPlates, lit: Boolean = false) {
        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)),
            contentAlignment = Alignment.Center,
        ) {
            CleanPhotoPanel(
                state = CleanState.Ready(plates),
                showEvenOut = CleanPhotoEngines.current.supportsFlatten,
                evenOut = lit,
                saving = false,
                saveError = null,
                onEvenOut = {},
                onCancel = {},
                onSave = {},
            )
        }
    }

    @Composable
    private fun list(original: Uri, copy: Uri) {
        val items = listOf(
            media("c1", copy, derivedFromId = "m1", name = "FieldRepository_Product_2026-12-12_1100_Cleaned-Photo.jpg"),
            media("m1", original, copies = listOf("c1"), name = "FieldRepository_Product_2026-12-11_1642_Photo_01.jpg"),
            media("m2", original, name = "FieldRepository_Product_2026-12-11_1645_Photo_02.jpg"),
        )
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Recent saved media", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            CleanPhotoCopy.besideOriginals(items).forEach { item ->
                AndroidSavedMediaPreview(context = LocalContext.current, media = item)
            }
        }
    }

    private fun originalUri(): Uri = jpeg("original.jpg", bitmap(photo(), width, height))

    private fun copyUri(): Uri {
        val plates = cleaned()
        return jpeg("cleaned.jpg", plates.after.asAndroidBitmap())
    }

    @Test fun viewerPhone() {
        val uri = originalUri()
        shoot("viewer", tablet = false, settle = 2000) { viewer(uri) }
    }

    @Test fun viewerTablet() {
        val uri = originalUri()
        shoot("viewer", tablet = true, settle = 2000) { viewer(uri) }
    }

    @Test fun wipePhone() {
        val plates = cleaned()
        shoot("wipe", tablet = false) { wipe(plates) }
    }

    @Test fun wipeTablet() {
        val plates = cleaned()
        shoot("wipe", tablet = true) { wipe(plates) }
    }

    @Test fun lightingPhone() {
        val plates = cleaned(lit = true)
        shoot("lighting", tablet = false) { wipe(plates, lit = true) }
    }

    @Test fun lightingTablet() {
        val plates = cleaned(lit = true)
        shoot("lighting", tablet = true) { wipe(plates, lit = true) }
    }

    @Test fun listPhone() {
        val original = originalUri()
        val copy = copyUri()
        shoot("list", tablet = false, settle = 2000) { list(original, copy) }
    }

    @Test fun listTablet() {
        val original = originalUri()
        val copy = copyUri()
        shoot("list", tablet = true, settle = 2000) { list(original, copy) }
    }
}
