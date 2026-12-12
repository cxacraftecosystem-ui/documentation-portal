import { expect, test } from "@playwright/test";

import { buildSvg } from "@/components/trace/geometryToSvg";
import { decodeSteps, traceFrameSteps, traceMmPerPx, traceWasRectified } from "@/components/trace/traceScale";
import { NOT_TO_SCALE, exportSizeLabel, scaleFromReference } from "@/lib/photoScale";
import { forgetPhotoScale, photoScaleFor, photoScaleVersion, rememberPhotoScale, subscribePhotoScales } from "@/lib/photoScaleMemory";
import { workingScale } from "@/lib/trace/engine/trueScale";

test.describe("scaleFromReference", () => {
  test("a reference gives millimetres per original photo pixel on the photo plane", () => {
    expect(scaleFromReference(400, 100)).toEqual({ mmPerPx: 0.25, plane: "PHOTO" });
    expect(scaleFromReference(812, 210)).toEqual({ mmPerPx: 210 / 812, plane: "PHOTO" });
  });

  test("a missing, zero, negative or non-finite reference gives no scale", () => {
    for (const [pixels, mm] of [
      [0, 100],
      [-5, 100],
      [400, 0],
      [400, -1],
      [Number.NaN, 100],
      [400, Number.POSITIVE_INFINITY],
      [Number.POSITIVE_INFINITY, 100]
    ]) {
      expect(scaleFromReference(pixels, mm)).toBeNull();
    }
  });
});

test.describe("exportSizeLabel", () => {
  test("a scale prints the physical size in millimetres", () => {
    expect(exportSizeLabel(840, 592, 0.25)).toBe("210 × 148 mm");
    expect(exportSizeLabel(30, 18, 0.25)).toBe("7.5 × 4.5 mm");
  });

  test("no scale says Not to scale", () => {
    expect(NOT_TO_SCALE).toBe("Not to scale");
    expect(exportSizeLabel(840, 592, null)).toBe(NOT_TO_SCALE);
    expect(exportSizeLabel(840, 592, 0)).toBe(NOT_TO_SCALE);
    expect(exportSizeLabel(840, 592, -0.25)).toBe(NOT_TO_SCALE);
    expect(exportSizeLabel(840, 592, Number.NaN)).toBe(NOT_TO_SCALE);
    expect(exportSizeLabel(0, 592, 0.25)).toBe(NOT_TO_SCALE);
  });
});

test.describe("the frame steps from the measured photo to the working pixels", () => {
  const photo = { width: 4096, height: 3072, sourceWidth: 8192, sourceHeight: 6144 };

  test("the decode downscale is a resize by the long-edge ratio, whatever the orientation", () => {
    expect(decodeSteps(photo)).toEqual([{ kind: "resize", factor: 0.5 }]);
    expect(decodeSteps({ width: 3072, height: 4096, sourceWidth: 8192, sourceHeight: 6144 })).toEqual([
      { kind: "resize", factor: 0.5 }
    ]);
    expect(decodeSteps({ width: 1200, height: 800, sourceWidth: 1200, sourceHeight: 800 })).toEqual([]);
  });

  test("decode, crop and the engine's rectification compose in order", () => {
    expect(traceFrameSteps(photo, true, true)).toEqual([
      { kind: "resize", factor: 0.5 },
      { kind: "crop" },
      { kind: "rectify" }
    ]);
  });

  test("a photo-plane scale doubles per working pixel after a half-size decode and survives a crop", () => {
    const scale = scaleFromReference(400, 100);
    expect(traceMmPerPx(scale, photo, false, { rectified: false })).toBeCloseTo(0.5, 12);
    expect(traceMmPerPx(scale, photo, true, { rectified: false })).toBeCloseTo(0.5, 12);
    expect(traceMmPerPx(scale, photo, false, { rectified: false })).toBe(
      workingScale(scale, traceFrameSteps(photo, false, false))
    );
  });

  test("the engine's rectification leaves a photo-plane scale meaningless", () => {
    const scale = scaleFromReference(400, 100);
    expect(traceMmPerPx(scale, photo, false, { rectified: true })).toBeNull();
    expect(traceMmPerPx(scale, photo, false, { appliedParams: { preprocess: { perspectiveCorrect: true } } })).toBeNull();
    expect(traceMmPerPx(null, photo, false, { rectified: false })).toBeNull();
  });

  test("an explicit rectified answer wins over the perspective setting", () => {
    expect(traceWasRectified({ rectified: false, appliedParams: { preprocess: { perspectiveCorrect: true } } })).toBe(false);
    expect(traceWasRectified({ appliedParams: { preprocess: { perspectiveCorrect: false } } })).toBe(false);
  });
});

test.describe("the scale held in memory for a photo", () => {
  test("a scale is kept against the photo and its signature, and forgotten on request", () => {
    const first = new File([new Uint8Array([1, 2, 3])], "Kiln.jpg", { type: "image/jpeg", lastModified: 1700000000000 });
    const again = new File([new Uint8Array([1, 2, 3])], "Kiln.jpg", { type: "image/jpeg", lastModified: 1700000000000 });
    const other = new File([new Uint8Array([1, 2, 3, 4])], "Kiln.jpg", { type: "image/jpeg", lastModified: 1700000000000 });
    const scale = scaleFromReference(400, 100)!;
    let calls = 0;
    const stop = subscribePhotoScales(() => {
      calls += 1;
    });
    const before = photoScaleVersion();
    rememberPhotoScale(first, scale);
    expect(photoScaleFor(first)).toEqual(scale);
    expect(photoScaleFor(again)).toEqual(scale);
    expect(photoScaleFor(other)).toBeNull();
    expect(photoScaleVersion()).toBeGreaterThan(before);
    forgetPhotoScale(first);
    expect(photoScaleFor(again)).toBeNull();
    stop();
    expect(calls).toBe(2);
  });

  test("a stored photo is keyed by its address", () => {
    const scale = scaleFromReference(500, 100)!;
    rememberPhotoScale("https://media.example.org/kiln.jpg", scale);
    expect(photoScaleFor("https://media.example.org/kiln.jpg")).toEqual(scale);
    expect(photoScaleFor("https://media.example.org/other.jpg")).toBeNull();
    expect(photoScaleFor(null)).toBeNull();
  });
});

test.describe("the SVG export carries the scale", () => {
  const input = {
    geometry: {
      coords: new Float32Array(0),
      verbs: new Uint8Array(0),
      shapeStart: new Uint32Array(0),
      verbStart: new Uint32Array(0),
      closed: new Uint8Array(0),
      styleTable: [],
      styleIndex: new Uint32Array(0)
    },
    width: 840,
    height: 592,
    background: null
  } as unknown as Parameters<typeof buildSvg>[0];

  test("with a scale the size is in millimetres and the viewBox stays in working pixels", () => {
    const svg = buildSvg(input, { mmPerPx: 0.25 }).svg;
    expect(svg).toContain('width="210mm" height="148mm"');
    expect(svg).toContain('viewBox="0 0 840 592"');
  });

  test("without a scale the bytes are unchanged", () => {
    expect(buildSvg(input, { mmPerPx: null }).svg).toBe(buildSvg(input).svg);
    expect(buildSvg(input).svg).toContain('width="840" height="592"');
  });
});
