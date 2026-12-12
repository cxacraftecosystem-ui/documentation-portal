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
import coil3.SingletonImageLoader
import android.media.ExifInterface
import com.fieldrepository.app.data.CleanPhotoCopy
import com.fieldrepository.app.data.CleanPhotoEngine
import com.fieldrepository.app.data.CleanPhotoOutcome
import com.fieldrepository.app.data.MediaFileDto
import com.fieldrepository.app.data.Naming
import com.fieldrepository.app.data.FieldRepository
import com.fieldrepository.app.data.OfflineMediaSpec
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
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.FileOutputStream
import java.time.Instant

private const val CLEAN_PLATE_EDGE: Int = 1600

private const val CLEAN_WORKING_COPIES: Long = 5L

private const val CLEAN_DIR: String = "clean-photo"

class CleanPhotoRefusal(message: String) : RuntimeException(message)

internal class CleanPlates(
    val before: ImageBitmap,
    val after: ImageBitmap,
    val width: Int,
    val height: Int,
    val derivation: JsonObject,
)

internal sealed interface CleanState {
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
    onQueued: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var evenOut by remember(original.id) { mutableStateOf(false) }
    var learned by remember(original.id) { mutableStateOf(false) }
    var photoSize by remember(original.id) { mutableStateOf<Pair<Int, Int>?>(null) }
    var tiles by remember(original.id) { mutableStateOf<Pair<Int, Int>?>(null) }
    val learnedMounted = CleanPhotoCopy.offersLearnedDenoise()
    var state by remember(original.id) { mutableStateOf<CleanState>(CleanState.Working) }
    var saving by remember(original.id) { mutableStateOf(false) }
    var saveError by remember(original.id) { mutableStateOf<String?>(null) }
    val cleanedFile = remember(original.id) { cleanTarget(context, original) }

    LaunchedEffect(original.id, evenOut, learned) {
        state = CleanState.Working
        saveError = null
        tiles = null
        val runLearned = learnedMounted && learned
        state = try {
            val source = cleanFetch(context, repository, original, readableUrl)
            val plates = cleanRun(
                source,
                engine,
                evenOut,
                cleanedFile,
                learnedRun = if (runLearned) {
                    { image, cancel ->
                        learnedCleanOutcome(context, image, evenOut && engine.supportsFlatten, cancel) { done, total ->
                            tiles = done to total
                        }
                    }
                } else {
                    null
                },
            )
            photoSize = plates.width to plates.height
            CleanState.Ready(plates)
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
        CleanPhotoPanel(
            state = state,
            showEvenOut = engine.supportsFlatten,
            evenOut = evenOut,
            saving = saving,
            saveError = saveError,
            onEvenOut = { evenOut = it },
            learnedDenoise = if (learnedMounted) {
                {
                    photoSize?.let { (width, height) ->
                        LearnedDenoiseOption(
                            width = width,
                            height = height,
                            checked = learned,
                            enabled = !saving && state !is CleanState.Working,
                            onChecked = { learned = it },
                        )
                    }
                    val progress = tiles
                    if (learned && state is CleanState.Working && progress != null) {
                        LearnedTileProgress(progress.first, progress.second)
                    }
                }
            } else {
                null
            },
            onCancel = onDismiss,
            onSave = {
                val ready = state as? CleanState.Ready
                if (ready != null) {
                    saving = true
                    saveError = null
                    scope.launch {
                        runCatching {
                            cleanSave(context, repository, original, cleanedFile, ready.plates.derivation)
                        }.onSuccess { saved ->
                            saving = false
                            when (saved) {
                                is CleanSaved.Uploaded -> onSaved(saved.copy)
                                CleanSaved.Queued -> onQueued()
                            }
                        }.onFailure { failure ->
                            if (failure is CancellationException) throw failure
                            saving = false
                            saveError = failure.userMessage(CleanPhotoCopy.SAVE_FAILED)
                        }
                    }
                }
            },
        )
    }
}

@Composable
internal fun CleanPhotoPanel(
    state: CleanState,
    showEvenOut: Boolean,
    evenOut: Boolean,
    saving: Boolean,
    saveError: String?,
    onEvenOut: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    learnedDenoise: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .padding(16.dp)
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.large)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            CleanPhotoCopy.ACTION,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state) {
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
                    photograph = state.plates.before,
                    trace = state.plates.after,
                    tracedWidth = state.plates.width,
                    tracedHeight = state.plates.height,
                    enabled = !saving,
                    labels = TraceCompareLabels.CLEAN_PHOTO,
                )
                is CleanState.Failed -> TracePanelNote(warning = true, text = state.message)
            }
            if (showEvenOut) {
                AppToggle(
                    label = CleanPhotoCopy.EVEN_OUT_LIGHTING,
                    checked = evenOut,
                    onCheckedChange = onEvenOut,
                    enabled = !saving && state !is CleanState.Working,
                )
            }
            learnedDenoise?.invoke()
            Text(CleanPhotoCopy.NOTE, color = MaterialTheme.field.muted, style = MaterialTheme.typography.bodySmall)
            saveError?.let { TracePanelNote(warning = true, text = it) }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                enabled = !saving,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(CleanPhotoCopy.CANCEL) }
            Button(
                onClick = onSave,
                enabled = !saving && state is CleanState.Ready,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(if (saving) CleanPhotoCopy.SAVING else CleanPhotoCopy.SAVE) }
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
    val kept = !repository.isOnline(context) && cleanFromImageCache(context, url, part)
    if (!kept) {
        try {
            repository.fetchMediaInto(url, part)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!cleanFromImageCache(context, url, part)) throw failure
        }
    }
    if (part.length() <= 0L || !part.renameTo(target)) {
        part.delete()
        throw CleanPhotoRefusal(CleanPhotoCopy.LOAD_FAILED)
    }
    target
}

