import type { PhotoScale } from "@/lib/trace/engine/trueScale";

export type ScaledPhoto = Blob | string;

const byBlob = new WeakMap<Blob, PhotoScale>();
const bySignature = new Map<string, PhotoScale>();
const listeners = new Set<() => void>();
let version = 0;

export function photoSignature(photo: ScaledPhoto): string | null {
  if (typeof photo === "string") return photo.length > 0 ? `url:${photo}` : null;
  if (typeof File !== "undefined" && photo instanceof File) {
    return `file:${photo.name}:${photo.size}:${photo.lastModified}:${photo.type}`;
  }
  return null;
}

function changed(): void {
  version += 1;
  for (const listener of Array.from(listeners)) listener();
}

export function rememberPhotoScale(photo: ScaledPhoto, scale: PhotoScale): void {
  if (typeof photo !== "string") byBlob.set(photo, scale);
  const signature = photoSignature(photo);
  if (signature !== null) bySignature.set(signature, scale);
  changed();
}

export function forgetPhotoScale(photo: ScaledPhoto): void {
  if (typeof photo !== "string") byBlob.delete(photo);
  const signature = photoSignature(photo);
  if (signature !== null) bySignature.delete(signature);
  changed();
}

export function photoScaleFor(photo: ScaledPhoto | null | undefined): PhotoScale | null {
  if (photo === null || photo === undefined) return null;
  if (typeof photo !== "string") {
    const held = byBlob.get(photo);
    if (held !== undefined) return held;
  }
  const signature = photoSignature(photo);
  return signature === null ? null : (bySignature.get(signature) ?? null);
}

export function subscribePhotoScales(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

export function photoScaleVersion(): number {
  return version;
}
