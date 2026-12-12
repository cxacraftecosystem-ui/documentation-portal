package com.fieldrepository.app.data

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Path

const val MODEL_ARTIFACT_ENDPOINT_PREFIX: String = "model-artifacts"

const val MODEL_ARTIFACT_KIND_IMAGE: String = "image"

internal fun isBarePathSegment(value: String): Boolean =
    value.isNotBlank() &&
        '/' !in value &&
        '\\' !in value &&
        ".." !in value &&
        value != "."

private fun requireBareSegment(value: String, what: String): String {
    require(isBarePathSegment(value)) {
        "“$value” is not a bare $what. It is joined onto a URL and onto a file in this app's own storage."
    }
    return value
}

fun modelArtifactManifestPath(artifactId: String): String =
    "$MODEL_ARTIFACT_ENDPOINT_PREFIX/${requireBareSegment(artifactId, "artifact id")}"

fun modelArtifactFilePath(artifactId: String, fileName: String): String =
    "${modelArtifactManifestPath(artifactId)}/files/${requireBareSegment(fileName, "file name")}"

fun modelArtifactFileUrl(apiBaseUrl: String, artifactId: String, fileName: String): String =
    "${apiBaseUrl.trimEnd('/')}/${modelArtifactFilePath(artifactId, fileName)}"

fun isSha256(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

enum class ModelDigestVerification {
    VERIFIED,

    MISMATCH,

    NO_PINNED_DIGEST,

    MALFORMED,
}

fun verifyModelDigest(expected: String, actual: String): ModelDigestVerification {
    val want = expected.trim()
    val got = actual.trim()
    if (want.isEmpty()) return ModelDigestVerification.NO_PINNED_DIGEST
    if (!isSha256(want) || !isSha256(got)) return ModelDigestVerification.MALFORMED
    return if (want.equals(got, ignoreCase = true)) ModelDigestVerification.VERIFIED else ModelDigestVerification.MISMATCH
}

data class ModelArtifactFile(
    val fileName: String,
    val sha256: String,
    val bytes: Long,
) {
    init {
        require(isBarePathSegment(fileName)) { "“$fileName” is not a bare file name" }
        require(isSha256(sha256)) { "$fileName needs the full 64-character SHA-256 of the published file" }
        require(bytes > 0L) { "$fileName needs its real size in bytes" }
    }
}

@Serializable
data class ModelArtifactManifestFile(
    val fileName: String = "",
    val url: String = "",
    val mediaType: String = "",
    val bytes: Long? = null,
    val sha256: String? = null,
    val available: Boolean = false,
    val unavailableReason: String? = null,
    val detail: String? = null,
)

@Serializable
data class ModelArtifactRow(
    val artifactId: String = "",
    val kind: String = "",
    val role: String? = null,
    val version: String = "",
    val minDeviceClass: String? = null,
    val requiredAbis: List<String> = emptyList(),
    val available: Boolean = false,
    val unavailableReason: String? = null,
    val detail: String? = null,
    val totalBytes: Long? = null,
    val files: List<ModelArtifactManifestFile> = emptyList(),
)

@Serializable
data class ModelArtifactListing(
    val artifacts: List<ModelArtifactRow> = emptyList(),
)

interface ModelArtifactApi {
    @GET(MODEL_ARTIFACT_ENDPOINT_PREFIX)
    suspend fun modelArtifacts(): ModelArtifactListing

    @GET("$MODEL_ARTIFACT_ENDPOINT_PREFIX/{artifactId}")
    suspend fun modelArtifact(@Path("artifactId") artifactId: String): ModelArtifactRow
}

enum class ModelManifestVerdict {
    AGREES,

    ARTIFACT_ABSENT,

    NOT_PUBLISHED,

    FILE_MISSING,

    DISAGREES_ON_SIZE,

    DISAGREES_ON_DIGEST,
}

fun modelArtifactVerdict(
    row: ModelArtifactRow?,
    artifactId: String,
    kind: String,
    pinnedFiles: List<ModelArtifactFile>,
): ModelManifestVerdict {
    if (row == null) return ModelManifestVerdict.ARTIFACT_ABSENT
    if (row.artifactId != artifactId || row.kind != kind) return ModelManifestVerdict.ARTIFACT_ABSENT
    if (!row.available) return ModelManifestVerdict.NOT_PUBLISHED
    val published = row.files.associateBy { it.fileName }
    pinnedFiles.forEach { want ->
        val got = published[want.fileName] ?: return ModelManifestVerdict.FILE_MISSING
        if (!got.available) return ModelManifestVerdict.NOT_PUBLISHED
        val bytes = got.bytes ?: return ModelManifestVerdict.NOT_PUBLISHED
        val digest = got.sha256?.trim().orEmpty()
        if (digest.isEmpty()) return ModelManifestVerdict.NOT_PUBLISHED
        if (bytes != want.bytes) return ModelManifestVerdict.DISAGREES_ON_SIZE
        if (verifyModelDigest(want.sha256, digest) != ModelDigestVerification.VERIFIED) {
            return ModelManifestVerdict.DISAGREES_ON_DIGEST
        }
    }
    return ModelManifestVerdict.AGREES
}
