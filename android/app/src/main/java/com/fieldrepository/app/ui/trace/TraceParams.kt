package com.fieldrepository.app.ui.trace

import androidx.compose.runtime.Immutable
import com.offlinetracer.pipeline.Spec
import com.offlinetracer.pipeline.SpecField
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

val TRACE_GROUPS: List<String> = Spec.UI_GROUPS

enum class TraceTier {
    PRIMARY,

    ADVANCED,

    EXPORT,
}

enum class TraceScale {
    LINEAR,

    SQUARE,

    LOG,
}

@Immutable
sealed class TraceControl {
    abstract val key: String
    abstract val label: String
    abstract val hint: String
    abstract val group: String
    abstract val tier: TraceTier

    open val handsetNote: String? = null
}

@Immutable
class TraceSlider(
    override val key: String,
    override val label: String,
    override val hint: String,
    override val group: String,
    override val tier: TraceTier,
    val min: Double,
    val max: Double,
    val step: Double,
    val scale: TraceScale = TraceScale.LINEAR,
    val integral: Boolean = false,
    override val handsetNote: String? = null,
) : TraceControl()

@Immutable
class TraceToggle(
    override val key: String,
    override val label: String,
    override val hint: String,
    override val group: String,
    override val tier: TraceTier,
    override val handsetNote: String? = null,
    val read: (TraceValues) -> Boolean? = { it.flag(key) },
    val patch: (Boolean) -> Map<String, TraceValue> = { mapOf(key to TraceValue.Flag(it)) },
) : TraceControl()

@Immutable
data class TraceChoiceOption(val value: String, val label: String)

@Immutable
class TraceChoice(
    override val key: String,
    override val label: String,
    override val hint: String,
    override val group: String,
    override val tier: TraceTier,
    val options: List<TraceChoiceOption>,
    override val handsetNote: String? = null,
) : TraceControl()

@Immutable
data class TraceNumberOption(val value: Double, val label: String, val note: String)

@Immutable
class TraceNumberChoice(
    override val key: String,
    override val label: String,
    override val hint: String,
    override val group: String,
    override val tier: TraceTier,
    val options: List<TraceNumberOption>,
    override val handsetNote: String? = null,
) : TraceControl()

fun TraceSlider.read(values: TraceValues): Double? = values.number(key)

fun TraceSlider.patch(value: Double): Map<String, TraceValue> {
    val snapped = snap(value)
    val out = if (integral) snapped.roundToLong().toDouble() else snapped
    return mapOf(key to TraceValue.Num(out))
}

fun TraceChoice.read(values: TraceValues): String? = values.choice(key)

fun TraceChoice.patch(value: String): Map<String, TraceValue> =
    mapOf(key to TraceValue.Choice(value))

fun TraceNumberChoice.read(values: TraceValues): Double? = values.number(key)

fun TraceNumberChoice.patch(value: Double): Map<String, TraceValue> =
    mapOf(key to TraceValue.Num(value.roundToLong().toDouble()))

fun TraceSlider.fractionOf(value: Double): Float {
    if (max <= min) return 0f
    val v = value.coerceIn(min, max)
    val t = when (scale) {
        TraceScale.LINEAR -> (v - min) / (max - min)
        TraceScale.SQUARE -> sqrt((v - min) / (max - min))
        TraceScale.LOG -> if (min <= 0.0) 0.0 else ln(v / min) / ln(max / min)
    }
    return t.coerceIn(0.0, 1.0).toFloat()
}

fun TraceSlider.valueAt(fraction: Float): Double {
    val t = fraction.toDouble().coerceIn(0.0, 1.0)
    val raw = when (scale) {
        TraceScale.LINEAR -> min + (max - min) * t
        TraceScale.SQUARE -> min + (max - min) * t * t
        TraceScale.LOG -> if (min <= 0.0) min else min * (max / min).pow(t)
    }
    return snap(raw)
}

fun TraceSlider.snap(value: Double): Double {
    if (step <= 0.0) return value.coerceIn(min, max)
    val steps = ((value - min) / step).roundToLong()
    val snapped = min + steps * step
    val factor = 10.0.pow(traceDecimals(step))
    return (kotlin.math.round(snapped * factor) / factor).coerceIn(min, max)
}

fun traceDecimals(step: Double): Int = when {
    step >= 1.0 -> 0
    step >= 0.1 -> 1
    else -> 2
}

fun traceFormatValue(value: Double, step: Double): String {
    if (!value.isFinite()) return "0"
    if (step >= 1.0) return value.roundToInt().toString()
    val decimals = traceDecimals(step)
    return String.format(java.util.Locale.ROOT, "%.${decimals}f", value)
}

