package com.fieldrepository.app.ui.trace

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import android.media.ExifInterface
import com.fieldrepository.app.data.CleanPhotoCopy
import com.fieldrepository.app.data.CleanPhotoEngine
import com.fieldrepository.app.data.MediaFileDto
import com.fieldrepository.app.data.Naming
import com.fieldrepository.app.data.FieldRepository
import com.fieldrepository.app.data.userMessage
import com.fieldrepository.app.ui.AppToggle
import com.fieldrepository.app.ui.FieldCircularProgressIndicator
import com.fieldrepository.app.ui.Text
import com.fieldrepository.app.ui.field
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CancelledException
import com.offlinetracer.pipeline.Resources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.FileOutputStream
import java.time.Instant

private const val CLEAN_PLATE_EDGE: Int = 1600

private const val CLEAN_WORKING_COPIES: Long = 5L

private const val CLEAN_DIR: String = "clean-photo"

class CleanPhotoRefusal(message: String) : RuntimeException(message)

private class CleanPlates(
    val before: ImageBitmap,
    val after: ImageBitmap,
    val width: Int,
    val height: Int,
    val derivation: JsonObject,
)

private sealed interface CleanState {
    data object Working : CleanState
    class Ready(val plates: CleanPlates) : CleanState
    class Failed(val message: String) : CleanState
}

@Composable
fun CleanPhotoDialog(
    original: MediaFileDto,
    readableUrl: String,
    engine: CleanPhotoEngine,
    repository: FieldRepository,
    onSaved: (MediaFileDto) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var evenOut by remember(original.id) { mutableStateOf(false) }
    var state by remember(original.id) { mutableStateOf<CleanState>(CleanState.Working) }
    var saving by remember(original.id) { mutableStateOf(false) }
    var saveError by remember(original.id) { mutableStateOf<String?>(null) }
    val cleanedFile = remember(original.id) { cleanTarget(context, original) }

    LaunchedEffect(original.id, evenOut) {
        state = CleanState.Working
        saveError = null
        state = try {
            val source = cleanFetch(context, repository, original, readableUrl)
            CleanState.Ready(cleanRun(source, engine, evenOut, cleanedFile))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (stopped: CancelledException) {
            throw CancellationException(stopped.message)
        } catch (refusal: CleanPhotoRefusal) {
            CleanState.Failed(refusal.message ?: CleanPhotoCopy.CLEAN_FAILED)
        } catch (memory: OutOfMemoryError) {
            CleanState.Failed(CleanPhotoCopy.NO_MEMORY)
        } catch (failure: Exception) {
            CleanState.Failed(failure.userMessage(CleanPhotoCopy.CLEAN_FAILED))
        }
    }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .padding(16.dp)
                .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.large)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                CleanPhotoCopy.ACTION,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            when (val now = state) {
                CleanState.Working -> Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FieldCircularProgressIndicator()
                        Text(CleanPhotoCopy.WORKING, color = MaterialTheme.field.muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                is CleanState.Ready -> TraceCompare(
                    photograph = now.plates.before,
                    trace = now.plates.after,
                    tracedWidth = now.plates.width,
                    tracedHeight = now.plates.height,
                    enabled = !saving,
                    labels = TraceCompareLabels.CLEAN_PHOTO,
                )
                is CleanState.Failed -> TracePanelNote(warning = true, text = now.message)
            }
            if (engine.supportsFlatten) {
                AppToggle(
                    label = CleanPhotoCopy.EVEN_OUT_LIGHTING,
                    checked = evenOut,
                    onCheckedChange = { evenOut = it },
                    enabled = !saving && state !is CleanState.Working,
                )
            }
            Text(CleanPhotoCopy.NOTE, color = MaterialTheme.field.muted, style = MaterialTheme.typography.bodySmall)
            saveError?.let { TracePanelNote(warning = true, text = it) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !saving,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(CleanPhotoCopy.CANCEL) }
                Button(
                    onClick = {
                        val ready = state as? CleanState.Ready ?: return@Button
                        saving = true
                        saveError = null
                        scope.launch {
                            runCatching {
                                cleanUpload(context, repository, original, cleanedFile, ready.plates.derivation)
                            }.onSuccess { copy ->
                                saving = false
                                onSaved(copy)
                            }.onFailure { failure ->
                                if (failure is CancellationException) throw failure
                                saving = false
                                saveError = failure.userMessage(CleanPhotoCopy.SAVE_FAILED)
                            }
                        }
                    },
                    enabled = !saving && state is CleanState.Ready,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(if (saving) CleanPhotoCopy.SAVING else CleanPhotoCopy.SAVE) }
            }
        }
    }
}

