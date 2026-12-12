import { recordingFilename } from "@/lib/naming";

export const CLEANED_COPY_WHAT = "Cleaned-Photo";
export const CLEANED_COPY_EXTENSION = "jpg";
export const CLEANED_COPY_MIME = "image/jpeg";

const ENTITY_BY_LINK: Readonly<Record<string, string>> = {
  artisan: "Artisan",
  product: "Product",
  tool: "Tool",
  process: "Process",
  processstep: "Process",
  workshop: "Workshop",
  questionnaire: "Interview"
};

export function cleanedCopyEntity(linkedRecordType: string | null | undefined): string | null {
  return ENTITY_BY_LINK[(linkedRecordType ?? "").trim().toLowerCase()] ?? null;
}

export type CleanNameSource = {
  linkedRecordType?: string | null;
  recordedAt?: string | null;
  createdAt?: string | null;
};

export function cleanedCopyName(original: CleanNameSource, now: Date = new Date()): string {
  return recordingFilename(cleanedCopyEntity(original.linkedRecordType), CLEANED_COPY_EXTENSION, {
    capturedAt: original.recordedAt || original.createdAt || now,
    what: CLEANED_COPY_WHAT
  });
}

export function cleanedCopyFile(jpeg: ArrayBuffer | Blob, original: CleanNameSource, now: Date = new Date()): File {
  return new File([jpeg], cleanedCopyName(original, now), { type: CLEANED_COPY_MIME, lastModified: now.getTime() });
}