private fun cleanFromImageCache(context: Context, url: String, part: File): Boolean = runCatching {
    val cache = SingletonImageLoader.get(context).diskCache ?: return@runCatching false
    cache.openSnapshot(url)?.use { snapshot ->
        cache.fileSystem.copy(snapshot.data, part.toOkioPath())
        part.length() > 0L
    } ?: false
}.getOrDefault(false)

private suspend fun cleanRun(
    source: File,
    engine: CleanPhotoEngine,
    evenOut: Boolean,
    output: File,
    learnedRun: (suspend (RgbaImage, CancellationToken) -> CleanPhotoOutcome)? = null,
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
        val image = RgbaImage(width, height, pixels)
        learnedRun?.invoke(image, cancel) ?: engine.clean(image, evenOut, cancel)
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

private sealed interface CleanSaved {
    class Uploaded(val copy: MediaFileDto) : CleanSaved
    data object Queued : CleanSaved
}

private suspend fun cleanSave(
    context: Context,
    repository: FieldRepository,
    original: MediaFileDto,
    cleaned: File,
    derivation: JsonObject,
): CleanSaved {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", cleaned)
    val baseName = Naming.splitExtension(cleaned.name).first
    if (!repository.isOnline(context)) return cleanQueue(context, repository, original, cleaned, uri, baseName, derivation)
    val copy = try {
        repository.uploadMedia(
            context = context,
            uri = uri,
            linkedRecordType = original.linkedRecordType,
            linkedRecordId = original.linkedRecordId,
            caption = null,
            location = null,
            processingRequests = emptyList(),
            overrideBaseName = baseName,
            derivedFromId = original.id,
            derivation = derivation,
        )
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        if (!CleanPhotoCopy.keepsOffline(failure, repository.isOnline(context))) throw failure
        return cleanQueue(context, repository, original, cleaned, uri, baseName, derivation)
    }
    cleanForget(context, original, cleaned)
    return CleanSaved.Uploaded(copy)
}

private suspend fun cleanQueue(
    context: Context,
    repository: FieldRepository,
    original: MediaFileDto,
    cleaned: File,
    uri: android.net.Uri,
    baseName: String,
    derivation: JsonObject,
): CleanSaved {
    val (recordType, recordId) = CleanPhotoCopy.queueTarget(original)
    repository.queueAttachments(
        context = context,
        recordType = recordType,
        recordId = recordId,
        label = CleanPhotoCopy.queueLabel(original),
        items = listOf(
            OfflineMediaSpec(
                uri = uri,
                overrideBaseName = baseName,
                processing = emptyList(),
                linkedType = recordType,
                derivedFromId = original.id,
                derivation = derivation,
            ),
        ),
    )
    cleanForget(context, original, cleaned)
    return CleanSaved.Queued
}

private suspend fun cleanForget(context: Context, original: MediaFileDto, cleaned: File) = withContext(Dispatchers.IO) {
    cleaned.delete()
    File(cleanDir(context), "${original.id}.source").delete()
}
