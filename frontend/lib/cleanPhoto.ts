import type { CleanPhotoEngineReport } from "@/lib/cleanPhotoEngine";
import type { OutboxMediaBatch } from "@/lib/offline";
import type { DerivationPayload, MediaFile, MediaType } from "@/lib/types";

export const CLEAN_PHOTO_METHOD = "CLEAN_PHOTO";

export const CLEAN_PHOTO_LABEL = "Clean photo";
export const CLEANED_COPY_LABEL = "Cleaned copy";
export const ORIGINAL_LABEL = "Original";
export const CLEANED_LABEL = "Cleaned";
export const EVEN_OUT_LIGHTING_LABEL = "Even out lighting";
export const CLEANING_LABEL = "Cleaning…";
export const CLEANED_COPY_QUEUED = "Saved on this device. It uploads when you reconnect.";
export const CLEANED_COPY_SAVED = "Cleaned copy saved.";
export const CLEAN_PHOTO_UNAVAILABLE = "Couldn’t start the photo cleaner. Check your connection and try again.";

export type CleanableMedia = {
  id?: string | null;
  mediaType: MediaType;
  mimeType?: string | null;
  url?: string | null;
  derivedFromId?: string | null;
};

export function isCleanedCopy(media: { derivedFromId?: string | null }): boolean {
  return typeof media.derivedFromId === "string" && media.derivedFromId.length > 0;
}

export function cleanedCopyIdsOf(media: { derivedCopyIds?: readonly string[] | null }): string[] {
  return (media.derivedCopyIds ?? []).filter((id): id is string => typeof id === "string" && id.length > 0);
}

export function hasCleanedCopy(media: { derivedCopyIds?: readonly string[] | null }): boolean {
  return cleanedCopyIdsOf(media).length > 0;
}

export function canCleanPhoto(media: CleanableMedia): boolean {
  if (!media.id || !media.url) return false;
  if (media.mediaType !== "IMAGE") return false;
  if (isCleanedCopy(media)) return false;
  return (media.mimeType ?? "").toLowerCase() !== "image/svg+xml";
}

export function cleanDerivation(report: CleanPhotoEngineReport & { readonly learnedDenoise?: unknown }): DerivationPayload {
  const { learnedDenoise, ...rest } = report;
  const params = learnedDenoise === undefined ? { ...report.params } : { ...report.params, learnedDenoise };
  return { ...rest, method: CLEAN_PHOTO_METHOD, params };
}

export type CleanOriginal = {
  linkedRecordType?: string | null;
  recordedAt?: string | null;
  createdAt?: string | null;
  id: string;
  linkedRecordId?: string | null;
  caption?: string | null;
};

export type CleanedCopyUpload = {
  file: File;
  linkedRecordType: string;
  linkedRecordId: string | null;
  caption?: string;
  derivedFromId: string;
  derivation: DerivationPayload;
};

export function cleanedCopyUpload(original: CleanOriginal, file: File, derivation: DerivationPayload): CleanedCopyUpload {
  const caption = original.caption?.trim();
  return {
    file,
    linkedRecordType: original.linkedRecordType?.trim() || "media",
    linkedRecordId: original.linkedRecordId ?? null,
    ...(caption ? { caption } : {}),
    derivedFromId: original.id,
    derivation
  };
}

export function cleanedCopyOutboxBatch(upload: CleanedCopyUpload): OutboxMediaBatch {
  return {
    files: [upload.file],
    linkedRecordType: upload.linkedRecordType,
    linkedRecordId: upload.linkedRecordId,
    ...(upload.caption ? { caption: upload.caption } : {}),
    derivedFromId: upload.derivedFromId,
    derivation: upload.derivation
  };
}

export function cleanedCopyOutboxLabel(file: File): string {
  return `${CLEANED_COPY_LABEL} · ${file.name}`;
}

export type RelatedMediaLink = { readonly id: string; readonly label: string };

export function relatedMediaLinks(media: { derivedFromId?: string | null; derivedCopyIds?: readonly string[] | null }): RelatedMediaLink[] {
  if (isCleanedCopy(media)) return [{ id: media.derivedFromId as string, label: ORIGINAL_LABEL }];
  return cleanedCopyIdsOf(media).map((id, index) => ({
    id,
    label: index === 0 ? CLEANED_COPY_LABEL : `${CLEANED_COPY_LABEL} ${index + 1}`
  }));
}

export function withCopiesBesideOriginals<T extends Pick<MediaFile, "id" | "derivedFromId">>(items: readonly T[]): T[] {
  const present = new Set(items.map((item) => item.id));
  const copiesOf = new Map<string, T[]>();
  const parentOf = (item: T): string | null => {
    const parent = item.derivedFromId;
    return parent && parent !== item.id && present.has(parent) ? parent : null;
  };
  for (const item of items) {
    const parent = parentOf(item);
    if (parent === null) continue;
    const list = copiesOf.get(parent);
    if (list) list.push(item);
    else copiesOf.set(parent, [item]);
  }
  const placed = new Set<string>();
  const ordered: T[] = [];
  const place = (item: T) => {
    if (placed.has(item.id)) return;
    placed.add(item.id);
    ordered.push(item);
    for (const copy of copiesOf.get(item.id) ?? []) place(copy);
  };
  for (const item of items) if (parentOf(item) === null) place(item);
  for (const item of items) place(item);
  return ordered;
}
