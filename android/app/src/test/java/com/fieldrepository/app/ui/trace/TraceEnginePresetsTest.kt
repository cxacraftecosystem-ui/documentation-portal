package com.fieldrepository.app.ui.trace

import com.offlinetracer.pipeline.AutoMode
import com.offlinetracer.pipeline.Knobs
import com.offlinetracer.pipeline.Styles
import com.offlinetracer.pipeline.Subjects
import com.offlinetracer.pipeline.TraceParams
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class TraceEnginePresetsTest {

    private val specRoot: JsonObject by lazy {
        val file = File("../../trace-engine/spec.json")
        assertTrue("expected the shared spec at ${file.absolutePath}", file.exists())
        Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
    }

    private fun specRows(name: String, vararg fields: String): List<List<String>> =
        specRoot.getValue(name).jsonArray.map { row ->
            fields.map { row.jsonObject.getValue(it).jsonPrimitive.content }
        }

    @Test
    fun everyStyleIsTheSpecsInTheSpecsOrder() {
        val styles = specRows("styles", "id", "name", "group")
        assertEquals(20, styles.size)
        assertEquals(styles.map { it[0] }, Styles.ALL.map { it.id })
        assertEquals(styles.map { it[1] }, Styles.ALL.map { it.name })
        assertEquals(styles.map { it[2] }, Styles.ALL.map { it.group })
        assertEquals(
            listOf("Line art", "Drawing", "Technical", "Print & relief", "Making"),
            Styles.groups(),
        )
    }

    @Test
    fun theStyleRowsAreTheEnginesOwnStrings() {
        val rows = tracePresetTables().styles
        assertEquals(Styles.ALL.map { it.id }, rows.map { it.id })
        assertEquals(Styles.ALL.map { it.name }, rows.map { it.name })
        assertEquals(Styles.ALL.map { it.description }, rows.map { it.description })
        assertEquals(Styles.ALL.map { it.group }, rows.map { it.group })
    }

    @Test
    fun noStyleReportsItselfAsADifferentStyle() {
        Styles.ALL.forEach {
            assertEquals("The ${it.id} preset writes a different styleId into its own tree", it.id, it.params.styleId)
        }
    }

    @Test
    fun theSubjectRegisterIsTheSpecsRowForRow() {
        val subjects = specRows("subjects", "id", "name")
        assertEquals(12, subjects.size)
        assertEquals(subjects.map { it[0] to it[1] }, Subjects.ALL.map { it.id to it.name })
        assertEquals(
            listOf(
                "painting", "pottery", "textile", "jewellery", "sculpture", "architecture",
                "logo", "sketch", "photo", "wood-carving", "stone-carving", "metalwork",
            ),
            Subjects.ALL.map { it.id },
        )
    }

    @Test
    fun everySubjectRowIsTheEnginesOwnNameAndHint() {
        val rows = tracePresetTables().subjects
        assertEquals(Subjects.ALL.map { it.id }, rows.map { it.id })
        assertEquals(Subjects.ALL.map { it.name }, rows.map { it.name })
        assertEquals(Subjects.ALL.map { it.hint }, rows.map { it.description })
        rows.forEach { assertEquals("Subjects are a flat list on both clients", "", it.group) }
    }

    @Test
    fun aStyleDiscardsWhateverWasThere() {
        val tuned = TraceParams(
            output = TraceParams().output.copy(simplify = 7.5f),
            cleanup = TraceParams().cleanup.copy(minBlobArea = 900),
            auto = TraceParams().auto.copy(mode = AutoMode.OFF, handTuned = setOf(Knobs.SIMPLIFY)),
        ).sanitized()
        Styles.ALL.forEach { style ->
            val applied = traceApplyStyle(tuned, style.id)
            assertEquals("${style.id} should come back whole", style.params.sanitized(), applied)
            assertEquals(style.id, applied.styleId)
            assertEquals(applied, applied.sanitized())
        }
    }

    @Test
    fun anUnknownStyleIsRefusedRatherThanSubstituted() {
        try {
            traceApplyStyle(TraceParams(), "not-a-style")
            fail("Falling back to the default would put clean-line on screen under another name")
        } catch (expected: IllegalArgumentException) {
            assertEquals(traceNoSuchStyleSentence("not-a-style"), expected.message)
            assertEquals("There is no style called \"not-a-style\".", expected.message)
        }
    }

    @Test
    fun everySubjectPreservesTheStylesIdentity() {
        Styles.ALL.forEach { style ->
            val base = style.params.sanitized()
            Subjects.ALL.forEach { subject ->
                val after = traceApplySubject(base, subject.id)
                val where = "${style.id} + ${subject.id}"
                assertEquals("$where moved the edge engine", base.edge.engine, after.edge.engine)
                assertEquals("$where moved the vector mode", base.output.vectorMode, after.output.vectorMode)
                assertEquals("$where moved fillClosed", base.output.fillClosed, after.output.fillClosed)
                assertEquals("$where moved the styleId", base.styleId, after.styleId)
                assertEquals("$where moved the auto block", base.auto, after.auto)
                assertEquals("$where left an illegal value", after, after.sanitized())
            }
        }
    }

    @Test
    fun applyingASubjectTwiceIsTheSameAsApplyingItOnce() {
        val base = Styles.byId("clean-line")!!.params.sanitized()
        Subjects.ALL.forEach { subject ->
            val once = traceApplySubject(base, subject.id)
            assertEquals(subject.id, once, traceApplySubject(once, subject.id))
        }
        assertEquals(48, traceApplySubject(base, "painting").cleanup.minBlobArea)
    }

    @Test
    fun aHandTunedKnobIsPutBackAfterASubjectAndAnUnprotectedOneIsNot() {
        val tuned = TraceParams().copy(
            edge = TraceParams().edge.copy(sensitivity = 0.37f),
            cleanup = TraceParams().cleanup.copy(minBlobArea = 31),
            output = TraceParams().output.copy(
                simplify = 1.9f,
                corner = 95f,
                strokeWidth = 2.1f,
                minPathLength = 4.5f,
            ),
        ).sanitized()

        val protectedRun = traceApplySubject(
            tuned.copy(auto = tuned.auto.copy(handTuned = Knobs.ALL.toSet())),
            "textile",
        )
        assertEquals(0.37f, protectedRun.edge.sensitivity, 0f)
        assertEquals(31, protectedRun.cleanup.minBlobArea)
        assertEquals(1.9f, protectedRun.output.simplify, 0f)
        assertEquals(95f, protectedRun.output.corner, 0f)
        assertEquals(2.1f, protectedRun.output.strokeWidth, 0f)
        assertEquals(4.5f, protectedRun.output.minPathLength, 0f)

        val unprotectedRun = traceApplySubject(tuned, "textile")
        assertTrue(unprotectedRun.cleanup.minBlobArea != 31)
        assertTrue(unprotectedRun.edge.sensitivity != 0.37f)
        assertEquals(unprotectedRun.preprocess, protectedRun.preprocess)
    }

    @Test
    fun theRetiredCarvingIdIsAnsweredWithTheRemedy() {
        assertEquals(listOf("carving"), TRACE_RETIRED_SUBJECT_IDS)
        assertNull("Neither engine carries it any more", Subjects.byId("carving"))

        val failure = runCatching { traceApplySubject(TraceParams(), "carving") }.exceptionOrNull()
        assertTrue("expected a refusal", failure is IllegalArgumentException)
        val message = failure?.message.orEmpty()
        assertTrue(message, message.startsWith("There is no subject called \"carving\"."))
        assertTrue(message.contains("Wood carving"))
        assertTrue(message.contains("Stone carving"))
        assertTrue("No talk of engines or of the portal", !message.contains("engine") && !message.contains("portal"))
        assertEquals(traceNoSuchSubjectSentence("carving"), message)

        val bare = traceNoSuchSubjectSentence("not-a-subject")
        assertEquals("There is no subject called \"not-a-subject\".", bare)
    }

    @Test
    fun anUnknownSubjectIsRefusedRatherThanIgnored() {
        try {
            traceApplySubject(TraceParams(), "not-a-subject")
            fail("An unknown subject must refuse rather than silently change nothing")
        } catch (expected: IllegalArgumentException) {
            assertEquals(traceNoSuchSubjectSentence("not-a-subject"), expected.message)
        }
        assertEquals("pottery", Subjects.byId("  pottery  ")?.id)
    }

    @Test
    fun theValuesLevelHalvesAreTheParamsLevelHalvesPlusARoundTrip() {
        val base = TraceParams().sanitized()
        val wired = traceValuesOfParams(base)
        assertEquals(
            traceApplyStyle(base, "woodcut"),
            traceParamsOf(traceApplyStyle(wired, "woodcut")),
        )
        assertEquals(
            traceApplySubject(base, "stone-carving"),
            traceParamsOf(traceApplySubject(wired, "stone-carving")),
        )
        assertEquals(
            traceNoSuchSubjectSentence("carving"),
            runCatching { traceApplySubject(wired, "carving") }.exceptionOrNull()?.message,
        )
    }

    @Test
    fun aHandTunedKnobSurvivesASubjectThroughTheCodec() {
        val tuned = TraceParams().copy(
            cleanup = TraceParams().cleanup.copy(minBlobArea = 31),
        ).let { it.copy(auto = it.auto.copy(handTuned = setOf(Knobs.MIN_BLOB_AREA))) }.sanitized()

        val wired = traceValuesOfParams(tuned)
        assertNull("handTuned is an array, so it is not a leaf", wired["auto.handTuned"])
        val applied = traceParamsOf(traceApplySubject(wired, "painting"))
        assertEquals(31, applied.cleanup.minBlobArea)
        assertEquals(setOf(Knobs.MIN_BLOB_AREA), applied.auto.handTuned)
    }

    @Test
    fun aStyleRowCarriesItsGroupInsideItsLabel() {
        val rows = traceStyleOptions(tracePresetTables().styles)
        val grouped = rows.first { it.label.contains(" · ") }
        assertTrue(grouped.hint!!.isNotBlank())
    }

    @Test
    fun anUnknownIdShowsItselfRatherThanNothing() {
        assertEquals("mystery", tracePresetName(tracePresetTables().styles, "mystery"))
        assertNull(traceStyleOptions(emptyList()).firstOrNull())
    }
}