private fun cleanDir(context: Context): File = File(context.cacheDir, CLEAN_DIR).apply { mkdirs() }

private fun cleanTarget(context: Context, original: MediaFileDto): File =
    File(cleanDir(context), CleanPhotoCopy.fileName(original, Instant.now()))

private suspend fun cleanFetch(
    context: Context,
    repository: FieldRepository,
    original: MediaFileDto,
    url: String,
): File = withContext(Dispatchers.IO) {
    val target = File(cleanDir(context), "${original.id}.source")
    if (target.isFile && target.length() > 0L) return@withContext target
    val part = File(target.path + ".part")
    repository.fetchMediaInto(url, part)
    if (part.length() <= 0L || !part.renameTo(target)) {
        part.delete()
        throw CleanPhotoRefusal(CleanPhotoCopy.LOAD_FAILED)
    }
    target
}

private suspend fun cleanRun(
    source: File,
    engine: CleanPhotoEngine,
    evenOut: Boolean,
    output: File,
): CleanPlates = withContext(Dispatchers.Default) {
    val upright = cleanDecode(source)
    val width = upright.width
    val height = upright.height
    val (plateWidth, plateHeight) = traceWorkingSize(width, height, CLEAN_PLATE_EDGE)
    val pixels = IntArray(width * height)
    upright.getPixels(pixels, 0, width, 0, 0, width, height)
    val before = cleanPlate(upright, plateWidth, plateHeight)
    upright.recycle()
    val cancel = CancellationToken()
    val watch = currentCoroutineContext()[Job]?.invokeOnCompletion { cancel.cancel() }
    val outcome = try {
        engine.clean(RgbaImage(width, height, pixels), evenOut, cancel)
    } finally {
        watch?.dispose()
    }
    val cleaned = Bitmap.createBitmap(outcome.image.pixels, outcome.image.width, outcome.image.height, Bitmap.Config.ARGB_8888)
    try {
        FileOutputStream(output).use { sink ->
            if (!cleaned.compress(Bitmap.CompressFormat.JPEG, engine.jpegQuality, sink)) {
                throw CleanPhotoRefusal(CleanPhotoCopy.CLEAN_FAILED)
            }
        }
        CleanPlates(
            before = before.asImageBitmap(),
            after = cleanPlate(cleaned, plateWidth, plateHeight).asImageBitmap(),
            width = outcome.image.width,
            height = outcome.image.height,
            derivation = outcome.derivation,
        )
    } finally {
        cleaned.recycle()
    }
}

private fun cleanPlate(source: Bitmap, width: Int, height: Int): Bitmap =
    if (source.width == width && source.height == height) {
        source.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        Bitmap.createScaledBitmap(source, width, height, true)
    }

private fun cleanDecode(source: File): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width < 1 || height < 1) throw CleanPhotoRefusal(CleanPhotoCopy.LOAD_FAILED)
    if (Resources.decodeRefusal(width, height) != null) throw CleanPhotoRefusal(CleanPhotoCopy.TOO_LARGE)
    val runtime = Runtime.getRuntime()
    val spare = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    if (width.toLong() * height.toLong() * 4L * CLEAN_WORKING_COPIES > spare) {
        throw CleanPhotoRefusal(CleanPhotoCopy.NO_MEMORY)
    }
    val decoded = BitmapFactory.decodeFile(
        source.path,
        BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
    ) ?: throw CleanPhotoRefusal(CleanPhotoCopy.LOAD_FAILED)
    val orientation = runCatching {
        ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val turn = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> turn.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> turn.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> turn.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { turn.setRotate(90f); turn.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> turn.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { turn.setRotate(-90f); turn.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> turn.setRotate(-90f)
        else -> return decoded
    }
    val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, turn, true)
    if (upright !== decoded) decoded.recycle()
    return upright
}

private suspend fun cleanUpload(
    context: Context,
    repository: FieldRepository,
    original: MediaFileDto,
    cleaned: File,
    derivation: JsonObject,
): MediaFileDto {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", cleaned)
    val copy = repository.uploadMedia(
        context = context,
        uri = uri,
        linkedRecordType = original.linkedRecordType,
        linkedRecordId = original.linkedRecordId,
        caption = null,
        location = null,
        processingRequests = emptyList(),
        overrideBaseName = Naming.splitExtension(cleaned.name).first,
        derivedFromId = original.id,
        derivation = derivation,
    )
    withContext(Dispatchers.IO) {
        cleaned.delete()
        File(cleanDir(context), "${original.id}.source").delete()
    }
    return copy
}
