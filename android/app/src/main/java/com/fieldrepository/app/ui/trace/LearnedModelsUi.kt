package com.fieldrepository.app.ui.trace

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldrepository.app.BuildConfig
import com.fieldrepository.app.data.ApiClient
import com.fieldrepository.app.data.CleanPhotoCopy
import com.fieldrepository.app.data.CleanPhotoOutcome
import com.fieldrepository.app.data.cleanPhotoDerivation
import com.fieldrepository.app.data.IMAGE_MODELS
import com.fieldrepository.app.data.IMAGE_MODEL_NAFNET
import com.fieldrepository.app.data.IMAGE_MODEL_TEED
import com.fieldrepository.app.data.ImageModel
import com.fieldrepository.app.data.ImageModelInstallOutcome
import com.fieldrepository.app.data.ImageModelStore
import com.fieldrepository.app.data.LearnedStep
import com.fieldrepository.app.data.ModelArtifactApi
import com.fieldrepository.app.data.TokenStore
import com.fieldrepository.app.data.modelBytesLabel
import com.fieldrepository.app.data.imageModelRoot
import com.fieldrepository.app.data.learnedDenoiseStep
import com.fieldrepository.app.data.learnedDownloadLine
import com.fieldrepository.app.data.learnedEdgesShouldLoad
import com.fieldrepository.app.data.learnedOfferedIds
import com.fieldrepository.app.data.learnedProgress
import com.fieldrepository.app.data.learnedStep
import com.fieldrepository.app.data.learnedTileLine
import com.fieldrepository.app.data.measureDevice
import com.fieldrepository.app.data.modelArtifactHttpClient
import com.fieldrepository.app.ui.ActionRow
import com.fieldrepository.app.ui.AppToggle
import com.fieldrepository.app.ui.FieldLinearProgressIndicator
import com.fieldrepository.app.ui.Text
import com.fieldrepository.app.ui.field
import com.offlinetracer.imaging.LearnedSpec
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.models.DenoiseProbe
import com.offlinetracer.models.LearnedCleanPhoto
import com.offlinetracer.models.LearnedCleanPhotoResult
import com.offlinetracer.models.LearnedEdges
import com.offlinetracer.models.OrtRunner
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CleanPhotoOptions
import com.offlinetracer.pipeline.Spec
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

private const val LEARNED_PREFS = "learned-models"

private const val LEARNED_OFFERED_KEY = "offered"

@Immutable
internal data class TraceLearned(
    val step: LearnedStep,
    val bytes: Long,
    val received: Long = 0L,
    val failed: Boolean = false,
    val onTap: () -> Unit = {},
)

internal const val TRACE_EDGE_ENGINE_KEY: String = "edge.engine"

internal val TRACE_EDGE_ENGINE_CONTROL: TraceChoice? = TRACE_CHOICES.firstOrNull { it.key == TRACE_EDGE_ENGINE_KEY }

internal fun learnedEdgePatch(): Map<String, TraceValue> = mapOf(
    "edge.engine" to TraceValue.Choice(LearnedSpec.EDGE_OPTION),
    "edge.modelId" to TraceValue.Choice(LearnedSpec.EDGE_MODEL_ID),
)

internal fun learnedEdgeChipLabel(learned: TraceLearned): String =
    if (learned.step == LearnedStep.DOWNLOAD) {
        "$LEARNED_EDGE_CHOICE · ${modelBytesLabel(learned.bytes)}"
    } else {
        LEARNED_EDGE_CHOICE
    }

internal val LEARNED_EDGE_CHOICE: String =
    Spec.ENUM_OPTIONS["EdgeEngine"].orEmpty().firstOrNull { it.value == LearnedSpec.EDGE_OPTION }?.label ?: LearnedSpec.EDGE_LABEL

internal fun learnedDenoiseEstimate(probe: DenoiseProbe): String =
    "About ${ceil(probe.estimateMs / 1000.0).toLong().coerceAtLeast(1L)} s for this photo"

internal object LearnedModelHub {
    var offeredIds by mutableStateOf<Set<String>>(emptySet())
        private set

    var installedIds by mutableStateOf<Set<String>>(emptySet())
        private set

    var downloadingId by mutableStateOf<String?>(null)
        private set

    var receivedBytes by mutableLongStateOf(0L)
        private set

    var failedId by mutableStateOf<String?>(null)
        private set

    private val lock = Mutex()

    private var denoise: OrtRunner? = null

    private var http: OkHttpClient? = null

