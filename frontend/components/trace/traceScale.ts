import { engineSteps, workingScale, type FrameStep, type PhotoScale } from "@/lib/trace/engine/trueScale";

export interface DecodedSize {
  readonly width: number;
  readonly height: number;
  readonly sourceWidth: number;
  readonly sourceHeight: number;
}

export interface EngineFrame {
  readonly rectified: boolean;
}

export function decodeSteps(size: DecodedSize): FrameStep[] {
  const decodedEdge = Math.max(size.width, size.height);
  const photoEdge = Math.max(size.sourceWidth, size.sourceHeight);
  if (!Number.isFinite(decodedEdge) || !Number.isFinite(photoEdge) || decodedEdge <= 0 || photoEdge <= 0) return [];
  if (decodedEdge === photoEdge) return [];
  return [{ kind: "resize", factor: decodedEdge / photoEdge }];
}

export function traceFrameSteps(decoded: DecodedSize, cropped: boolean, rectified: boolean): FrameStep[] {
  const crop: FrameStep[] = cropped ? [{ kind: "crop" }] : [];
  return [...decodeSteps(decoded), ...crop, ...engineSteps(rectified)];
}

export function traceMmPerPx(
  scale: PhotoScale | null,
  decoded: DecodedSize | null,
  cropped: boolean,
  result: EngineFrame | null
): number | null {
  if (scale === null || decoded === null || result === null) return null;
  return workingScale(scale, traceFrameSteps(decoded, cropped, result.rectified));
}
