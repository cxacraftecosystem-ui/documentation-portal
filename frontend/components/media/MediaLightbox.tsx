"use client";

import { ProgressBar } from "@/components/ui/ProgressBar";
import { Download, ExternalLink, FileText, Headphones, Image as ImageIcon, ImageOff, Loader2, Maximize2, Sparkles, Video, X } from "lucide-react";
import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";

import { useMediaUrl } from "@/components/hooks/useMediaUrl";
import { Markdown } from "@/components/Markdown";
import { DownloadMediaButton } from "@/components/media/DownloadMediaButton";
import { TranscriptInsights } from "@/components/media/TranscriptInsights";
import { MediaActionButton } from "@/components/media/MediaActionButton";
import { CleanedCopyChips } from "@/components/media/CleanedCopyChips";
import { CleanPhotoPanel, type CleanSaved } from "@/components/media/CleanPhotoPanel";
import { AudioPlayer } from "@/components/ui/AudioPlayer";
import { bytes } from "@/lib/format";
import { apiFetch } from "@/lib/api";
import { CLEANED_COPY_QUEUED, CLEANED_COPY_SAVED, CLEAN_PHOTO_LABEL, CLEAN_PHOTO_UNAVAILABLE, canCleanPhoto } from "@/lib/cleanPhoto";
import { loadCleanPhoto, type CleanPhotoEngine } from "@/lib/cleanPhotoEngine";
import { downloadUploadedMedia } from "@/lib/localMediaDownload";
import type { MediaFile, MediaType } from "@/lib/types";
import { mediaFileMissing } from "@/lib/mediaUrlRefresh";

export type PreviewMedia = {
  key: string;
  id?: string | null;
  name: string;
  mediaType: MediaType;
  mimeType?: string | null;
  sizeBytes?: number | string | null;
  url?: string | null;
  caption?: string | null;
  transcriptStatus?: string | null;
  transcriptText?: string | null;
  transcriptError?: string | null;
  linkedRecordType?: string | null;
  linkedRecordId?: string | null;
  recordedAt?: string | null;
  createdAt?: string | null;
  derivedFromId?: string | null;
  derivedCopyIds?: string[] | null;
};

export function mediaPreview(media: MediaFile): PreviewMedia {
  return {
    key: media.id,
    id: media.id,
    name: media.originalFilename,
    mediaType: media.mediaType,
    mimeType: media.mimeType,
    sizeBytes: media.sizeBytes,
    url: media.url,
    caption: media.caption,
    transcriptStatus: media.transcriptStatus,
    transcriptText: media.transcriptText,
    transcriptError: media.transcriptError,
    linkedRecordType: media.linkedRecordType,
    linkedRecordId: media.linkedRecordId,
    recordedAt: media.recordedAt,
    createdAt: media.createdAt,
    derivedFromId: media.derivedFromId ?? null,
    derivedCopyIds: media.derivedCopyIds ?? null
  };
}

export async function loadMediaPreview(id: string, known: readonly MediaFile[] = []): Promise<PreviewMedia | null> {
  const local = known.find((media) => media.id === id);
  if (local) return mediaPreview(local);
  try {
    return mediaPreview(await apiFetch<MediaFile>(`/media/${encodeURIComponent(id)}`));
  } catch {
    return null;
  }
}

function useCleanPhotoEngine(wanted: boolean): { engine: CleanPhotoEngine | null; ensure: () => Promise<CleanPhotoEngine | null> } {
  const [engine, setEngine] = useState<CleanPhotoEngine | null>(null);
  useEffect(() => {
    if (!wanted) return;
    let cancelled = false;
    void loadCleanPhoto().then((loaded) => {
      if (!cancelled) setEngine(loaded);
    });
    return () => {
      cancelled = true;
    };
  }, [wanted]);
  const ensure = useCallback(async () => {
    const loaded = await loadCleanPhoto();
    if (loaded !== null) setEngine(loaded);
    return loaded;
  }, []);
  return { engine, ensure };
}

export function resolvePreviewKind(item: Pick<PreviewMedia, "mediaType" | "mimeType" | "name">): MediaType {
  if (item.mediaType === "IMAGE" || item.mediaType === "VIDEO" || item.mediaType === "AUDIO" || item.mediaType === "PDF") {
    return item.mediaType;
  }
  const mime = (item.mimeType ?? "").toLowerCase();
  if (mime.startsWith("image/")) return "IMAGE";
  if (mime.startsWith("video/")) return "VIDEO";
  if (mime.startsWith("audio/")) return "AUDIO";
  if (mime === "application/pdf" || item.name.toLowerCase().endsWith(".pdf")) return "PDF";
  return item.mediaType || "DOCUMENT";
}