    private fun client(context: Context): OkHttpClient =
        http ?: modelArtifactHttpClient(TokenStore(context)).also { http = it }

    private fun store(context: Context): ImageModelStore = ImageModelStore(imageModelRoot(context))

    suspend fun refresh(context: Context) {
        val app = context.applicationContext
        lock.withLock {
            val listing = try {
                ApiClient.retrofit(TokenStore(app)).create(ModelArtifactApi::class.java).modelArtifacts()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                null
            }
            val prefs = app.getSharedPreferences(LEARNED_PREFS, Context.MODE_PRIVATE)
            val remembered = prefs.getStringSet(LEARNED_OFFERED_KEY, emptySet()).orEmpty()
            val measurement = withContext(Dispatchers.IO) { measureDevice(app) }
            val offered = learnedOfferedIds(listing, remembered, measurement, installedIds)
            if (listing != null) prefs.edit().putStringSet(LEARNED_OFFERED_KEY, offered).apply()
            val known = installedIds
            val installed = withContext(Dispatchers.IO) {
                IMAGE_MODELS
                    .filter { it.artifactId in offered }
                    .filter { it.artifactId in known || store(app).verifyInstalled(it) }
                    .map { it.artifactId }
                    .toSet()
            }
            offeredIds = offered
            installedIds = installed
            syncEdges(app)
            if (IMAGE_MODEL_NAFNET.artifactId !in installed) closeDenoise()
        }
    }

    private suspend fun syncEdges(app: Context) {
        val id = IMAGE_MODEL_TEED.artifactId
        if (!learnedEdgesShouldLoad(id in offeredIds, id in installedIds)) {
            LearnedEdges.unload()
            return
        }
        if (LearnedEdges.loaded) return
        val loaded = withContext(Dispatchers.IO) {
            runCatching { LearnedEdges.load(store(app).fileFor(IMAGE_MODEL_TEED).readBytes()) }.isSuccess
        }
        if (!loaded) installedIds = installedIds - id
    }

    suspend fun download(context: Context, model: ImageModel): Boolean {
        val app = context.applicationContext
        if (downloadingId != null || model.artifactId !in offeredIds) return false
        downloadingId = model.artifactId
        failedId = null
        receivedBytes = 0L
        val ok = try {
            withContext(Dispatchers.IO) {
                val modelStore = store(app)
                val already = modelStore.partialBytes(model)
                receivedBytes = already
                modelStore.install(client(app), BuildConfig.DEFAULT_API_BASE_URL, model) { moved ->
                    receivedBytes = (already + moved).coerceAtMost(model.file.bytes)
                } != ImageModelInstallOutcome.DIGEST_MISMATCH
            }
        } catch (cancelled: CancellationException) {
            downloadingId = null
            throw cancelled
        } catch (failure: Throwable) {
            false
        }
        downloadingId = null
        if (!ok) {
            failedId = model.artifactId
            return false
        }
        lock.withLock {
            installedIds = installedIds + model.artifactId
            syncEdges(app)
        }
        return model.artifactId in installedIds
    }

    suspend fun openDenoise(context: Context): OrtRunner? {
        val app = context.applicationContext
        return lock.withLock {
            val id = IMAGE_MODEL_NAFNET.artifactId
            denoise ?: if (id in offeredIds && id in installedIds) {
                withContext(Dispatchers.IO) {
                    runCatching { OrtRunner.nafnet(store(app).fileFor(IMAGE_MODEL_NAFNET).readBytes()) }.getOrNull()
                }.also { denoise = it }
            } else {
                null
            }
        }
    }

    suspend fun probeDenoise(context: Context, width: Int, height: Int): DenoiseProbe? {
        val runner = openDenoise(context) ?: return null
        return withContext(Dispatchers.Default) {
            runCatching { LearnedCleanPhoto.probe(width, height, runner) }.getOrNull()
        }
    }

    fun closeDenoise() {
        val opened = denoise
        denoise = null
        opened?.close()
    }
}

@Composable
internal fun rememberLearnedEdges(onReady: () -> Unit): TraceLearned? {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { LearnedModelHub.refresh(context) }
    val hub = LearnedModelHub
    val model = IMAGE_MODEL_TEED
    val downloading = hub.downloadingId == model.artifactId
    val step = learnedStep(
        offered = model.artifactId in hub.offeredIds,
        installed = model.artifactId in hub.installedIds,
        downloading = downloading,
    ) ?: return null
    return TraceLearned(
        step = step,
        bytes = model.file.bytes,
        received = if (downloading) hub.receivedBytes else 0L,
        failed = hub.failedId == model.artifactId,
        onTap = {
            when (step) {
                LearnedStep.READY -> onReady()
                LearnedStep.DOWNLOAD -> scope.launch { if (hub.download(context, model)) onReady() }
                LearnedStep.DOWNLOADING -> Unit
            }
        },
    )
}

