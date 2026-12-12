package com.fieldrepository.app.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import okhttp3.OkHttpClient
import okhttp3.Request

private const val MODEL_ARTIFACT_BUFFER = 64 * 1024

const val IMAGE_MODEL_DIR_NAME: String = "image-models"

enum class ResumeDecision {
    START_FRESH,

    RESUME_FROM_PARTIAL,

    DISCARD_AND_RESTART,
}

fun resumePlan(partialBytes: Long, totalBytes: Long?, serverAcceptsRanges: Boolean): ResumeDecision = when {
    partialBytes <= 0L -> ResumeDecision.START_FRESH
    totalBytes == null -> ResumeDecision.DISCARD_AND_RESTART
    partialBytes >= totalBytes -> ResumeDecision.DISCARD_AND_RESTART
    !serverAcceptsRanges -> ResumeDecision.DISCARD_AND_RESTART
    else -> ResumeDecision.RESUME_FROM_PARTIAL
}

fun parseContentRangeStart(header: String?): Long? {
    val value = header?.trim() ?: return null
    if (!value.startsWith("bytes ", ignoreCase = true)) return null
    val spec = value.removePrefix("bytes ").removePrefix("bytes").trim().substringBefore('/')
    return spec.substringBefore('-').trim().toLongOrNull()?.takeIf { it >= 0L }
}

fun rangeHonoured(statusCode: Int, contentRangeStart: Long?, askedFrom: Long): Boolean =
    statusCode == 206 && contentRangeStart != null && contentRangeStart == askedFrom

fun resumeStartFrom(partialBytes: Long, expectedBytes: Long, serverAcceptsRanges: Boolean): Long =
    when (resumePlan(partialBytes, expectedBytes, serverAcceptsRanges)) {
        ResumeDecision.RESUME_FROM_PARTIAL -> partialBytes
        ResumeDecision.START_FRESH, ResumeDecision.DISCARD_AND_RESTART -> 0L
    }

fun resumeStartAfterResponse(statusCode: Int, contentRange: String?, askedFrom: Long): Long =
    if (askedFrom > 0L && rangeHonoured(statusCode, parseContentRangeStart(contentRange), askedFrom)) askedFrom else 0L

fun partialFileName(baseName: String): String = "$baseName.part"

fun sha256OfFile(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(MODEL_ARTIFACT_BUFFER)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun serverAcceptsRanges(client: OkHttpClient, url: String): Boolean = runCatching {
    client.newCall(Request.Builder().url(url).head().build()).execute().use { response ->
        response.isSuccessful && response.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
    }
}.getOrDefault(false)

class ModelArtifactSignedOut : IllegalStateException("you were signed out")

fun modelArtifactHttpClient(tokenStore: TokenStore): OkHttpClient =
    ApiClient.retrofit(tokenStore).callFactory() as OkHttpClient

suspend fun fetchResumable(
    client: OkHttpClient,
    url: String,
    part: File,
    expectedBytes: Long,
    onMoved: suspend (Long) -> Unit = {},
): Long {
    val onDisk = if (part.isFile) part.length() else 0L
    if (onDisk == expectedBytes) return 0L

    val acceptsRanges = onDisk > 0L && serverAcceptsRanges(client, url)
    val askedFrom = resumeStartFrom(onDisk, expectedBytes, acceptsRanges)
    if (askedFrom == 0L) { val _ = runCatching { part.delete() } }

    val builder = Request.Builder().url(url).get()
    if (askedFrom > 0L) builder.header("Range", "bytes=$askedFrom-")
    client.newCall(builder.build()).execute().use { response ->
        if (response.code == 401) throw ModelArtifactSignedOut()
        if (!response.isSuccessful) throw IllegalStateException("the file was not available")
        val startFrom = resumeStartAfterResponse(response.code, response.header("Content-Range"), askedFrom)
        val body = response.body ?: throw IllegalStateException("no file arrived")

        var written = 0L
        body.byteStream().use { input ->
            FileOutputStream(part, startFrom > 0L).use { output ->
                val buffer = ByteArray(MODEL_ARTIFACT_BUFFER)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    written += read
                    if (startFrom + written > expectedBytes) {
                        throw IllegalStateException("what arrived was not the expected file")
                    }
                    output.write(buffer, 0, read)
                    onMoved(written)
                }
                output.flush()
                output.fd.sync()
            }
        }
        if (startFrom + written != expectedBytes) {
            throw IllegalStateException("the connection closed before the whole file arrived")
        }
        return written
    }
}

enum class ImageModelInstallOutcome {
    INSTALLED,

    ALREADY_INSTALLED,

    DIGEST_MISMATCH,
}

fun imageModelRoot(context: Context): File = File(context.noBackupFilesDir, IMAGE_MODEL_DIR_NAME)

class ImageModelStore(private val root: File) {
    fun dirFor(model: ImageModel): File = File(root, model.artifactId)

    fun fileFor(model: ImageModel): File = File(dirFor(model), model.file.fileName)

    fun partFor(model: ImageModel): File = File(dirFor(model), partialFileName(model.file.fileName))

    fun partialBytes(model: ImageModel): Long = partFor(model).let { if (it.isFile) it.length() else 0L }

    fun installedFile(model: ImageModel): File? =
        fileFor(model).takeIf { it.isFile && it.length() == model.file.bytes }

    fun verifyInstalled(model: ImageModel): Boolean {
        val file = installedFile(model) ?: return false
        return verifyModelDigest(model.file.sha256, sha256OfFile(file)) == ModelDigestVerification.VERIFIED
    }

    fun promote(model: ImageModel): ImageModelInstallOutcome {
        val part = partFor(model)
        if (!part.isFile || part.length() != model.file.bytes ||
            verifyModelDigest(model.file.sha256, sha256OfFile(part)) != ModelDigestVerification.VERIFIED
        ) {
            val _ = runCatching { part.delete() }
            return ImageModelInstallOutcome.DIGEST_MISMATCH
        }
        val out = fileFor(model)
        val _ = runCatching { out.delete() }
        check(part.renameTo(out)) { "the verified file could not be moved into place" }
        return ImageModelInstallOutcome.INSTALLED
    }

    fun remove(model: ImageModel) {
        val _ = runCatching { fileFor(model).delete() }
        val _ = runCatching { partFor(model).delete() }
    }

    suspend fun install(
        client: OkHttpClient,
        apiBaseUrl: String,
        model: ImageModel,
        onMoved: suspend (Long) -> Unit = {},
    ): ImageModelInstallOutcome {
        if (verifyInstalled(model)) return ImageModelInstallOutcome.ALREADY_INSTALLED
        dirFor(model).mkdirs()
        val url = modelArtifactFileUrl(apiBaseUrl, model.artifactId, model.file.fileName)
        fetchResumable(client, url, partFor(model), model.file.bytes, onMoved)
        return promote(model)
    }
}
