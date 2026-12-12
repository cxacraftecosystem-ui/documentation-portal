package com.fieldrepository.app.data

import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CancelledException
import com.offlinetracer.pipeline.CleanPhoto
import com.offlinetracer.pipeline.CleanPhotoParams
import com.offlinetracer.pipeline.CleanPhotoReport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CleanPhotoTest {
    private val wire = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun media(
        id: String,
        derivedFromId: String? = null,
        copies: List<String> = emptyList(),
        type: String = "IMAGE",
        url: String? = "https://example.test/$id.jpg",
        linkedRecordType: String? = "product",
    ) = MediaFileDto(
        id = id,
        originalFilename = "$id.jpg",
        mediaType = type,
        url = url,
        linkedRecordType = linkedRecordType,
        derivedFromId = derivedFromId,
        derivedCopyIds = copies,
    )

    private fun report() = CleanPhotoReport(
        method = "CLEAN_PHOTO",
        engineVersion = "1.1.0",
        params = CleanPhotoParams("AUTO", 1.0, true, false, "BILATERAL", 0.02),
        sigmaYBefore = 6.5,
        sigmaYAfter = 1.25,
        sigmaCb = 2.0,
        sigmaCr = 2.5,
        blockiness = 0.1,
        deblocked = false,
        flattened = false,
        width = 2,
        height = 1,
    )

    private fun noisy(width: Int, height: Int): RgbaImage {
        val random = java.util.Random(7)
        return RgbaImage(width, height, IntArray(width * height) { i ->
            val v = (128 + ((i % width) * 2) + random.nextInt(41) - 20).coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        })
    }

    @Test
    fun theEngineIsAlwaysPresentAndCallsCleanPhotoDirectly() {
        val engine = CleanPhotoEngines.current
        assertEquals(CleanPhoto.CAPABILITIES.evenLighting, engine.supportsFlatten)
        assertEquals(CleanPhoto.JPEG_QUALITY, engine.jpegQuality)
        val outcome = engine.clean(noisy(96, 64), evenOutLighting = true, cancel = CancellationToken())
        assertEquals(96, outcome.image.width)
        assertEquals(64, outcome.image.height)
        val body = outcome.derivation
        assertEquals("CLEAN_PHOTO", body["method"]!!.jsonPrimitive.content)
        assertTrue("sigmaY_before" in body)
        assertTrue("sigmaY_after" in body)
        assertFalse("sigmaYBefore" in body)
        assertEquals(96, body["width"]!!.jsonPrimitive.content.toInt())
        assertEquals(CleanPhoto.CAPABILITIES.evenLighting, body["flattened"]!!.jsonPrimitive.boolean)
        assertEquals(CleanPhoto.CAPABILITIES.evenLighting, body["params"]!!.jsonObject["evenLighting"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun aCancelledTokenStopsTheEngine() {
        val cancel = CancellationToken()
        cancel.cancel()
        assertThrows(CancelledException::class.java) {
            CleanPhotoEngines.current.clean(noisy(96, 64), evenOutLighting = false, cancel = cancel)
        }
    }

    @Test
    fun theReportIsSentWithTheEngineSerialNames() {
        val body = cleanPhotoDerivation(report())
        assertEquals("CLEAN_PHOTO", body["method"]!!.jsonPrimitive.content)
        assertEquals("1.1.0", body["engineVersion"]!!.jsonPrimitive.content)
        assertEquals(6.5, body["sigmaY_before"]!!.jsonPrimitive.double, 0.0)
        assertEquals(1.25, body["sigmaY_after"]!!.jsonPrimitive.double, 0.0)
        assertEquals("BILATERAL", body["params"]!!.jsonObject["appliedMode"]!!.jsonPrimitive.content)
    }

    @Test
    fun aReportWithoutItsMethodGetsOne() {
        val bare = JsonObject(mapOf("engineVersion" to JsonPrimitive("1.1.0")))
        assertEquals("CLEAN_PHOTO", CleanPhotoCopy.derivation(bare)["method"]!!.jsonPrimitive.content)
        val full = JsonObject(mapOf("method" to JsonPrimitive("CLEAN_PHOTO")))
        assertSame(full, CleanPhotoCopy.derivation(full))
    }

    @Test
    fun completeRequestSendsDerivationOnlyForACopy() {
        val plain = MediaCompleteRequest("a.jpg", "IMAGE", "image/jpeg", 10, "k")
        val plainJson = wire.encodeToJsonElement(MediaCompleteRequest.serializer(), plain).jsonObject
        assertFalse("derivedFromId" in plainJson)
        assertFalse("derivation" in plainJson)

        val derivation = cleanPhotoDerivation(report())
        val copy = plain.copy(derivedFromId = "orig-1", derivation = derivation)
        val copyJson = wire.encodeToJsonElement(MediaCompleteRequest.serializer(), copy).jsonObject
        assertEquals("orig-1", copyJson["derivedFromId"]!!.jsonPrimitive.content)
        assertEquals(derivation, copyJson["derivation"])
        assertEquals("IMAGE", copyJson["mediaType"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", copyJson["mimeType"]!!.jsonPrimitive.content)
    }

    @Test
    fun mediaRowsReadTheDerivedFields() {
        val legacy = wire.decodeFromString(MediaFileDto.serializer(), """{"id":"a","originalFilename":"a.jpg","mediaType":"IMAGE"}""")
        assertNull(legacy.derivedFromId)
        assertNull(legacy.derivation)
        assertEquals(emptyList<String>(), legacy.derivedCopyIds)

        val copy = wire.decodeFromString(
            MediaFileDto.serializer(),
            """{"id":"b","originalFilename":"b.jpg","mediaType":"IMAGE","derivedFromId":"a","derivation":{"method":"CLEAN_PHOTO"},"derivedCopyIds":[]}""",
        )
        assertEquals("a", copy.derivedFromId)
        assertEquals("CLEAN_PHOTO", copy.derivation!!["method"]!!.jsonPrimitive.content)
    }

    @Test
    fun rowsAreLabelled() {
        assertEquals("Cleaned copy", CleanPhotoCopy.rowLabel(media("b", derivedFromId = "a")))
        assertEquals("Has a cleaned copy", CleanPhotoCopy.rowLabel(media("a", copies = listOf("b"))))
        assertEquals("Has a cleaned copy", CleanPhotoCopy.rowLabel(media("a"), savedHere = true))
        assertNull(CleanPhotoCopy.rowLabel(media("a")))
    }

    @Test
    fun onlyAnOriginalImageWithAUrlMayBeCleaned() {
        assertTrue(CleanPhotoCopy.mayClean(media("a")))
        assertFalse(CleanPhotoCopy.mayClean(media("b", derivedFromId = "a")))
        assertFalse(CleanPhotoCopy.mayClean(media("v", type = "VIDEO")))
        assertFalse(CleanPhotoCopy.mayClean(media("n", url = null)))
    }

    @Test
    fun copiesSitBesideTheirOriginals() {
        val list = listOf(
            media("c1", derivedFromId = "a"),
            media("x"),
            media("a", copies = listOf("c1", "c2")),
            media("c2", derivedFromId = "a"),
            media("orphan", derivedFromId = "gone"),
        )
        assertEquals(listOf("x", "a", "c1", "c2", "orphan"), CleanPhotoCopy.besideOriginals(list).map { it.id })
        val plain = listOf(media("p"), media("q"))
        assertSame(plain, CleanPhotoCopy.besideOriginals(plain))
    }

    @Test
    fun aCopySavedOfflineQueuesOnTheOriginalsRecordOrOnTheOriginalItself() {
        assertEquals("product" to "p-1", CleanPhotoCopy.queueTarget(media("a").copy(linkedRecordId = "p-1")))
        assertEquals("media" to "a", CleanPhotoCopy.queueTarget(media("a", linkedRecordType = null)))
        assertEquals("media" to "a", CleanPhotoCopy.queueTarget(media("a", linkedRecordType = " ").copy(linkedRecordId = "")))
        assertEquals("Cleaned copy of a.jpg", CleanPhotoCopy.queueLabel(media("a")))
    }

    @Test
    fun onlyAnUnreachableNetworkKeepsTheCopyOnThePhone() {
        val refused = java.io.IOException("refused", java.net.ConnectException("no route"))
        assertTrue(CleanPhotoCopy.keepsOffline(refused, online = true))
        assertTrue(CleanPhotoCopy.keepsOffline(java.net.UnknownHostException("api"), online = true))
        assertTrue(CleanPhotoCopy.keepsOffline(RequestBackoffException(), online = true))
        assertTrue(CleanPhotoCopy.keepsOffline(IllegalStateException("x"), online = false))
        assertFalse(CleanPhotoCopy.keepsOffline(IllegalStateException("x"), online = true))
        assertFalse(CleanPhotoCopy.keepsOffline(java.io.IOException("reset"), online = true))
    }

    @Test
    fun theCopyIsNamedThroughTheNamingHelper() {
        val at = Instant.parse("2026-12-11T05:30:00Z")
        assertEquals("FieldRepository_Product_2026-12-11_1100_Cleaned-Photo.jpg", CleanPhotoCopy.fileName(media("a"), at))
        assertEquals(
            "FieldRepository_2026-12-11_1100_Cleaned-Photo.jpg",
            CleanPhotoCopy.fileName(media("a", linkedRecordType = null), at),
        )
    }
}