@Composable
internal fun LearnedDownloadProgress(received: Long, total: Long) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FieldLinearProgressIndicator(
            progress = { learnedProgress(received, total) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Downloading · ${learnedDownloadLine(received, total)}",
            color = MaterialTheme.field.body,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun LearnedRetryLine() {
    Text(
        "The download stopped. Tap to try again.",
        color = MaterialTheme.field.warning,
        style = MaterialTheme.typography.bodySmall,
        lineHeight = 16.sp,
    )
}

@Composable
internal fun LearnedTileProgress(done: Int, total: Int) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FieldLinearProgressIndicator(
            progress = { if (total <= 0) 0f else (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "${LearnedSpec.DENOISE_LABEL} · ${learnedTileLine(done, total)}",
            color = MaterialTheme.field.body,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun LearnedDenoiseRow(
    learned: TraceLearned,
    probe: DenoiseProbe?,
    checked: Boolean,
    enabled: Boolean,
    onChecked: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (learned.step) {
            LearnedStep.READY -> AppToggle(
                label = LearnedSpec.DENOISE_LABEL,
                checked = checked,
                onCheckedChange = onChecked,
                enabled = enabled,
                description = probe?.let { learnedDenoiseEstimate(it) },
            )

            LearnedStep.DOWNLOAD -> {
                ActionRow {
                    OutlinedButton(
                        onClick = learned.onTap,
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            "${LearnedSpec.DENOISE_LABEL} · ${modelBytesLabel(learned.bytes)}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                if (learned.failed) LearnedRetryLine()
            }

            LearnedStep.DOWNLOADING -> {
                Text(
                    LearnedSpec.DENOISE_LABEL,
                    color = MaterialTheme.field.body,
                    style = MaterialTheme.typography.bodyMedium,
                )
                LearnedDownloadProgress(learned.received, learned.bytes)
            }
        }
    }
}

@Composable
internal fun LearnedDenoiseOption(
    width: Int,
    height: Int,
    checked: Boolean,
    enabled: Boolean,
    onChecked: (Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { LearnedModelHub.refresh(context) }
    val hub = LearnedModelHub
    val model = IMAGE_MODEL_NAFNET
    val offered = model.artifactId in hub.offeredIds
    val installed = model.artifactId in hub.installedIds
    val downloading = hub.downloadingId == model.artifactId
    val probe by produceState<DenoiseProbe?>(null, width, height, offered, installed) {
        value = if (offered && installed) hub.probeDenoise(context, width, height) else null
    }
    val step = learnedDenoiseStep(offered, installed, downloading, probe) ?: return
    LearnedDenoiseRow(
        learned = TraceLearned(
            step = step,
            bytes = model.file.bytes,
            received = if (downloading) hub.receivedBytes else 0L,
            failed = hub.failedId == model.artifactId,
            onTap = { scope.launch { hub.download(context, model) } },
        ),
        probe = probe,
        checked = checked,
        enabled = enabled,
        onChecked = onChecked,
    )
}

internal suspend fun learnedCleanOutcome(
    context: Context,
    image: RgbaImage,
    evenOutLighting: Boolean,
    cancel: CancellationToken,
    onTile: (Int, Int) -> Unit,
): CleanPhotoOutcome {
    val result = learnedCleanRun(context, image, evenOutLighting, cancel, onTile)
    return CleanPhotoOutcome(
        result.image,
        CleanPhotoCopy.learnedDerivation(cleanPhotoDerivation(result.report), result.learnedDenoise?.toJson()),
    )
}

internal suspend fun learnedCleanRun(
    context: Context,
    image: RgbaImage,
    evenOutLighting: Boolean,
    cancel: CancellationToken,
    onTile: (Int, Int) -> Unit,
): LearnedCleanPhotoResult {
    val runner = LearnedModelHub.openDenoise(context)
    return withContext(Dispatchers.Default) {
        LearnedCleanPhoto.run(image, runner, CleanPhotoOptions(evenLighting = evenOutLighting), cancel, onTile)
    }
}
