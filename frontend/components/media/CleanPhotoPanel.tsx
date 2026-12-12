"use client";

import { Loader2 } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";

import { useAppReducedMotion } from "@/components/guide/useAppReducedMotion";
import { fetchImageBlob } from "@/components/trace/decodeToPixels";
import { TraceCompare } from "@/components/trace/TraceCompare";
import { ButtonRow } from "@/components/ui/ButtonRow";
import { Toggle } from "@/components/ui/Toggle";
import { apiErrorMessage } from "@/lib/api";
import {
  CLEANED_LABEL,
  CLEANING_LABEL,
  EVEN_OUT_LIGHTING_LABEL,
  ORIGINAL_LABEL,
  cleanDerivation,
  cleanedCopyOutboxBatch,
  cleanedCopyOutboxLabel,
  cleanedCopyUpload,
  type CleanOriginal
} from "@/lib/cleanPhoto";
import { isCleanCancelled, type CleanPhotoEngine, type CleanedPhoto } from "@/lib/cleanPhotoEngine";
import { cleanedCopyFile } from "@/lib/cleanPhotoName";
import { uploadMediaFile } from "@/lib/media";
import { queueMediaOnly, uploadFailureIsOffline } from "@/lib/offline";
import type { MediaFile } from "@/lib/types";

export type CleanSaved = { readonly media: MediaFile; readonly queued: false } | { readonly media: null; readonly queued: true };

type Phase = "loading" | "cleaning" | "ready" | "saving" | "failed";

const COMPARE_MAX_ZOOM = 4;

const CLEAN_FAILED = "The photo couldn’t be cleaned. Try again.";