const val TRACE_OPAQUE_WHITE: Double = 4294967295.0

val TRACE_RESOLUTION: List<TraceNumberOption> = listOf(
    TraceNumberOption(
        value = 1024.0,
        label = "Fast",
        note = "1024 px. Fast; fine for bold drawings.",
    ),
    TraceNumberOption(
        value = 2048.0,
        label = "Standard",
        note = "2048 px. The default.",
    ),
    TraceNumberOption(
        value = 4096.0,
        label = "Detailed",
        note = "4096 px. For faint pencil and fine hatching. Slow.",
    ),
)

private val TRACE_HANDSET_NOTES: Map<String, String> = mapOf(
    "cleanup.minBlobArea" to "Raise to drop table texture.",
    "preprocess.perspectiveCorrect" to "Disables the comparison view. Leave off for square-on photos.",
    "output.background" to "Affects the file only.",
    "edge.engine" to "Flow is the default but about six times slower on a phone.",
    "matte.mode" to "Off by default — a wrong matte can delete artwork.",
)

private const val TRACE_RESOLUTION_KEY = "preprocess.workingLongEdge"

private val TRACE_SURFACED: List<SpecField> = Spec.FIELDS.filter { it.control != "none" }

private fun traceTierOf(field: SpecField): TraceTier = when (field.tier) {
    "primary" -> TraceTier.PRIMARY
    "export" -> TraceTier.EXPORT
    else -> TraceTier.ADVANCED
}

private fun traceScaleOf(field: SpecField): TraceScale = when (field.scale) {
    "SQUARE" -> TraceScale.SQUARE
    "LOG" -> TraceScale.LOG
    else -> TraceScale.LINEAR
}

val TRACE_SLIDERS: List<TraceSlider> = TRACE_SURFACED
    .filter { it.control == "slider" && it.key != TRACE_RESOLUTION_KEY }
    .map { field ->
        TraceSlider(
            key = field.key,
            label = field.label.orEmpty(),
            hint = field.help.orEmpty(),
            group = field.uiGroup.orEmpty(),
            tier = traceTierOf(field),
            min = field.uiMin ?: 0.0,
            max = field.uiMax ?: 0.0,
            step = field.step ?: 1.0,
            scale = traceScaleOf(field),
            integral = field.type == "int",
            handsetNote = TRACE_HANDSET_NOTES[field.key],
        )
    }

val TRACE_TOGGLES: List<TraceToggle> = TRACE_SURFACED
    .filter { it.control == "toggle" }
    .map { field ->
        if (field.type != "argbOrNull") {
            TraceToggle(
                key = field.key,
                label = field.label.orEmpty(),
                hint = field.help.orEmpty(),
                group = field.uiGroup.orEmpty(),
                tier = traceTierOf(field),
                handsetNote = TRACE_HANDSET_NOTES[field.key],
            )
        } else {
            TraceToggle(
                key = field.key,
                label = field.label.orEmpty(),
                hint = field.help.orEmpty(),
                group = field.uiGroup.orEmpty(),
                tier = traceTierOf(field),
                handsetNote = TRACE_HANDSET_NOTES[field.key],
                read = { it.present(field.key) },
                patch = { on ->
                    mapOf(
                        field.key to
                            if (on) TraceValue.Num(field.whenOn ?: TRACE_OPAQUE_WHITE) else TraceValue.Absent,
                    )
                },
            )
        }
    }

val TRACE_CHOICES: List<TraceChoice> = TRACE_SURFACED
    .filter { it.control == "choice" }
    .map { field ->
        TraceChoice(
            key = field.key,
            label = field.label.orEmpty(),
            hint = field.help.orEmpty(),
            group = field.uiGroup.orEmpty(),
            tier = traceTierOf(field),
            options = Spec.ENUM_OPTIONS[field.enumName].orEmpty()
                .filter { it.selectable }
                .map { TraceChoiceOption(it.value, it.label) },
            handsetNote = TRACE_HANDSET_NOTES[field.key],
        )
    }

val TRACE_NUMBER_CHOICES: List<TraceNumberChoice> = TRACE_SURFACED
    .filter { it.key == TRACE_RESOLUTION_KEY }
    .map { field ->
        TraceNumberChoice(
            key = field.key,
            label = field.label.orEmpty(),
            hint = field.help.orEmpty(),
            group = field.uiGroup.orEmpty(),
            tier = traceTierOf(field),
            options = TRACE_RESOLUTION.filter {
                it.value >= (field.uiMin ?: 0.0) && it.value <= (field.uiMax ?: 0.0)
            },
            handsetNote = TRACE_HANDSET_NOTES[field.key],
        )
    }