function LightboxTranscript({ item }: { item: PreviewMedia }) {
  if (resolvePreviewKind(item) !== "AUDIO" && resolvePreviewKind(item) !== "VIDEO") return null;
  const status = (item.transcriptStatus ?? "").toUpperCase();
  const text = item.transcriptText?.trim();
  if (text) {
    return (
      <div className="rounded-md border border-line-200 bg-field-50 p-3">
        <div className="mb-1 text-xs font-semibold uppercase tracking-wide text-ink-500">Transcript</div>
        <Markdown text={text} />
        {item.id && status === "COMPLETED" ? <TranscriptInsights mediaId={item.id} readOnly /> : null}
      </div>
    );
  }
  if (!status && !item.id) return null;
  if (["QUEUED", "PROCESSING", "PENDING", "RUNNING"].includes(status) || !status) {
    return (
      <div className="flex items-center gap-2 rounded-md border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-800">
        <Loader2 className="h-4 w-4 animate-spin" aria-hidden />
        <span>Transcribing…</span>
      </div>
    );
  }
  if (["COMPLETED", "EMPTY", "DONE"].includes(status)) {
    return <div className="rounded-md border border-line-200 bg-field-50 px-3 py-2 text-sm text-ink-muted">Transcript completed — no speech detected.</div>;
  }
  return (
    <div className="rounded-md border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-700">
      Transcript {status.toLowerCase()}
      {item.transcriptError ? `: ${item.transcriptError}` : "."}
    </div>
  );
}

function mediaLabel(item: PreviewMedia) {
  return [item.mediaType, item.sizeBytes ? bytes(item.sizeBytes) : null, item.mimeType].filter(Boolean).join(" - ");
}

function iconForType(type: MediaType) {
  if (type === "IMAGE") return <ImageIcon className="h-5 w-5" aria-hidden />;
  if (type === "VIDEO") return <Video className="h-5 w-5" aria-hidden />;
  if (type === "AUDIO") return <Headphones className="h-5 w-5" aria-hidden />;
  return <FileText className="h-5 w-5" aria-hidden />;
}

export function MediaPreviewTile({
  item: given,
  onOpen,
  action,
  onRemove,
  removeLabel = "Discard",
  progress = null,
  failed = false,
  statusLabel = null,
  onRetry,
  downloadFile = null
}: {
  item: PreviewMedia;
  onOpen: () => void;
  action?: ReactNode;
  onRemove?: () => void;
  removeLabel?: string;
  progress?: number | null;
  failed?: boolean;
  statusLabel?: ReactNode;
  onRetry?: () => void;
  downloadFile?: Blob | null;
}) {
  const { src, onError, failed: loadFailed } = useMediaUrl(given);
  const fileMissing = loadFailed && mediaFileMissing(given?.id);
  const item = { ...given, url: src ?? given.url };
  const kind = resolvePreviewKind(item);
  const percent = progress === null ? null : Math.round(Math.min(1, Math.max(0, progress)) * 100);
  return (
    <div
      className="group relative grid cursor-pointer gap-2 rounded-md border border-line-200 bg-field-50 p-2 transition hover:border-purple-300"
      onClick={onOpen}
    >
      {onRemove ? (
        <button
          type="button"
          onClick={(event) => {
            event.stopPropagation();
            onRemove();
          }}
          aria-label={`${removeLabel} ${item.name}`}
          title={`${removeLabel} ${item.name}`}
          className="absolute right-1.5 top-1.5 z-10 grid h-7 w-7 place-items-center rounded-full bg-black/70 text-white shadow-sm transition hover:bg-black/85 focus-visible:outline-hidden focus-visible:ring-2 focus-visible:ring-white"
        >
          <X className="h-4 w-4" aria-hidden />
        </button>
      ) : null}
      <button
        type="button"
        className="relative grid aspect-4/3 w-full place-items-center overflow-hidden rounded-md bg-field-100 text-left text-ink-muted focus-visible:outline-hidden focus-visible:ring-2 focus-visible:ring-field-600"
        onClick={(event) => {
          event.stopPropagation();
          onOpen();
        }}
        aria-label={`Open preview for ${item.name}`}
      >
        {(kind === "IMAGE" || kind === "VIDEO") && item.url && loadFailed ? (
          <div className="grid gap-2 text-center" data-testid="media-tile-failed">
            <div className="mx-auto rounded-full bg-card p-3 text-ink-500 shadow-sm">
              <ImageOff className="h-5 w-5" aria-hidden />
            </div>
            <span className="text-xs font-semibold">{fileMissing ? "File missing" : "Couldn’t load"}</span>
          </div>
        ) : kind === "IMAGE" && item.url ? (
          // eslint-disable-next-line @next/next/no-img-element
          <img src={item.url} onError={onError} alt={item.caption || item.name} className="h-full w-full object-cover" loading="lazy" />
        ) : kind === "VIDEO" && item.url ? (
          <video src={item.url} onError={onError} className="h-full w-full object-cover" muted playsInline />
        ) : kind === "AUDIO" ? (
          <div className="grid gap-2 text-center">
            <div className="mx-auto rounded-full bg-card p-3 text-field-700 dark:text-purple-300 shadow-sm">{iconForType(kind)}</div>
            <span className="text-xs font-semibold">Audio clip</span>
          </div>
        ) : (
          <div className="grid gap-2 text-center">
            <div className="mx-auto rounded-full bg-card p-3 text-field-700 dark:text-purple-300 shadow-sm">{iconForType(kind)}</div>
            <span className="text-xs font-semibold">{kind === "PDF" ? "PDF document" : "Document"}</span>
          </div>
        )}
        <span className="absolute bottom-2 right-2 rounded-full bg-card/95 p-1 text-ink shadow-sm">
          <Maximize2 className="h-3.5 w-3.5" aria-hidden />
        </span>
      </button>
      <div className="min-w-0">
        <div className="truncate text-sm font-medium text-ink" title={item.name}>{item.name}</div>
        <div className="truncate text-xs text-ink-muted">{mediaLabel(item)}</div>
      </div>
      {percent !== null && !failed ? (
        <ProgressBar percent={percent} aria-hidden fillClassName="transition-all" />
      ) : null}
      {statusLabel ? (
        <span className={`text-xs leading-4 ${failed ? "font-medium text-red-800 dark:text-red-300" : "text-ink-muted"}`}>{statusLabel}</span>
      ) : null}
      {(failed && onRetry) || downloadFile ? (
        <div className="flex flex-wrap gap-1.5" onClick={(event) => event.stopPropagation()}>
          {failed && onRetry ? (
            <MediaActionButton kind="retry" label={`Retry uploading ${item.name}`} onClick={onRetry} className="min-w-28 flex-1" />
          ) : null}
          {downloadFile ? (
            <DownloadMediaButton file={downloadFile} name={item.name} mimeType={item.mimeType} className="min-w-28 flex-1" />
          ) : null}
        </div>
      ) : null}
      {action ? <div onClick={(event) => event.stopPropagation()}>{action}</div> : null}
    </div>
  );
}

