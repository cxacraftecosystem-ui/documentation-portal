"use client";

import { useCallback, useEffect, useState } from "react";

import { CleanedCopyChips } from "@/components/media/CleanedCopyChips";
import { MediaLightbox, MediaPreviewTile, loadMediaPreview, mediaPreview, type PreviewMedia } from "@/components/media/MediaLightbox";
import { TranscriptBlock } from "@/components/media/TranscriptBlock";
import { MediaRejectAction } from "@/components/review/MediaReview";
import { ApiError, apiFetch, listResource } from "@/lib/api";
import { withCopiesBesideOriginals } from "@/lib/cleanPhoto";
import { formatDateTime } from "@/lib/format";
import type { MediaFile } from "@/lib/types";
import { useConfirm } from "@/components/dialogs";
import { useAdminView } from "@/components/AdminViewProvider";

const IN_FLIGHT_TRANSCRIPT = new Set(["QUEUED", "PROCESSING", "PENDING", "RUNNING"]);

export function ExistingMedia({
  linkedRecordType,
  linkedRecordId,
  title = "Previously uploaded media",
  readOnly = false
}: {
  linkedRecordType: string;
  linkedRecordId: string;
  title?: string;
  readOnly?: boolean;
}) {
  const [items, setItems] = useState<MediaFile[] | null>(null);
  const { canDeleteRecords } = useAdminView();
  const mayRemove = !readOnly && canDeleteRecords;
  const [active, setActive] = useState<PreviewMedia | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [removingId, setRemovingId] = useState<string | null>(null);

  const confirm = useConfirm();
  async function removeMedia(media: MediaFile) {
    const ok = await confirm({
      title: "Remove this file?",
      body: `Remove "${media.caption || media.originalFilename}"?`,
      note: "This can’t be undone.",
      confirmLabel: "Remove file",
      tone: "danger"
    });
    if (!ok) return;
    setError(null);
    setRemovingId(media.id);
    try {
      await apiFetch(`/media/${media.id}`, { method: "DELETE" });
      setItems((current) => (current ? current.filter((m) => m.id !== media.id) : current));
      setActive((current) => (current && current.key === media.id ? null : current));
    } catch (err) {
      setError(err instanceof ApiError ? err.message : "Unable to remove this media file.");
    } finally {
      setRemovingId(null);
    }
  }

  const refresh = useCallback(async () => {
    try {
      const result = await listResource<MediaFile>("/media", { linkedRecordType, linkedRecordId, pageSize: 100 });
      setItems(result.items);
    } catch {
      setItems((current) => current ?? []);
    }
  }, [linkedRecordType, linkedRecordId]);

  useEffect(() => {
    setItems(null);
    refresh();
  }, [refresh]);

  const anyTranscriptInFlight = (items ?? []).some(
    (media) => (media.mediaType === "AUDIO" || media.mediaType === "VIDEO") && IN_FLIGHT_TRANSCRIPT.has((media.transcriptStatus ?? "").toUpperCase())
  );

  useEffect(() => {
    if (!anyTranscriptInFlight) return;
    const timer = window.setInterval(() => {
      refresh();
    }, 15000);
    return () => window.clearInterval(timer);
  }, [anyTranscriptInFlight, refresh]);

  if (items === null) return <p className="text-sm text-ink-muted">Loading attached media…</p>;
  if (items.length === 0) return <p className="text-sm text-ink-muted">No media attached to this record yet.</p>;

  return (
    <section className="grid gap-3 rounded-lg border border-line-200 bg-field-100 p-4">
      <div>
        <h3 className="font-display font-bold text-lg text-ink">{title}</h3>
        <p className="mt-1 text-sm text-ink-muted">
          {items.length} file{items.length === 1 ? "" : "s"} attached. Audio transcripts appear once processing finishes.
          {mayRemove ? " Use the ✕ on a file to remove it." : " Open a file to see it full size or download it."}
        </p>
        {error ? <p className="mt-1 text-sm text-red-700">{error}</p> : null}
      </div>
      <div className="grid gap-3">
        {withCopiesBesideOriginals(items).map((media) => {
          const preview = mediaPreview(media);
          return (
            <div key={media.id} className="grid gap-2 rounded-md border border-line-200 bg-field-50 p-2 sm:grid-cols-[200px_1fr] sm:items-start">
              <MediaPreviewTile
                item={preview}
                onOpen={() => setActive(preview)}
                onRemove={!mayRemove || removingId === media.id ? undefined : () => removeMedia(media)}
                removeLabel="Remove"
              />
              <div className="min-w-0">
                <div className="truncate text-sm font-medium text-ink" title={media.originalFilename}>
                  {media.caption || media.originalFilename}
                </div>
                <div className="text-xs text-ink-muted">
                  Uploaded by {media.uploadedBy?.name ?? "Unknown"} · {formatDateTime(media.createdAt)}
                </div>
                <CleanedCopyChips
                  media={media}
                  className="mt-1"
                  onOpen={(id) => void loadMediaPreview(id, items).then((next) => next && setActive(next))}
                />
                <TranscriptBlock media={media} readOnly={readOnly} />
                {readOnly ? <MediaRejectAction mediaId={media.id} label={media.caption || media.originalFilename} /> : null}
              </div>
            </div>
          );
        })}
      </div>
      {active ? <MediaLightbox item={active} onClose={() => setActive(null)} onMediaChanged={() => void refresh()} /> : null}
    </section>
  );
}