export function CleanPhotoPanel({
  engine,
  original,
  name,
  src,
  onCancel,
  onSaved
}: {
  engine: CleanPhotoEngine;
  original: CleanOriginal;
  name: string;
  src: string;
  onCancel: () => void;
  onSaved: (saved: CleanSaved) => void;
}) {
  const reducedMotion = useAppReducedMotion();
  const [phase, setPhase] = useState<Phase>("loading");
  const [error, setError] = useState<string | null>(null);
  const [evenLighting, setEvenLighting] = useState(false);
  const [source, setSource] = useState<Blob | null>(null);
  const [beforeUrl, setBeforeUrl] = useState<string | null>(null);
  const [afterUrl, setAfterUrl] = useState<string | null>(null);
  const [cleaned, setCleaned] = useState<CleanedPhoto | null>(null);
  const abortRef = useRef<AbortController | null>(null);

  useEffect(() => {
    let cancelled = false;
    let objectUrl: string | null = null;
    setPhase("loading");
    setError(null);
    setSource(null);
    void fetchImageBlob(src).then((blob) => {
      if (cancelled) return;
      if (!(blob instanceof Blob)) {
        setError(blob.reason);
        setPhase("failed");
        return;
      }
      objectUrl = URL.createObjectURL(blob);
      setBeforeUrl(objectUrl);
      setSource(blob);
    });
    return () => {
      cancelled = true;
      if (objectUrl !== null) URL.revokeObjectURL(objectUrl);
    };
  }, [src]);

  useEffect(() => () => abortRef.current?.abort(), []);

  useEffect(() => {
    if (afterUrl === null) return;
    return () => URL.revokeObjectURL(afterUrl);
  }, [afterUrl]);

  const runClean = useCallback(
    async (photo: Blob, evenOut: boolean) => {
      abortRef.current?.abort();
      const controller = new AbortController();
      abortRef.current = controller;
      setPhase("cleaning");
      setError(null);
      try {
        const next = await engine.cleanPhotoFile(photo, { evenLighting: evenOut }, controller.signal);
        if (controller.signal.aborted) return;
        setCleaned(next);
        setAfterUrl(URL.createObjectURL(next.blob));
        setPhase("ready");
      } catch (err) {
        if (controller.signal.aborted || isCleanCancelled(err)) return;
        setError(err instanceof Error && err.message ? err.message : CLEAN_FAILED);
        setPhase("failed");
      }
    },
    [engine]
  );

  const evenOut = engine.evenLighting && evenLighting;

  useEffect(() => {
    if (source === null) return;
    void runClean(source, evenOut);
  }, [source, evenOut, runClean]);

  async function save() {
    if (cleaned === null) return;
    setPhase("saving");
    setError(null);
    const file = cleanedCopyFile(cleaned.blob, original);
    const upload = cleanedCopyUpload(original, file, cleanDerivation(cleaned.report));
    const queue = async () => {
      await queueMediaOnly({ label: cleanedCopyOutboxLabel(file), media: [cleanedCopyOutboxBatch(upload)] });
      onSaved({ media: null, queued: true });
    };
    try {
      if (typeof navigator !== "undefined" && navigator.onLine === false) {
        await queue();
        return;
      }
      const media = await uploadMediaFile({
        file: upload.file,
        linkedRecordType: upload.linkedRecordType,
        linkedRecordId: upload.linkedRecordId,
        caption: upload.caption,
        derivedFromId: upload.derivedFromId,
        derivation: upload.derivation
      });
      onSaved({ media, queued: false });
    } catch (err) {
      if (uploadFailureIsOffline(err)) {
        try {
          await queue();
          return;
        } catch {
        }
      }
      setError(apiErrorMessage(err, "The cleaned copy couldn’t be saved."));
      setPhase("ready");
    }
  }

  const busy = phase === "loading" || phase === "cleaning";
  const saving = phase === "saving";
  const aspect = cleaned !== null && cleaned.height > 0 ? cleaned.width / cleaned.height : null;

  return (
    <div className="grid w-full justify-items-center gap-3" aria-busy={busy || saving}>
      <div className="w-full" style={aspect === null ? undefined : { width: `min(100%, calc(60vh * ${aspect.toFixed(4)}))` }}>
        {beforeUrl !== null && afterUrl !== null ? (
          <TraceCompare
            beforeImage={{ src: beforeUrl, alt: `${name}, original` }}
            afterImage={{ src: afterUrl, alt: `${name}, cleaned` }}
            beforeLabel={ORIGINAL_LABEL}
            afterLabel={CLEANED_LABEL}
            aspectRatio={aspect ?? undefined}
            maxZoom={COMPARE_MAX_ZOOM}
            ariaLabel="Original and cleaned photo"
          />
        ) : beforeUrl !== null ? (
          // eslint-disable-next-line @next/next/no-img-element
          <img src={beforeUrl} alt={name} className="max-h-[60vh] w-full rounded-md object-contain" />
        ) : null}
      </div>
      {busy ? (
        <p role="status" className="flex items-center gap-2 text-sm text-ink-muted">
          <Loader2 className={reducedMotion ? "h-4 w-4" : "h-4 w-4 animate-spin"} aria-hidden />
          {CLEANING_LABEL}
        </p>
      ) : null}
      {error ? (
        <p role="alert" className="text-sm text-red-700 dark:text-red-300">
          {error}
        </p>
      ) : null}
      <div className="grid w-full gap-3 sm:flex sm:items-center sm:justify-between">
        {engine.evenLighting ? (
          <Toggle
            label={EVEN_OUT_LIGHTING_LABEL}
            checked={evenLighting}
            onChange={setEvenLighting}
            disabled={saving || phase === "loading"}
            busy={phase === "cleaning"}
          />
        ) : (
          <span aria-hidden />
        )}
        <ButtonRow align="end">
          <button type="button" className="field-button-secondary" onClick={onCancel} disabled={saving}>
            Cancel
          </button>
          {phase === "failed" && source !== null ? (
            <button type="button" className="field-button" onClick={() => void runClean(source, evenOut)}>
              Try again
            </button>
          ) : (
            <button type="button" className="field-button" onClick={() => void save()} disabled={cleaned === null || busy || saving}>
              {saving ? "Saving…" : "Save"}
            </button>
          )}
        </ButtonRow>
      </div>
    </div>
  );
}
