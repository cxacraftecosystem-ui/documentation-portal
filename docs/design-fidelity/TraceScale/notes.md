# Trace export size

The trace panel's export card in both states, with the reference-only scale step between them.

- Web, `frontend/e2e/fidelity-build-trace.spec.ts`, at 360, 768 and 1280 px:
  - `impl-<width>-not-to-scale.png`: a photo with no scale. The card reads "Not to scale" and offers Set scale.
  - `impl-<width>-set-scale.png`: Set scale opens the photo measuring panel on the traced photo for the reference only.
  - `impl-<width>-scaled.png`: after Use this scale the card reads the physical size, e.g. "400 × 300 mm", and offers Change scale.
- Android, `TraceExportScaleShotsTest`, phone and tablet:
  - `impl-android-not-to-scale.png`, `impl-android-scaled.png`, and the `-tablet` pair.

The scale comes from the photo measurement on the same photo (a same-plane reference), composed through the decode
resize, the crop and the engine's rectification to millimetres per working pixel. A rectified result has no
photo-plane scale and reads "Not to scale".