val TRACE_CONTROLS: List<TraceControl> = TRACE_GROUPS.flatMap { group ->
    val inGroup: (TraceControl) -> Boolean = { it.group == group }
    TRACE_NUMBER_CHOICES.filter(inGroup) +
        TRACE_CHOICES.filter(inGroup) +
        TRACE_SLIDERS.filter(inGroup) +
        TRACE_TOGGLES.filter(inGroup)
}

val TRACE_PARAM_COUNT: Int = TRACE_CONTROLS.size

val TRACE_ADVANCED_COUNT: Int = TRACE_CONTROLS.count { it.tier == TraceTier.ADVANCED }

val TRACE_PRIMARY_KEYS: List<String> =
    TRACE_CONTROLS.filter { it.tier == TraceTier.PRIMARY }.map { it.key }

const val TRACE_DISCLOSURE_ACTION: String = "Show more options"

private fun traceSettings(count: Int): String = if (count == 1) "1 setting" else "$count settings"

fun traceAdvancedGroups(values: TraceValues): List<Pair<String, List<TraceControl>>> =
    TRACE_GROUPS.mapNotNull { group ->
        val rows = TRACE_CONTROLS.filter {
            it.group == group && it.tier == TraceTier.ADVANCED && it.key in values.keys
        }
        if (rows.isEmpty()) null else group to rows
    }

fun traceAdvancedRevealed(values: TraceValues): Int =
    traceAdvancedGroups(values).sumOf { it.second.size }

fun traceDisclosureLabel(open: Boolean, revealed: Int, changedHidden: Int): String = if (open) {
    "Hide the other ${traceSettings(revealed)}"
} else {
    TRACE_DISCLOSURE_ACTION + " · ${traceSettings(revealed)}" +
        (if (changedHidden > 0) " · $changedHidden changed" else "")
}

fun traceDisclosureClickLabel(open: Boolean, revealed: Int): String = if (open) {
    "hide the other ${traceSettings(revealed)}"
} else {
    "show the other ${traceSettings(revealed)}"
}

fun traceDisclosureState(open: Boolean): String = if (open) "Expanded" else "Collapsed"

fun traceDisclosureBlurb(revealed: Int): String =
    "The other ${traceSettings(revealed)}. All optional."

fun traceHiddenChangedSentence(labels: List<String>): String? = when {
    labels.isEmpty() -> null
    labels.size == 1 -> "A hidden setting changed: ${labels.first()}."
    else ->
        "${labels.size} hidden settings changed: ${labels.joinToString(", ")}."
}

fun traceChangedBehindDisclosure(before: TraceValues, after: TraceValues): List<String> =
    traceChangedHiddenLabels(
        before = before,
        after = after,
        visible = setOf(TraceTier.PRIMARY, TraceTier.EXPORT),
    )

private val TRACE_COLOUR_UNUSED = setOf(
    "output.strokeWidth",
    "output.modulateWidth",
    "output.widthScale",
    "output.minPathLength",
    "output.fillClosed",
)

fun traceColourInactiveReason(key: String, values: TraceValues): String? {
    val mode = values.choice("output.vectorMode")
    val colour = mode == "COLOUR_REGIONS"
    if (key == "output.colourCount") return if (mode == null || colour) null else "Only colour regions use this."
    if (!colour) return null
    return if (key.startsWith("edge.") || key.startsWith("cleanup.") || key in TRACE_COLOUR_UNUSED) {
        "Not used by colour regions."
    } else {
        null
    }
}

