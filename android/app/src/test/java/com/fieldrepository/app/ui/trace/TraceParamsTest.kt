package com.fieldrepository.app.ui.trace

import com.offlinetracer.pipeline.Subjects
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.floor

class TraceParamsTest {

    private val spec: JsonObject by lazy {
        val file = File("../../trace-engine/spec.json")
        assertTrue(
            "expected the shared spec at ${file.absolutePath}. If the tree moved, fix the path rather " +
                "than delete the assertion.",
            file.exists(),
        )
        Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
    }

    private val specFields: List<JsonObject> by lazy {
        spec.getValue("fields").jsonArray.map { it.jsonObject }
    }

    private val surfaced: List<JsonObject> by lazy {
        specFields.filter { it.text("control") != "none" }
    }

    private fun specEntry(key: String): JsonObject = surfaced.first { it.text("key") == key }

    private fun JsonObject.text(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.number(name: String): Double? = this[name]?.jsonPrimitive?.doubleOrNull

    private fun everyLeaf(): Map<String, TraceValue> = TRACE_CONTROLS.associate { control ->
        control.key to when (control) {
            is TraceSlider -> TraceValue.Num(control.min)
            is TraceToggle -> TraceValue.Flag(false)
            is TraceChoice -> TraceValue.Choice(control.options.first().value)
            is TraceNumberChoice -> TraceValue.Num(control.options.first().value)
        }
    }

    private fun valuesOf(leaves: Map<String, TraceValue> = everyLeaf()): TraceValues =
        TraceValues(leaves, "{}")

    @Test
    fun theFourKindsAccountForEveryControl() {
        assertEquals(
            TRACE_SLIDERS.size + TRACE_TOGGLES.size + TRACE_CHOICES.size + TRACE_NUMBER_CHOICES.size,
            TRACE_CONTROLS.size,
        )
        assertEquals(TRACE_CONTROLS.size, TRACE_PARAM_COUNT)
    }

    @Test
    fun theHandsetDrawsEverySettingTheSpecSurfacesAndNothingElse() {
        val keys = TRACE_CONTROLS.map { it.key }
        assertEquals("A control appears under two rows", keys.size, keys.toSet().size)
        assertEquals(
            "Every setting the spec surfaces is on the phone, and nothing else is",
            surfaced.map { it.text("key")!! }.toSet(),
            keys.toSet(),
        )
        assertEquals(surfaced.size, TRACE_PARAM_COUNT)
        assertEquals(1, TRACE_NUMBER_CHOICES.size)
        specFields
            .filter { it.text("control") == "none" }
            .forEach { assertTrue(it.text("hiddenReason").orEmpty().length > 20) }
    }

    @Test
    fun everyLabelHintAndGroupIsTheSpecsOwn() {
        TRACE_CONTROLS.forEach { control ->
            val entry = specEntry(control.key)
            assertEquals("the label for ${control.key} has drifted", entry.text("label"), control.label)
            assertEquals("the hint for ${control.key} has drifted", entry.text("help"), control.hint)
            assertEquals("the group for ${control.key} has drifted", entry.text("uiGroup"), control.group)
        }
        assertEquals(
            spec.getValue("uiGroups").jsonArray.map { it.jsonPrimitive.content },
            TRACE_GROUPS,
        )
    }

    @Test
    fun everySliderBoundIsTheSpecsOwn() {
        TRACE_SLIDERS.forEach { slider ->
            val entry = specEntry(slider.key)
            assertEquals("${slider.key}'s min has drifted", entry.number("uiMin"), slider.min)
            assertEquals("${slider.key}'s max has drifted", entry.number("uiMax"), slider.max)
            assertEquals("${slider.key}'s step has drifted", entry.number("step"), slider.step)
        }
    }

    @Test
    fun everyChoiceOffersExactlyTheSpecsSelectableOptions() {
        TRACE_CHOICES.forEach { choice ->
            val enumName = specEntry(choice.key).text("enum")!!
            val expected = spec.getValue("enums").jsonObject.getValue(enumName).jsonArray
                .map { it.jsonObject }
                .filter { it["selectable"]?.jsonPrimitive?.booleanOrNull != false }
                .map { it.text("value")!! to it.text("label")!! }
            assertEquals("${choice.key}'s options have drifted", expected, choice.options.map { it.value to it.label })
        }
        assertTrue(
            "The thinning kernel is a setting on the phone now",
            TRACE_CHOICES.any { it.key == "cleanup.thinning" },
        )
    }

    @Test
    fun theResolutionOptionsSitInsideTheSpecsRange() {
        val entry = specEntry("preprocess.workingLongEdge")
        val low = entry.number("uiMin")!!
        val high = entry.number("uiMax")!!
        assertEquals(3, TRACE_RESOLUTION.size)
        TRACE_RESOLUTION.forEach { option ->
            assertTrue("${option.label} is outside $low..$high", option.value in low..high)
            assertTrue(option.note.startsWith("${option.value.toInt()} px."))
        }
        assertEquals(TRACE_RESOLUTION, TRACE_NUMBER_CHOICES.single().options)
    }

    @Test
    fun thePrimarySurfaceIsTheSpecsPrimaryTierWithItsHandsetOverrides() {
        val expected = surfaced
            .filter { (it.text("androidTier") ?: it.text("tier")) == "primary" }
            .map { it.text("key")!! }
        assertEquals(expected.sorted(), TRACE_PRIMARY_KEYS.sorted())
        assertEquals(TRACE_CONTROLS.count { it.tier == TraceTier.ADVANCED }, TRACE_ADVANCED_COUNT)
    }

    @Test
    fun everyControlNamesALeafTheEngineHas() {
        TRACE_CONTROLS.forEach { control ->
            assertTrue(
                "${control.key} is not a leaf of the engine's parameter tree, so its row would draw nothing",
                traceIsLeafKey(control.key),
            )
        }
    }

    @Test
    fun sevenControlsLeadAndStrokeWidthIsNotOneOfThem() {
        assertEquals(7, TRACE_PRIMARY_KEYS.size)
        assertTrue("output.colourCount" in TRACE_PRIMARY_KEYS)
        assertTrue("Stroke width is applied after every decision has been made", "output.strokeWidth" !in TRACE_PRIMARY_KEYS)
        assertTrue("preprocess.workingLongEdge" in TRACE_PRIMARY_KEYS)
        assertTrue("edge.sensitivity" in TRACE_PRIMARY_KEYS)
        assertTrue("cleanup.minBlobArea" in TRACE_PRIMARY_KEYS)
        assertTrue("output.vectorMode" in TRACE_PRIMARY_KEYS)
    }

    @Test
    fun theBackgroundIsRelocatedRatherThanDropped() {
        val row = TRACE_CONTROLS.firstOrNull { it.key == "output.background" }
        assertNotNull("A relocated control must stay in the table, or nothing can report what a preset did to it", row)
        assertEquals(TraceTier.EXPORT, row!!.tier)
        assertEquals("Export", row.group)
        assertEquals(
            listOf("output.background"),
            TRACE_CONTROLS.filter { it.tier == TraceTier.EXPORT }.map { it.key },
        )
        val toggle = row as TraceToggle
        assertEquals(TraceValue.Num(TRACE_OPAQUE_WHITE), toggle.patch(true)["output.background"])
        assertEquals(TraceValue.Absent, toggle.patch(false)["output.background"])
    }

    @Test
    fun theEssentialSetPlusTheDisclosuresSetIsTheWholeTable() {
        val primary = TRACE_CONTROLS.filter { it.tier == TraceTier.PRIMARY }.map { it.key }
        val advanced = TRACE_CONTROLS.filter { it.tier == TraceTier.ADVANCED }.map { it.key }
        assertEquals(emptySet<String>(), primary.toSet() intersect advanced.toSet())
        assertEquals(
            TRACE_CONTROLS.map { it.key }.toSet() - "output.background",
            (primary + advanced).toSet(),
        )
    }

    @Test
    fun everyHiddenControlIsReachableThroughExactlyOneGroupHeading() {
        val values = valuesOf()
        val groups = traceAdvancedGroups(values)
        val drawn = groups.flatMap { it.second }.map { it.key }
        val advanced = TRACE_CONTROLS.filter { it.tier == TraceTier.ADVANCED }.map { it.key }
        assertEquals("A control is drawn under two headings", drawn.size, drawn.toSet().size)
        assertEquals(advanced.toSet(), drawn.toSet())
        assertEquals(TRACE_ADVANCED_COUNT, traceAdvancedRevealed(values))
        assertTrue(groups.all { it.first in TRACE_GROUPS })
        assertEquals(
            groups.map { it.first }.sortedBy { TRACE_GROUPS.indexOf(it) },
            groups.map { it.first },
        )
        assertTrue("A heading was drawn over nothing", groups.none { it.second.isEmpty() })
        assertFalse("Export" in groups.map { it.first })
        assertTrue("Auto-detect" in groups.map { it.first })
    }

    @Test
    fun everyLogSliderHasAPositiveMinimum() {
        TRACE_SLIDERS.filter { it.scale == TraceScale.LOG }.forEach {
            assertTrue("${it.key} is geometric and its minimum is not positive", it.min > 0.0)
        }
    }

    @Test
    fun travelAndValueAreInverses() {
        TRACE_SLIDERS.forEach { slider ->
            listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f).forEach { t ->
                val value = slider.valueAt(t)
                assertTrue(
                    "${slider.key} produced $value at travel $t, outside ${slider.min}..${slider.max}",
                    value >= slider.min - 1e-9 && value <= slider.max + 1e-9,
                )
                val back = slider.fractionOf(value)
                val stepTravel = if (slider.max > slider.min) {
                    (slider.step / (slider.max - slider.min)).toFloat()
                } else {
                    1f
                }
                assertTrue(
                    "${slider.key} is not its own inverse at travel $t: $t -> $value -> $back",
                    abs(back - t) <= maxOf(stepTravel * 4f, 0.02f),
                )
            }
        }
    }

