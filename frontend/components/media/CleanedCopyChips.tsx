"use client";

import { ArrowUpRight, Sparkles } from "lucide-react";

import { CLEANED_COPY_LABEL, isCleanedCopy, relatedMediaLinks } from "@/lib/cleanPhoto";
import { cn } from "@/lib/utils";

const CHIP =
  "inline-flex min-h-7 items-center gap-1 rounded-full border border-purple-200 bg-purple-50 px-2.5 py-0.5 text-xs font-semibold text-purple-800 dark:border-purple-700 dark:bg-purple-900 dark:text-purple-100";

const LINK =
  "transition hover:border-purple-400 focus-visible:outline-hidden focus-visible:ring-2 focus-visible:ring-purple-700 pointer-coarse:min-h-9 dark:hover:border-purple-400";

export function CleanedCopyChips({
  media,
  onOpen,
  className
}: {
  media: { derivedFromId?: string | null; derivedCopyIds?: readonly string[] | null };
  onOpen?: (id: string) => void;
  className?: string;
}) {
  const copy = isCleanedCopy(media);
  const links = relatedMediaLinks(media);
  if (!copy && links.length === 0) return null;
  return (
    <div className={cn("flex flex-wrap items-center gap-1.5", className)} data-row-ignore onClick={(event) => event.stopPropagation()}>
      {copy ? (
        <span className={CHIP} data-testid="cleaned-copy-badge">
          <Sparkles className="h-3.5 w-3.5" aria-hidden />
          {CLEANED_COPY_LABEL}
        </span>
      ) : null}
      {links.map((link) =>
        onOpen ? (
          <button key={link.id} type="button" className={cn(CHIP, LINK)} onClick={() => onOpen(link.id)}>
            {copy ? null : <Sparkles className="h-3.5 w-3.5" aria-hidden />}
            {link.label}
            <ArrowUpRight className="h-3.5 w-3.5" aria-hidden />
          </button>
        ) : copy ? null : (
          <span key={link.id} className={CHIP}>
            <Sparkles className="h-3.5 w-3.5" aria-hidden />
            {link.label}
          </span>
        )
      )}
    </div>
  );
}