fun traceInactiveReason(control: TraceControl, values: TraceValues): String? {
    val colourReason = traceColourInactiveReason(control.key, values)
    if (colourReason != null || control.key == "output.colourCount") return colourReason
    val engine = values.choice("edge.engine")
    val outline = values.choice("output.vectorMode") == "OUTLINE"
    return when (control.key) {
        "edge.blurSigma", "edge.cannyLow", "edge.cannyHigh" ->
            if (engine != null && engine != "CANNY") "Only the Canny engine reads this." else null
        "edge.flow.sigmaM", "edge.flow.tensorSigma", "edge.flow.etfIterations", "edge.flow.etfRadius",
        "edge.flow.sigmaC", "edge.flow.tau", "edge.flow.fdogIterations",
        ->
            if (engine != null && engine != "FDOG") "Only the Flow engine reads this." else null
        "edge.xdogPhi", "edge.xdogEpsilon", "edge.dogSigma", "edge.dogK", "edge.dogTau" ->
            if (engine != null && engine != "XDOG" && engine != "FDOG") {
                "Only the XDoG and Flow engines read this."
            } else {
                null
            }
        "edge.adaptiveRadius", "edge.adaptiveC", "edge.useSauvola" ->
            if (engine != null && engine != "ADAPTIVE") "Only the Adaptive threshold engine reads this." else null
        "edge.logSigma", "edge.logSlope" ->
            if (engine != null && engine != "LOG") "Only the Laplacian engine reads this." else null
        "preprocess.medianRadius" ->
            values.choice("preprocess.denoise")
                ?.takeIf { it != "MEDIAN" }
                ?.let { "Only the Median noise filter reads this." }
        "matte.tolerance" ->
            values.choice("matte.mode")
                ?.takeIf { it != "BORDER_FLOOD" }
                ?.let { "Only the border-flood matte reads this." }
        "matte.threshold" ->
            values.choice("matte.mode")
                ?.takeIf { it != "SALIENCY" }
                ?.let { "Only the salient-subject matte reads this." }
        "matte.feather" ->
            if (values.choice("matte.mode") == "NONE") "The background matte is None." else null
        "output.widthScale" -> when {
            outline -> "Outline mode traces the edge of a region, so there is no centre line to vary."
            values.flag("output.modulateWidth") == false -> "“Pen pressure (variable width)” is off."
            else -> null
        }
        "output.modulateWidth" ->
            if (outline) "Outline mode traces the edge of a region, so there is no centre line to vary." else null
        "cleanup.skeletonize" ->
            if (outline) "Outline mode traces the edge of a region, so nothing is thinned." else null
        "cleanup.pruneSpurs" -> when {
            values.flag("cleanup.skeletonize") == false ->
                "“Reduce ink to centrelines” is off, so there is no skeleton to prune."
            outline -> "Outline mode traces the edge of a region, so nothing is thinned."
            else -> null
        }
        "cleanup.maxGap" ->
            if (values.flag("cleanup.bridgeGaps") == false) "“Bridge stroke ends” is off." else null
        "preprocess.claheClip" ->
            if (values.flag("preprocess.claheEnabled") == false) {
                "“Equalise local contrast” is off."
            } else {
                null
            }
        "preprocess.unsharpSigma" ->
            values.number("preprocess.unsharpAmount")
                ?.takeIf { it <= 0.0 }
                ?.let { "“Sharpen amount” is 0." }
        "preprocess.denoiseStrength" ->
            if (values.choice("preprocess.denoise") == "NONE") "Noise removal is set to None." else null
        else -> null
    }
}

private fun TraceControl.compareValue(values: TraceValues): Any? = when (this) {
    is TraceSlider -> read(values)
    is TraceToggle -> read(values)
    is TraceChoice -> read(values)
    is TraceNumberChoice -> read(values)
}

fun traceChangedLabels(before: TraceValues, after: TraceValues): List<String> =
    TRACE_CONTROLS.filter { it.compareValue(before) != it.compareValue(after) }.map { it.label }

fun traceChangedHiddenLabels(
    before: TraceValues,
    after: TraceValues,
    visible: Set<TraceTier>,
): List<String> = TRACE_CONTROLS
    .filter { it.tier !in visible && it.compareValue(before) != it.compareValue(after) }
    .map { it.label }

fun traceOverwriteNotice(
    source: String,
    before: TraceValues,
    after: TraceValues,
): String? {
    val overwritten = traceChangedLabels(before, after)
    if (overwritten.isEmpty()) return null
    val list = overwritten.joinToString(", ")
    return if (overwritten.size == 1) {
        "$source changed one setting: $list."
    } else {
        "$source changed ${overwritten.size} settings: $list."
    }
}

const val TRACE_DEFAULT_SUBJECT_ID: String = "sketch"

val TRACE_SUBJECT_FOR_CATEGORY: Map<String, String> = mapOf(
    "JEWELLERY" to "jewellery",
    "SAREE" to "textile",
    "DUPATTA_STOLE" to "textile",
    "YARDAGE" to "textile",
    "FLOOR_COVERING" to "textile",
    "TABLE_LINEN" to "textile",
    "DECORATIVE" to "wood-carving",
)

fun traceSubjectFor(category: String?): String =
    TRACE_SUBJECT_FOR_CATEGORY[category?.trim().orEmpty()] ?: TRACE_DEFAULT_SUBJECT_ID