    @Test
    fun theSquareScalePutsTheSmallValuesInTheFirstQuarter() {
        val blob = TRACE_SLIDERS.first { it.key == "cleanup.minBlobArea" }
        assertEquals(TraceScale.SQUARE, blob.scale)
        assertTrue(
            "A quarter of the track must reach about 64, where most preset values live",
            blob.valueAt(0.25f) <= 70.0,
        )
        assertEquals("The range itself is unchanged", 1000.0, blob.valueAt(1f), 0.5)

        val path = TRACE_SLIDERS.first { it.key == "output.minPathLength" }
        assertEquals(TraceScale.SQUARE, path.scale)
        assertTrue(path.fractionOf(40.0) > 0.35f)
    }

    @Test
    fun theGeometricScaleMakesTheSoftEndReachable() {
        val phi = TRACE_SLIDERS.first { it.key == "edge.xdogPhi" }
        assertEquals(TraceScale.LOG, phi.scale)
        val at3 = phi.fractionOf(3.0)
        assertTrue("3 sits at ${at3} of the track; on a linear track it is under 0.01", at3 > 0.3f)
        assertTrue(at3 < 0.6f)
    }

    @Test
    fun theSnapRemovesBinaryFloatingPointDust() {
        val sharpen = TRACE_SLIDERS.first { it.key == "preprocess.unsharpAmount" }
        assertEquals(0.35, sharpen.snap(0.35000000000000003), 0.0)
        TRACE_SLIDERS.forEach { slider ->
            (0..40).forEach { i ->
                val text = traceFormatValue(slider.valueAt(i / 40f), slider.step)
                assertTrue("${slider.key} formatted a value as $text", text.length <= 8)
                assertNotNull(text.toDoubleOrNull())
            }
        }
    }