export function MediaLightbox({
  item: initial,
  onClose,
  onMediaChanged
}: {
  item: PreviewMedia;
  onClose: () => void;
  onMediaChanged?: () => void;
}) {
  const [given, setGiven] = useState<PreviewMedia>(initial);
  const [cleaning, setCleaning] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  useEffect(() => {
    setGiven(initial);
    setCleaning(false);
    setNotice(null);
  }, [initial]);
  const { src, onError, failed: loadFailed } = useMediaUrl(given);
  const fileMissing = loadFailed && mediaFileMissing(given?.id);
  const item = { ...given, url: src ?? given.url };
  const downOnBackdrop = useRef(false);
  const kind = resolvePreviewKind(item);
  const cleanable = canCleanPhoto(item) && !loadFailed;
  const { engine, ensure } = useCleanPhotoEngine(cleanable);
  const showClean = cleanable && !cleaning;

  async function startClean() {
    setNotice(null);
    const ready = engine ?? (await ensure());
    if (ready === null) {
      setNotice(CLEAN_PHOTO_UNAVAILABLE);
      return;
    }
    setCleaning(true);
  }

  async function openRelated(id: string) {
    const next = await loadMediaPreview(id);
    if (next === null) return;
    setCleaning(false);
    setNotice(null);
    setGiven(next);
  }

  function cleanSaved(saved: CleanSaved) {
    setCleaning(false);
    onMediaChanged?.();
    if (saved.queued) {
      setNotice(CLEANED_COPY_QUEUED);
      return;
    }
    setNotice(CLEANED_COPY_SAVED);
    setGiven(mediaPreview(saved.media));
  }

  useEffect(() => {
    function onKey(event: KeyboardEvent) {
      if (event.key === "Escape") onClose();
    }
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  return (
    <div
      className="fixed inset-0 z-50 grid place-items-center bg-black/70 p-4"
      role="dialog"
      aria-modal="true"
      aria-label={`Preview ${item.name}`}
      onMouseDown={(event) => {
        downOnBackdrop.current = event.target === event.currentTarget;
      }}
      onClick={(event) => {
        if (downOnBackdrop.current && event.target === event.currentTarget) onClose();
      }}
    >
      <div
        className="grid max-h-[92vh] w-full max-w-5xl grid-cols-[minmax(0,1fr)] gap-3 overflow-hidden rounded-lg bg-field-50 p-4 shadow-2xl"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-0 flex-1 basis-64">
            <h2 className="truncate font-display font-bold text-2xl text-ink">{item.caption || item.name}</h2>
            <p className="text-sm text-ink-muted">{mediaLabel(item)}</p>
            <CleanedCopyChips media={item} onOpen={(id) => void openRelated(id)} className="mt-1.5" />
          </div>
          <div className="flex flex-wrap items-center justify-end gap-2">
            {showClean ? (
              <button type="button" className="field-button-secondary" onClick={() => void startClean()}>
                <Sparkles className="h-4 w-4" aria-hidden />
                {CLEAN_PHOTO_LABEL}
              </button>
            ) : null}
            {item.url ? (
              <MediaActionButton
                kind="download"
                label={`Download ${item.name}`}
                onClick={() => void downloadUploadedMedia(item.url as string, item.name, item.mimeType)}
              />
            ) : null}
            {item.url ? (
              <a className="field-button-secondary" href={item.url} target="_blank" rel="noreferrer">
                <ExternalLink className="h-4 w-4" aria-hidden />
                Open
              </a>
            ) : null}
            <button type="button" className="field-button-secondary" onClick={onClose} aria-label="Close preview">
              <X className="h-4 w-4" aria-hidden />
            </button>
          </div>
        </div>
        {notice ? (
          <p role="status" className="text-sm text-ink-muted">
            {notice}
          </p>
        ) : null}
        <div className="grid max-h-[74vh] place-items-center overflow-auto rounded-md bg-card p-3">
          {cleaning && engine !== null && item.id && item.url ? (
            <CleanPhotoPanel
              engine={engine}
              original={{
                id: item.id,
                linkedRecordType: item.linkedRecordType,
                linkedRecordId: item.linkedRecordId,
                recordedAt: item.recordedAt,
                createdAt: item.createdAt,
                caption: item.caption
              }}
              name={item.caption || item.name}
              src={item.url}
              onCancel={() => setCleaning(false)}
              onSaved={cleanSaved}
            />
          ) : item.url && loadFailed ? (
            <div role="status" className="grid gap-3 text-center text-ink-muted" data-testid="media-lightbox-failed">
              <ImageOff className="mx-auto h-6 w-6" aria-hidden />
              <p>{fileMissing ? "File missing. Ask an admin to upload it again." : "This file couldn’t be loaded."}</p>
            </div>
          ) : kind === "IMAGE" && item.url ? (
            // eslint-disable-next-line @next/next/no-img-element
            <img src={item.url} onError={onError} alt={item.caption || item.name} className="max-h-[70vh] max-w-full rounded-md object-contain" />
          ) : kind === "VIDEO" && item.url ? (
            <video src={item.url} onError={onError} controls className="max-h-[70vh] w-full rounded-md bg-black" />
          ) : kind === "AUDIO" && item.url ? (
            <AudioPlayer src={item.url} className="w-full" />
          ) : kind === "PDF" && item.url ? (
            <iframe src={item.url} onError={onError} title={item.name} className="h-[70vh] w-full rounded-md border border-line-200" />
          ) : item.url ? (
            <div className="grid w-full max-w-md justify-items-center gap-3 rounded-md border border-line-200 bg-field-50 p-6 text-center">
              <div className="rounded-full bg-card p-3 text-field-700 dark:text-purple-300 shadow-sm">{iconForType(kind)}</div>
              <div className="min-w-0 w-full">
                <div className="truncate text-sm font-medium text-ink" title={item.name}>{item.name}</div>
                <div className="text-xs text-ink-muted">{mediaLabel(item)}</div>
              </div>
              <p className="text-sm text-ink-muted">Download to view this file.</p>
              <div className="flex flex-wrap justify-center gap-2">
                <button type="button" className="field-button" onClick={() => void downloadUploadedMedia(item.url as string, item.name, item.mimeType)}>
                  <Download className="h-4 w-4" aria-hidden />
                  Download file
                </button>
                <a className="field-button-secondary" href={item.url} target="_blank" rel="noreferrer">
                  <ExternalLink className="h-4 w-4" aria-hidden />
                  Open in new tab
                </a>
              </div>
            </div>
          ) : (
            <div className="grid gap-3 text-center text-ink-muted">
              {iconForType(kind)}
              <p>No preview URL is available yet.</p>
            </div>
          )}
        </div>
        <LightboxTranscript item={item} />
      </div>
    </div>
  );
}
