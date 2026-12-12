import { existsSync, readFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";

import { expect, test } from "@playwright/test";
import * as ts from "typescript";

import {
  CLEANED_COPY_LABEL,
  ORIGINAL_LABEL,
  canCleanPhoto,
  cleanDerivation,
  cleanedCopyOutboxBatch,
  cleanedCopyUpload,
  hasCleanedCopy,
  isCleanedCopy,
  relatedMediaLinks,
  withCopiesBesideOriginals
} from "@/lib/cleanPhoto";
import { learnedDenoiseMounted } from "@/components/trace/learnedModels";
import { isCleanCancelled, loadCleanPhoto, type CleanPhotoEngineReport } from "@/lib/cleanPhotoEngine";

const FRONTEND = join(__dirname, "..");

const REPORT: CleanPhotoEngineReport = {
  method: "CLEAN_PHOTO",
  engineVersion: "1.1.0",
  params: { mode: "AUTO", strength: 1, deblock: true, evenLighting: false, appliedMode: "BILATERAL", effectiveSigma: 6.5 },
  sigmaY_before: 6.5,
  sigmaY_after: 1.25,
  sigmaCb: 2,
  sigmaCr: 1.5,
  blockiness: 1.1,
  deblocked: false,
  flattened: false,
  width: 4032,
  height: 3024
};

test("the engine seam is one lazy door to the client, memoised, with a callable engine and its lighting flag", async () => {
  const seam = readFileSync(join(FRONTEND, "lib", "cleanPhotoEngine.ts"), "utf8");
  expect(seam).toContain('await import("@/lib/trace/cleanPhotoClient")');
  const engine = await loadCleanPhoto();
  if (engine !== null) {
    expect(typeof engine.cleanPhotoFile).toBe("function");
    expect(typeof engine.evenLighting).toBe("boolean");
  }
  expect(loadCleanPhoto()).toBe(loadCleanPhoto());

  const cancelled = new Error("The trace was cancelled.");
  cancelled.name = "TraceCancelledError";
  expect(isCleanCancelled(cancelled)).toBe(true);
  const aborted = new Error("aborted");
  aborted.name = "AbortError";
  expect(isCleanCancelled(aborted)).toBe(true);
  const refused = new Error("Too large.");
  refused.name = "TraceRefusedError";
  expect(isCleanCancelled(refused)).toBe(false);
  expect(isCleanCancelled("TraceCancelledError")).toBe(false);
});

test("the viewer offers Clean photo on every cleanable image, and Even out lighting only when the engine applies it", () => {
  const lightbox = readFileSync(join(FRONTEND, "components", "media", "MediaLightbox.tsx"), "utf8");
  expect(lightbox).toContain("const showClean = cleanable && !cleaning;");
  expect(lightbox).toContain("const ready = engine ?? (await ensure());");
  const panel = readFileSync(join(FRONTEND, "components", "media", "CleanPhotoPanel.tsx"), "utf8");
  expect(panel).toContain("{engine.evenLighting ? (");
  expect(panel).toContain("const evenOut = engine.evenLighting && evenLighting;");
});

test("only an uploaded, original, raster image offers Clean photo", () => {
  const base = { id: "m1", mediaType: "IMAGE" as const, mimeType: "image/jpeg", url: "https://x/y.jpg" };
  expect(canCleanPhoto(base)).toBe(true);
  expect(canCleanPhoto({ ...base, id: null })).toBe(false);
  expect(canCleanPhoto({ ...base, url: null })).toBe(false);
  expect(canCleanPhoto({ ...base, mediaType: "VIDEO" })).toBe(false);
  expect(canCleanPhoto({ ...base, mimeType: "image/svg+xml" })).toBe(false);
  expect(canCleanPhoto({ ...base, derivedFromId: "m0" })).toBe(false);
});

test("a copy is labelled and links to its original; an original links to each copy", () => {
  expect(isCleanedCopy({ derivedFromId: "a" })).toBe(true);
  expect(isCleanedCopy({ derivedFromId: "" })).toBe(false);
  expect(isCleanedCopy({})).toBe(false);
  expect(hasCleanedCopy({ derivedCopyIds: ["b"] })).toBe(true);
  expect(hasCleanedCopy({ derivedCopyIds: [] })).toBe(false);
  expect(hasCleanedCopy({ derivedCopyIds: null })).toBe(false);

  expect(CLEANED_COPY_LABEL).toBe("Cleaned copy");
  expect(relatedMediaLinks({ derivedFromId: "orig" })).toEqual([{ id: "orig", label: ORIGINAL_LABEL }]);
  expect(relatedMediaLinks({ derivedCopyIds: ["c2", "c1"] })).toEqual([
    { id: "c2", label: "Cleaned copy" },
    { id: "c1", label: "Cleaned copy 2" }
  ]);
  expect(relatedMediaLinks({})).toEqual([]);
});

test("each copy sits right after its original, newest first, and a lone copy keeps its place", () => {
  const rows = [
    { id: "c2", derivedFromId: "o1" },
    { id: "x" },
    { id: "c1", derivedFromId: "o1" },
    { id: "lone", derivedFromId: "gone" },
    { id: "o1" },
    { id: "o2" }
  ];
  expect(withCopiesBesideOriginals(rows).map((row) => row.id)).toEqual(["x", "lone", "o1", "c2", "c1", "o2"]);

  const loop = [
    { id: "a", derivedFromId: "b" },
    { id: "b", derivedFromId: "a" }
  ];
  expect(withCopiesBesideOriginals(loop).map((row) => row.id).sort()).toEqual(["a", "b"]);
  expect(withCopiesBesideOriginals([])).toEqual([]);
});

test("Save sends the original's id and the engine's report as the provenance, online or through the outbox", () => {
  const derivation = cleanDerivation(REPORT);
  expect(derivation).toEqual(REPORT);
  expect(derivation).not.toBe(REPORT);
  expect(derivation.params).not.toBe(REPORT.params);
  expect(JSON.parse(JSON.stringify(derivation))).toEqual(REPORT);

  const file = new File([new Uint8Array([1])], "copy.jpg", { type: "image/jpeg" });
  const upload = cleanedCopyUpload(
    { id: "orig-1", linkedRecordType: "artisan", linkedRecordId: "art-9", caption: "  Block  " },
    file,
    derivation
  );
  expect(upload).toEqual({
    file,
    linkedRecordType: "artisan",
    linkedRecordId: "art-9",
    caption: "Block",
    derivedFromId: "orig-1",
    derivation
  });
  expect(cleanedCopyOutboxBatch(upload)).toEqual({
    files: [file],
    linkedRecordType: "artisan",
    linkedRecordId: "art-9",
    caption: "Block",
    derivedFromId: "orig-1",
    derivation
  });

  const bare = cleanedCopyUpload({ id: "orig-2" }, file, derivation);
  expect(bare.linkedRecordType).toBe("media");
  expect(bare.linkedRecordId).toBeNull();
  expect("caption" in bare).toBe(false);
});

test("the upload body and the outbox drain both carry derivedFromId and derivation", () => {
  const media = readFileSync(join(FRONTEND, "lib", "media.ts"), "utf8");
  expect(media).toContain("derivedFromId: params.derivedFromId, derivation: params.derivation ?? null");
  const offline = readFileSync(join(FRONTEND, "lib", "offline.ts"), "utf8");
  expect(offline).toContain("derivedFromId: batch.derivedFromId");
  expect(offline).toContain("derivation: batch.derivation");
});

const ENGINE_SIDE = [
  "@/lib/trace/engine",
  "@/lib/trace/traceClient",
  "@/lib/trace/cleanPhotoClient",
  "@/lib/trace/worker",
  "@/lib/trace/spawnTraceWorker",
  "@/lib/trace/imageEditClient"
];
const ALLOWED = new Set(["@/lib/trace/engine/spec.generated", "@/lib/trace/engine/decodeLimits"]);

function resolveImport(from: string, specifier: string): string | null {
  const base = specifier.startsWith("@/")
    ? join(FRONTEND, specifier.slice(2))
    : specifier.startsWith(".")
      ? resolve(dirname(from), specifier)
      : null;
  if (base === null) return null;
  for (const candidate of [`${base}.ts`, `${base}.tsx`, join(base, "index.ts"), join(base, "index.tsx")]) {
    if (existsSync(candidate)) return candidate;
  }
  return null;
}

function valueImports(file: string): string[] {
  const parsed = ts.createSourceFile(file, readFileSync(file, "utf8"), ts.ScriptTarget.ES2020, true);
  const found: string[] = [];
  for (const statement of parsed.statements) {
    const isImport = ts.isImportDeclaration(statement);
    const isReExport = ts.isExportDeclaration(statement) && statement.moduleSpecifier !== undefined;
    if (!isImport && !isReExport) continue;
    if (isImport) {
      const clause = statement.importClause;
      if (clause?.isTypeOnly === true) continue;
      if (
        clause?.name === undefined &&
        clause?.namedBindings !== undefined &&
        ts.isNamedImports(clause.namedBindings) &&
        clause.namedBindings.elements.every((element) => element.isTypeOnly)
      ) {
        continue;
      }
    } else if ((statement as ts.ExportDeclaration).isTypeOnly) {
      continue;
    }
    found.push((statement.moduleSpecifier as ts.StringLiteral).text);
  }
  return found;
}

function toAlias(file: string): string {
  return `@/${file.slice(FRONTEND.length + 1).replace(/\\/g, "/").replace(/\.(ts|tsx)$/, "")}`;
}

test("nothing the media viewer bundles imports the engine or its worker at the top level", () => {
  const entry = join(FRONTEND, "components", "media", "MediaLightbox.tsx");
  const seen = new Set<string>();
  const queue = [entry];
  const offenders: string[] = [];
  while (queue.length > 0) {
    const file = queue.pop() as string;
    if (seen.has(file)) continue;
    seen.add(file);
    for (const specifier of valueImports(file)) {
      const target = resolveImport(file, specifier);
      const alias = target === null ? specifier : toAlias(target);
      if (!ALLOWED.has(alias) && ENGINE_SIDE.some((prefix) => alias === prefix || alias.startsWith(`${prefix}/`))) {
        offenders.push(`${toAlias(file)} → ${alias}`);
      }
      if (target !== null) queue.push(target);
    }
  }
  const names = [...seen].map(toAlias);
  expect(names).toContain("@/components/media/CleanPhotoPanel");
  expect(names).toContain("@/lib/cleanPhotoEngine");
  expect(offenders).toEqual([]);
});

test("Learned denoise is mounted beside Even out lighting, off until chosen, and draws nothing when the spec withdraws it", () => {
  expect(learnedDenoiseMounted()).toBe(true);
  expect(learnedDenoiseMounted(false)).toBe(false);
  const panel = readFileSync(join(FRONTEND, "components", "media", "CleanPhotoPanel.tsx"), "utf8");
  const lighting = panel.indexOf("label={EVEN_OUT_LIGHTING_LABEL}");
  const option = panel.indexOf("<LearnedDenoiseOption");
  expect(lighting).toBeGreaterThan(-1);
  expect(option).toBeGreaterThan(lighting);
  expect(panel).toContain("const learnedMounted = learnedDenoiseMounted();");
  expect(panel).toContain("const [learned, setLearned] = useState(false);");
  expect(panel).toMatch(/\{learnedMounted \? \(\s*<LearnedDenoiseOption/);
  expect(panel).toContain("if (!learnedMounted || beforeUrl === null) return;");
  expect(panel).toContain("const runLearned = learnedMounted && learned && learnedOffered;");
  const optionSource = readFileSync(join(FRONTEND, "components", "media", "LearnedDenoiseOption.tsx"), "utf8");
  expect(optionSource).toContain("if (model.offer === null) return null;");
});

test("a learned clean keeps its model record in the copy's provenance settings", () => {
  const base = { method: "CLEAN_PHOTO" as const, engineVersion: "1.7.1", params: { mode: "AUTO" } };
  const record = { method: "NAFNET_SIDD_WIDTH32", modelId: "nafnet-sidd-width32-opset17" };
  const learned = cleanDerivation({ ...base, learnedDenoise: record } as unknown as Parameters<typeof cleanDerivation>[0]);
  expect((learned.params as Record<string, unknown>).learnedDenoise).toEqual(record);
  expect(learned).not.toHaveProperty("learnedDenoise");
  expect((cleanDerivation(base as unknown as Parameters<typeof cleanDerivation>[0]).params as Record<string, unknown>).learnedDenoise).toBeUndefined();
});