    @Test
    fun anIntegralSliderSendsAWholeNumber() {
        val blob = TRACE_SLIDERS.first { it.key == "cleanup.minBlobArea" }
        assertTrue(blob.integral)
        assertEquals(TraceValue.Num(24.0), blob.patch(23.9999)["cleanup.minBlobArea"])
        TRACE_SLIDERS.filter { it.integral }.forEach { slider ->
            (0..20).forEach { i ->
                val number = (slider.patch(slider.valueAt(i / 20f))[slider.key] as TraceValue.Num).value
                assertEquals("${slider.key} committed $number", floor(number), number, 0.0)
            }
        }
    }

    @Test
    fun theReadoutUsesADotWhateverTheDeviceLanguageIs() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("0.35", traceFormatValue(0.35, 0.05))
            assertEquals("2.5", traceFormatValue(2.5, 0.1))
            assertEquals("24", traceFormatValue(23.6, 1.0))
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }

    @Test
    fun theDecimalCountFollowsTheStep() {
        assertEquals(0, traceDecimals(1.0))
        assertEquals(1, traceDecimals(0.1))
        assertEquals(2, traceDecimals(0.01))
    }

    @Test
    fun theNoiseSliderIsInactiveOnlyWhenNoiseRemovalIsNone() {
        val slider = TRACE_SLIDERS.first { it.key == "preprocess.denoiseStrength" }
        val median = traceValuesOf("""{"preprocess":{"denoise":"MEDIAN"}}""")
        assertNull(traceInactiveReason(slider, median))
        assertNull(traceInactiveReason(slider, traceValuesOf("""{"preprocess":{"denoise":"AUTO"}}""")))
        val none = traceValuesOf("""{"preprocess":{"denoise":"NONE"}}""")
        assertEquals("Noise removal is set to None.", traceInactiveReason(slider, none))

        val bilateral = traceValuesOf("""{"preprocess":{"denoise":"BILATERAL"}}""")
        assertNull(traceInactiveReason(slider, bilateral))

        val radius = TRACE_SLIDERS.first { it.key == "preprocess.medianRadius" }
        assertNull(traceInactiveReason(radius, median))
        assertNotNull(traceInactiveReason(radius, bilateral))
    }

    @Test
    fun aMissingFlagDoesNotBecomeAConfidentSentence() {
        val prune = TRACE_SLIDERS.first { it.key == "cleanup.pruneSpurs" }
        assertNull(traceInactiveReason(prune, traceValuesOf("{}")))
        assertNotNull(
            traceInactiveReason(prune, traceValuesOf("""{"cleanup":{"skeletonize":false}}""")),
        )
    }

    @Test
    fun colourRegionsBarTheLineSettingsAndOnlyThemReadTheColourCount() {
        val count = TRACE_CONTROLS.first { it.key == "output.colourCount" }
        val sensitivity = TRACE_CONTROLS.first { it.key == "edge.sensitivity" }
        val minBlob = TRACE_CONTROLS.first { it.key == "cleanup.minBlobArea" }
        val stroke = TRACE_CONTROLS.first { it.key == "output.strokeWidth" }
        val simplify = TRACE_CONTROLS.first { it.key == "output.simplify" }
        val lines = traceValuesOf("""{"output":{"vectorMode":"CENTERLINE"}}""")
        val colour = traceValuesOf("""{"output":{"vectorMode":"COLOUR_REGIONS"}}""")
        assertEquals("Only colour regions use this.", traceInactiveReason(count, lines))
        assertNull(traceInactiveReason(count, colour))
        assertEquals("Not used by colour regions.", traceInactiveReason(sensitivity, colour))
        assertEquals("Not used by colour regions.", traceInactiveReason(minBlob, colour))
        assertEquals("Not used by colour regions.", traceInactiveReason(stroke, colour))
        assertNull(traceInactiveReason(simplify, colour))
        val empty = traceValuesOf("{}")
        TRACE_CONTROLS.forEach { control ->
            assertNull("${control.key} claimed to be inactive on an empty tree", traceInactiveReason(control, empty))
        }
    }

    @Test
    fun theFlowSettingsSaySoUnderEveryOtherEngine() {
        val sigma = TRACE_SLIDERS.first { it.key == "edge.flow.sigmaM" }
        assertNull(traceInactiveReason(sigma, traceValuesOf("""{"edge":{"engine":"FDOG"}}""")))
        assertNotNull(traceInactiveReason(sigma, traceValuesOf("""{"edge":{"engine":"CANNY"}}""")))
    }

    @Test
    fun theDisclosureCountsRowsItCanActuallyDraw() {
        val healthy = traceValuesOfParams(defaults())
        assertEquals(TRACE_ADVANCED_COUNT, traceAdvancedRevealed(healthy))
        assertEquals(0, traceAdvancedRevealed(traceValuesOf("{}")))
        assertEquals(
            "A group with nothing left in it must be dropped, not drawn as a heading over nothing",
            emptyList<Pair<String, List<TraceControl>>>(),
            traceAdvancedGroups(traceValuesOf("{}")),
        )
    }

    @Test
    fun theDisclosureLabelCarriesTheSharedPhrase() {
        val shut = traceDisclosureLabel(open = false, revealed = 24, changedHidden = 0)
        assertTrue(shut.startsWith(TRACE_DISCLOSURE_ACTION))
        assertTrue(shut.contains("24 settings"))
        assertTrue(traceDisclosureLabel(false, 24, 2).contains("2 changed"))
        assertTrue(traceDisclosureLabel(true, 24, 2).startsWith("Hide"))
        assertEquals("1 setting", traceDisclosureLabel(true, 1, 0).removePrefix("Hide the other "))
    }

    @Test
    fun theSpokenStateIsTheSameTwoWordsEveryDisclosureInThisAppUses() {
        assertEquals("Expanded", traceDisclosureState(true))
        assertEquals("Collapsed", traceDisclosureState(false))
    }

    @Test
    fun thePanelNoLongerTalksAboutSettingsThePhoneLacks() {
        val panel = File("src/main/java/com/fieldrepository/app/ui/trace/TracePanel.kt")
        assertTrue("expected the trace panel at ${panel.absolutePath}", panel.exists())
        val source = panel.readText(Charsets.UTF_8)
        listOf("available on this phone", "hidden on this version", "traceMissingKeys").forEach {
            assertFalse("The panel still says \"$it\"; every spec setting is on the phone", source.contains(it))
        }
    }

    @Test
    fun anUnchangedTreeReportsNothing() {
        val values = traceValuesOfParams(defaults())
        assertEquals(emptyList<String>(), traceChangedLabels(values, values))
        assertNull(traceOverwriteNotice("A style", values, values))
        assertNull(traceHiddenChangedSentence(emptyList()))
        listOf(
            emptySet<TraceTier>(),
            setOf(TraceTier.PRIMARY),
            setOf(TraceTier.PRIMARY, TraceTier.ADVANCED, TraceTier.EXPORT),
        ).forEach { visible ->
            assertEquals(emptyList<String>(), traceChangedHiddenLabels(values, values, visible))
        }
    }

    @Test
    fun aChangedLeafIsNamedByItsLabelAndNotByItsKey() {
        val before = traceValuesOfParams(defaults())
        val after = traceValuesOfParams(
            traceApplyLeaves(defaults(), mapOf("output.simplify" to TraceValue.Num(4.0)))
        )
        assertEquals(listOf("Simplify"), traceChangedLabels(before, after))
        val notice = traceOverwriteNotice("The “Woodcut” style", before, after)
        assertEquals("The “Woodcut” style changed one setting: Simplify.", notice)
    }

    @Test
    fun theToggleCountsOnlyWhatThePressReveals() {
        val before = valuesOf()
        val after = valuesOf(
            everyLeaf() +
                ("edge.blurSigma" to TraceValue.Num(4.0)) +
                ("output.background" to TraceValue.Absent),
        )
        val behind = traceChangedBehindDisclosure(before, after)
        assertEquals("Only the advanced tier is behind this press", listOf("Pre-blur"), behind)
        assertTrue(
            "White background" in traceChangedHiddenLabels(before, after, setOf(TraceTier.PRIMARY)),
        )
        assertFalse("White background" in behind)
    }

    @Test
    fun theHiddenSentenceNamesThemRatherThanCountingThem() {
        assertEquals(
            "A hidden setting changed: Simplify.",
            traceHiddenChangedSentence(listOf("Simplify")),
        )
        assertEquals(
            "2 hidden settings changed: Simplify, Keep corners.",
            traceHiddenChangedSentence(listOf("Simplify", "Keep corners")),
        )
    }

    @Test
    fun everySeededSubjectExistsInTheEngine() {
        val ids = Subjects.ALL.map { it.id }.toSet()
        TRACE_SUBJECT_FOR_CATEGORY.forEach { (category, subject) ->
            assertTrue("$category maps to \"$subject\", which this engine does not carry", subject in ids)
        }
        assertTrue(TRACE_DEFAULT_SUBJECT_ID in ids)
    }

    @Test
    fun anUnknownHintFallsBackToTheDefaultRatherThanToNothing() {
        assertEquals(TRACE_DEFAULT_SUBJECT_ID, traceSubjectFor(null))
        assertEquals(TRACE_DEFAULT_SUBJECT_ID, traceSubjectFor("  "))
        assertEquals(TRACE_DEFAULT_SUBJECT_ID, traceSubjectFor("SOMETHING_NOBODY_DECLARED"))
        assertEquals("textile", traceSubjectFor("SAREE"))
        assertEquals("wood-carving", traceSubjectFor("DECORATIVE"))
    }

    private fun defaults() = com.offlinetracer.pipeline.TraceParams()
}
