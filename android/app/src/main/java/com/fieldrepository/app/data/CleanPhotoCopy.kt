package com.fieldrepository.app.data

import com.offlinetracer.models.LearnedCleanPhoto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.time.Instant

object CleanPhotoCopy {
    const val METHOD: String = "CLEAN_PHOTO"
    const val WHAT: String = "Cleaned-Photo"
    const val EXTENSION: String = "jpg"
    const val MIME_TYPE: String = "image/jpeg"
    const val MEDIA_TYPE: String = "IMAGE"

    const val ACTION: String = "Clean photo"
    const val EVEN_OUT_LIGHTING: String = "Even out lighting"
    const val COPY_LABEL: String = "Cleaned copy"
    const val HAS_COPY_LABEL: String = "Has a cleaned copy"
    const val SAVE: String = "Save copy"
    const val CANCEL: String = "Cancel"
    const val WORKING: String = "Cleaning…"
    const val SAVING: String = "Saving…"
    const val SAVED: String = "Cleaned copy saved"
    const val QUEUED: String = "Cleaned copy saved offline. Uploads when you're online."
    const val NOTE: String = "Saves a cleaned copy beside the original. The original stays as it is."
    const val LOAD_FAILED: String = "This photo could not be opened. Try again."
    const val CLEAN_FAILED: String = "This photo could not be cleaned."
    const val SAVE_FAILED: String = "The cleaned copy was not saved. Try again."
    const val TOO_LARGE: String = "This photo is too large to clean on this phone."
    const val NO_MEMORY: String = "This phone does not have enough free memory to clean this photo. Close other apps and try again."

    fun offersLearnedDenoise(beneficial: Boolean = LearnedCleanPhoto.BENEFICIAL): Boolean = beneficial

    fun learnedDerivation(derivation: JsonObject, learnedDenoise: JsonObject?): JsonObject {
        if (learnedDenoise == null) return derivation
        val params = derivation["params"] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(derivation + ("params" to JsonObject(params + ("learnedDenoise" to learnedDenoise))))
    }

    fun derivation(report: JsonObject): JsonObject =
        if (report["method"] == JsonPrimitive(METHOD)) report else JsonObject(report + ("method" to JsonPrimitive(METHOD)))

    fun fileName(original: MediaFileDto, at: Instant): String = Naming.fileName(
        entity = original.linkedRecordType?.trim()?.lowercase()?.let { NAME_RECORD_TYPE_WORD[it] },
        what = WHAT,
        ext = EXTENSION,
        date = at,
        time = true,
    )

    fun queueLabel(original: MediaFileDto): String = "$COPY_LABEL of ${original.originalFilename}"

    const val UNLINKED_TARGET_TYPE: String = "media"

    fun queueTarget(original: MediaFileDto): Pair<String, String> =
        (original.linkedRecordType?.takeIf { it.isNotBlank() } ?: UNLINKED_TARGET_TYPE) to
            (original.linkedRecordId?.takeIf { it.isNotBlank() } ?: original.id)

    fun keepsOffline(failure: Throwable, online: Boolean): Boolean =
        !online || failure is RequestBackoffException || (failure is IOException && RequestGate.isConnectivityFailure(failure))

    fun isCopy(media: MediaFileDto): Boolean = !media.derivedFromId.isNullOrBlank()

    fun mayClean(media: MediaFileDto): Boolean =
        media.mediaType.equals(MEDIA_TYPE, ignoreCase = true) && !isCopy(media) && !media.url.isNullOrBlank()

    fun rowLabel(media: MediaFileDto, savedHere: Boolean = false): String? = when {
        isCopy(media) -> COPY_LABEL
        media.derivedCopyIds.isNotEmpty() || savedHere -> HAS_COPY_LABEL
        else -> null
    }

    fun besideOriginals(media: List<MediaFileDto>): List<MediaFileDto> {
        if (media.none(::isCopy)) return media
        val present = media.mapTo(HashSet()) { it.id }
        val copiesOf = media.filter { isCopy(it) && it.derivedFromId in present }.groupBy { it.derivedFromId }
        val placed = HashSet<String>()
        val ordered = ArrayList<MediaFileDto>(media.size)
        fun place(item: MediaFileDto) {
            if (!placed.add(item.id)) return
            ordered += item
            copiesOf[item.id]?.forEach(::place)
        }
        media.forEach { item ->
            if (isCopy(item) && item.derivedFromId in present) return@forEach
            place(item)
        }
        media.forEach(::place)
        return ordered
    }
}
