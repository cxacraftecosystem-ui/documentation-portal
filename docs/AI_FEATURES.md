# AI image features — background removal, layer separation, vectorisation

> **Where the live AI is.** The transcript pipeline (Scribe v3 words, Gemini 3.8 Flash English,
> summaries, Ask, autodraft, quote cards, the glossary, refine) is on in production and documented in
> [TRANSCRIPT_PIPELINE.md](TRANSCRIPT_PIPELINE.md); its summaries are §10 here, and the 0.0.10 model
> defaults close this file. `AI_FEATURES_ENABLED` and `AI_TRANSCRIPT_INSIGHTS_ENABLED` are written
> `true` into the box by the deploy since 0.0.4. The three **image** capabilities below are a different
> matter: each has its own flag, and all three are still off.

**Status of the image capabilities: dormant.** Each is off by default, nothing on the request path
imports them, and none of their dependencies are installed anywhere. A fresh clone with no new
environment variables behaves exactly as it did before this document existed. That is deliberate:
the features were built so they are *ready*, not so they are *running*.

**Who this is for:** whoever later decides to turn one on. It says what each feature does, why you
would want it for craft documentation, what each provider costs in memory and money, and the exact
variables to set. Boot-time and configuration rules for the rest of the backend live in
[ENVIRONMENT.md](ENVIRONMENT.md); the media pipeline these would eventually plug into is
[MEDIA_PIPELINE.md](MEDIA_PIPELINE.md).

Code: `backend/app/ai_features/`. It is called `ai_features`, not `ai`, because
`backend/app/services/ai.py` is the existing transcription service and the two have nothing to do
with each other.

---

## 1. The three capabilities

| Capability | What you get back | Flag |
|---|---|---|
| **Background removal** | One PNG: the subject on transparency | `AI_BACKGROUND_REMOVAL_ENABLED` |
| **Foreground/background separation** | Three PNGs: subject layer, background layer, and the alpha matte between them | `AI_FOREGROUND_SEPARATION_ENABLED` |
| **Image vectorisation** | One SVG traced from the raster | `AI_IMAGE_VECTORISATION_ENABLED` |

Removal and separation are the same underlying operation — matting — exposed twice on purpose.
Removal is the common case and callers should not have to do their own compositing to get it;
separation is for the case where the background is as interesting as the subject.

### Why these, for this repository

**A product photograph taken in a working workshop is a photograph of a workshop.** Field images
arrive with a loom, a dye vat, a plastic stool and half a doorway behind the object being
documented. For a catalogue plate, a comparison grid, or anything printed, the object has to come
away from that. Background removal does it in one call; separation does it while keeping the
workshop — which for a *research* archive is often the point, because the setting is evidence about
how the craft is practised. The matte is returned separately so a researcher can re-composite
against a neutral card without re-running anything.

**A block-print motif is a shape, not a photograph.** Motifs, stamps, tool profiles and maker's
marks are line art that gets reused at every size: a thumbnail in the browser, a plate in a report,
a laser-cut stencil. Traced to SVG once, the same motif is crisp at any of those. A photograph of a
textile is the wrong input for this — it traces into thousands of paths and a very large file — and
the result's `notes` will tell you when the SVG has come back unusually big.

Neither feature overwrites anything. They take an image and hand back a new one; deciding whether
the derived asset is worth storing beside the original is the caller's problem, not the package's.

---

## 2. Providers, and what each one costs

Four providers, two per operation, one local and one hosted in each pair. `auto` (the default)
picks the first one that is installed and configured.

| Provider | Kind | Capabilities | Needs | Model download | Peak RAM | Latency | Money |
|---|---|---|---|---|---|---|---|
| `remove_bg` | hosted | removal, separation | `REMOVE_BG_API_KEY` (+ Pillow for separation) | none | ~45 MB *(ESTIMATED)* | 2–6 s *(ESTIMATED)* | 1 credit/image *(VENDOR-STATED)* |
| `rembg_local` | local | removal, separation | `rembg`, `onnxruntime`, Pillow | 176 MB | **1,032 MB** *(MEASURED)* | 1.3–2.4 s *(MEASURED)* | free |
| `vtracer_local` | local | vectorisation | `vtracer` | none | 273 MB *(MEASURED)* | 0.25–2.8 s *(MEASURED)* | free |
| `vectorizer_ai` | hosted | vectorisation | `VECTORIZER_AI_API_ID` + `_SECRET` | none | ~45 MB *(ESTIMATED)* | 3–10 s *(ESTIMATED)* | free in `test`, 1 credit in `production` *(VENDOR-STATED)* |

Every number in that table is labelled. **MEASURED** means it was run on a machine and the method
is in §7. **ESTIMATED** means somebody reasoned about it — plausible, unverified. **VENDOR-STATED**
means the vendor's own documentation said so and nobody here has an account to check it against.
The same labels are attached to the numbers in the code (`ResourceProfile.basis`) and are printed
by the probe, so nothing has to be looked up in a document to be trusted or distrusted correctly.

### The honest recommendation for the production box

Production is one **t3.small: 2 burstable vCPU, 2 GiB of RAM** (a t3.micro with 1 GiB until
10 Oct 2026), already running uvicorn, the Prisma query engine and the media queue worker behind
nginx behind CloudFront, with the idle blue/green port started beside them during a release.

- **Do not run `rembg_local` there.** Measured on a laptop, `import rembg` alone took the process
  from 35 MB to 167 MB, building a U2Net session took it to 564 MB, and a single 1.9-megapixel
  matte peaked it at **1,032 MB** — more than the whole box, before uvicorn is counted. The lite
  model (`u2netp`, a 4.7 MB download instead of 176 MB) is not a rescue: it still peaked at 696 MB
  on the same image, because the full-resolution buffers cost more than the weights do.
- **For background removal and separation on the box as it stands, use `remove_bg`.** It needs no
  new packages for removal (`requests` is already a core dependency), holds nothing resident, and
  the RAM cost is the image in flight.
- **If local matting is genuinely wanted, give it its own machine.** A separate worker instance
  with 2 GiB or more, pulling from the same queue, is the shape that works. That is also where the
  176 MB model download and its ~17 s belong, not on the box serving requests.
- **`vtracer_local` is fine on the box** in the sense that it fits, but it is still 273 MB and
  seconds of CPU per image on two burstable vCPU. Run it from the queue and do not run two at once.

There is no configuration in this package that will make local U2Net fit beside the API, the worker
and a release on this box. Anybody who
needs it needs a bigger machine, and pretending otherwise in a document would cost somebody an
afternoon and an OOM kill.

### What leaves the building

The hosted providers upload the photograph to a third party. These are images of named artisans'
work, collected under a research agreement, so whether that is allowed is a consent question, not a
technical one — it belongs to whoever holds the agreement. If the answer is no, the options are
local inference on a machine that can take it, or not having the feature.

---

## 3. Environment variables

Read by `backend/app/ai_features/settings.py`, which checks the real environment first and falls
back to `backend/.env` — the same file the rest of the backend uses. **All flags default to off and
`pip install -e .` installs none of the dependencies.**

### Switches

| Variable | Default | Meaning |
|---|---|---|
| `AI_FEATURES_ENABLED` | `false` (production: `true`, pinned by the deploy) | Master switch. Everything below is inert while this is off. |
| `AI_BACKGROUND_REMOVAL_ENABLED` | `false` | Capability 2. Needs the master switch too. |
| `AI_FOREGROUND_SEPARATION_ENABLED` | `false` | Capability 1. Needs the master switch too. |
| `AI_IMAGE_VECTORISATION_ENABLED` | `false` | Capability 3. Needs the master switch too. |
| `AI_TRANSCRIPT_INSIGHTS_ENABLED` | `false` (production: `true`, pinned by the deploy) | Interview summaries, quotes and translations (§10) and every `/api/transcripts` route. Needs the master switch too. |

Two levels because the master switch is what an incident responder flips: one variable stops the
whole package without having to work out which of three features is misbehaving.

### Provider choice

| Variable | Default | Values |
|---|---|---|
| `AI_BACKGROUND_REMOVAL_PROVIDER` | `auto` | `auto`, `remove_bg`, `rembg_local` |
| `AI_FOREGROUND_SEPARATION_PROVIDER` | `auto` | `auto`, `remove_bg`, `rembg_local` |
| `AI_IMAGE_VECTORISATION_PROVIDER` | `auto` | `auto`, `vtracer_local`, `vectorizer_ai` |
| `AI_TRANSCRIPT_INSIGHTS_PROVIDER` | `auto` | `auto`, `text_verbs` (the only one; the key is resolved per run, §10) |

`auto` prefers **hosted for matting** (the box cannot host U2Net) and **local for vectorisation**
(VTracer has no model and no per-image charge). An explicit id is never silently substituted: if
you ask for `rembg_local` and it is not installed, you get an error saying so rather than a
remove.bg charge you did not ask for.

### Limits, shared by every capability

| Variable | Default | Meaning |
|---|---|---|
| `AI_FEATURES_MAX_IMAGE_BYTES` | `12582912` (12 MB) | Refused before any decode. Matches remove.bg's own ceiling. |
| `AI_FEATURES_MAX_IMAGE_PIXELS` | `24000000` (24 MP) | Read from the file header, before any pixels are decoded. |
| `AI_FEATURES_TIMEOUT_SECONDS` | `60` | Wall-clock budget for one call, including upload. |

### Local inference

| Variable | Default | Meaning |
|---|---|---|
| `AI_FEATURES_LOCAL_MODEL` | `u2net` | Any model rembg knows: `u2net`, `u2netp`, `isnet-general-use`, … |
| `AI_FEATURES_LOCAL_MODEL_DIR` | unset | Where weights live. Exported as `U2NET_HOME`; defaults to `~/.u2net`. |
| `AI_FEATURES_CACHE_LOCAL_SESSION` | `true` | Keep the ONNX session resident between calls. Turning it off trades ~4 s per call for hundreds of MB back. |

### remove.bg

| Variable | Default | Meaning |
|---|---|---|
| `REMOVE_BG_API_KEY` | unset | **Secret.** The only thing needed to enable hosted removal. |
| `REMOVE_BG_ENDPOINT` | `https://api.remove.bg/v1.0/removebg` | Override for a proxy or a test double. |
| `REMOVE_BG_SIZE` | `auto` | `preview` is documented by the vendor as free at ≤0.25 MP — the setting to use while trying it out. |

### vectorizer.ai

| Variable | Default | Meaning |
|---|---|---|
| `VECTORIZER_AI_API_ID` | unset | **Secret.** Half of a pair; both halves are needed. |
| `VECTORIZER_AI_API_SECRET` | unset | **Secret.** |
| `VECTORIZER_AI_ENDPOINT` | `https://vectorizer.ai/api/v1/vectorize` | Override for a proxy or a test double. |
| `VECTORIZER_AI_MODE` | `test` | `test` is free and watermarked; `production` spends a credit. The default is the free one so a mis-wired experiment cannot run up a bill. |

### VTracer tuning

| Variable | Default | Meaning |
|---|---|---|
| `AI_VECTOR_COLORMODE` | `color` | `color` or `binary`. Use `binary` for a single-colour block print. |
| `AI_VECTOR_FILTER_SPECKLE` | `4` | Discard blobs smaller than this. Raise it when the SVG comes back enormous. |
| `AI_VECTOR_COLOR_PRECISION` | `6` | Bits of colour kept. Lower means fewer, flatter regions. |

---

## 4. Turning one on

Nothing in these recipes affects a process that is already running: the settings are cached, so
restart the API and the queue worker (`bash /home/ubuntu/app/backend/deploy/blue_green.sh restart`) after any
change.

### Background removal, hosted — the one that fits on the production box

```bash
# backend/.env
AI_FEATURES_ENABLED=true
AI_BACKGROUND_REMOVAL_ENABLED=true
REMOVE_BG_API_KEY=<key from remove.bg>
REMOVE_BG_SIZE=preview     # free at <=0.25 MP while you are trying it out
```

No `pip install` at all: removal through remove.bg needs only `requests`, which is already a core
dependency. Confirm with the probe (§6), then try one image:

```bash
cd backend
python -c "
from app.ai_features import remove_background
result = remove_background('sample.jpg')
open('cutout.png','wb').write(result.image)
print(result.as_dict())
"
```

### Separation, hosted

```bash
AI_FOREGROUND_SEPARATION_ENABLED=true
```

plus `pip install -e '.[ai]'` — the two layers are composited locally from the alpha remove.bg
returns, and that is Pillow. (Asking the API for a mask separately would be a second credit for
information already in hand.) The probe will say `remove_bg: missing packages: PIL` until you do,
and the call fails before it uploads anything, so a missing Pillow never costs a credit.

### Vectorisation, local

```bash
AI_FEATURES_ENABLED=true
AI_IMAGE_VECTORISATION_ENABLED=true
```

plus `pip install -e '.[ai]'` (which brings `vtracer`). For a single-colour motif, also set
`AI_VECTOR_COLORMODE=binary`.

### Local matting — read §2 first

```bash
AI_FEATURES_ENABLED=true
AI_BACKGROUND_REMOVAL_ENABLED=true
AI_BACKGROUND_REMOVAL_PROVIDER=rembg_local
AI_FEATURES_LOCAL_MODEL_DIR=/var/lib/fieldrepo/models   # must be writable
```

plus `pip install -e '.[ai-local]'` (~400 MB of wheels) and a 176 MB model download on first call.
**Not on the production box.** The first call is slow — import, session build, download — and every call
after it holds the session resident.

---

## 5. Calling it

```python
from app.ai_features import Capability, AiFeatureError, is_available, remove_background

if is_available(Capability.BACKGROUND_REMOVAL):
    try:
        result = remove_background(original_bytes)      # or a path
        upload(result.image, content_type=result.mime_type)
    except AiFeatureError as exc:
        log.warning("keeping the original: %s", exc.message)
```

Three entry points, all with the same shape:

| Function | Returns | Fields |
|---|---|---|
| `remove_background(source)` | `CutoutResult` | `.image` (PNG bytes), `.mime_type`, `.duration_ms`, `.notes` |
| `separate_foreground(source)` | `SeparationResult` | `.foreground`, `.background`, `.matte`, `.duration_ms`, `.notes` |
| `vectorise_image(source)` | `VectorResult` | `.svg` (UTF-8 markup, not a data URL), `.duration_ms`, `.notes` |

`source` is bytes or a path. Each takes optional `provider=` and `settings=` overrides. Every result
has `as_dict()` for persisting beside the asset, and `notes` carries things worth keeping — credits
charged, a matte that had to be resized, an SVG that came back at a megabyte.

**Layer arithmetic.** In a separation, both layers are the original pixels wearing opposite alpha.
Compositing the foreground over the background returns the original exactly where the matte is
fully 0 or 255, and slightly darker in the soft band between — the unavoidable arithmetic of
splitting one image into two straight-alpha layers. That is why the matte is also returned on its
own.

### These belong on the queue, not in a request

A hosted cutout is seconds; a local matte is tens of seconds; CloudFront gives the origin **30 s**
before it returns a 504, and this backend has already been bitten by exactly that on media uploads.
Put these where the media pipeline already puts slow work: enqueue a job, run it on
`fieldrepo-queue`, write the derived asset to S3, record it against the media row. The functions are
written for that — bytes or a path in, bytes plus metadata out, no database access, no globals
beyond one cached model session.

### Failure is always an exception

Nothing returns `None` and nothing returns the original pretending it was processed — silently
writing an untouched photograph back as if it were a cutout is worse than any error. Every failure
is an `AiFeatureError` subclass with a machine-readable `code`, a `remediation` sentence, and
`as_dict()` for a future route.

| Class | `code` | Means | Do |
|---|---|---|---|
| `FeatureDisabled` | `disabled` | The flag is off. **The default state, not an error.** | Nothing. Use the original. |
| `DependencyMissing` | `dependency_missing` | Flag on, package absent | `pip install -e '.[ai]'` (or `.[ai-local]`) |
| `ProviderNotConfigured` | `not_configured` | Flag on, credential absent or rejected | Set the named variable |
| `UnknownProvider` | `unknown_provider` | A provider id that does not exist | Fix the `*_PROVIDER` variable |
| `UnsupportedImageType` | `unsupported_type` | Not a readable PNG/JPEG/WebP | Convert it |
| `ImageTooLarge` | `too_large` | Over the byte or pixel ceiling | Downscale, or raise the ceiling |
| `ProviderTimeout` | `timeout` | The budget ran out | Raise the timeout, or use the queue |
| `ProviderRateLimited` | `rate_limited` | Hosted 429; carries `retry_after` | Retry later, slow the queue |
| `ProviderFailed` | `provider_failed` | Anything else, including out-of-credit | Read the message |

Configuration failures are logged **once per process** — a batch of 925 images with a missing key
writes one line, not 925. Per-image failures are logged per image, because each is about a
different image.

---

## 6. The probe: why is nothing happening?

A dormant feature is indistinguishable from a broken one from the outside, and there are four
candidate explanations: the master flag, the capability flag, a missing package, an unset key. The
probe names which one, without importing a provider or spending a credit.

```bash
cd backend
python -c "from app.ai_features import format_probe; print(format_probe())"
```

On a default installation:

```
AI image features: disabled (default)
  [off] background_removal: AI_FEATURES_ENABLED is off - the whole package is dormant
        - remove_bg: unset settings: REMOVE_BG_API_KEY
        - rembg_local: missing packages: rembg, onnxruntime, PIL
  [off] foreground_separation: AI_FEATURES_ENABLED is off - the whole package is dormant
        - remove_bg: missing packages: PIL; unset settings: REMOVE_BG_API_KEY
        - rembg_local: missing packages: rembg, onnxruntime, PIL
  [off] vectorisation: AI_FEATURES_ENABLED is off - the whole package is dormant
        - vtracer_local: missing packages: vtracer
        - vectorizer_ai: unset settings: VECTORIZER_AI_API_ID, VECTORIZER_AI_API_SECRET
  Nothing above runs until AI_FEATURES_ENABLED=true - see docs/AI_FEATURES.md.
```

`probe()` returns the same thing as a JSON-safe dict — flags, per-provider readiness, the limits in
force, every resource profile with its basis, and the *names* (never the values) of the variables
that are set. It is safe to paste into a ticket and safe for a future admin route to return
verbatim.

What it deliberately does not tell you: whether a hosted provider is reachable or a key is valid.
That costs a network round trip and possibly a credit, and a probe that spends money is a probe
nobody runs. "Ready" means installed and configured.

---

## 7. How the measured numbers were measured

Both local providers were actually run, in throwaway virtualenvs, on 2026-07-26. Neither venv was
the backend's, and nothing was installed into the repository's environment.

- **Machine:** Intel i5-10300H (4 cores / 8 threads), Windows 11, CPython 3.12.10.
- **Metric:** `PeakWorkingSetSize` from `GetProcessMemoryInfo` for the whole process, sampled after
  each stage. Linux RSS will differ in detail; the order of magnitude is the point.
- **Input:** a synthetic flat-colour motif generated with stdlib `zlib` — deliberately the *easy*
  case for a tracer. A photograph is harder on both time and output size.

**rembg / U2Net**, 1600×1200 (1.9 MP): 35 MB at rest → 167 MB after `import rembg` → 564 MB after
`new_session("u2net")` → **1,032 MB** after one inference. At 3000×2000 (6 MP) the peak was
1,123 MB. Inference itself was 2.0 s then 1.3 s (warm). Import took 4.9 s; the session took 21.3 s
including the 176 MB model download at ~11 MB/s. With `u2netp` (4.7 MB) at 1.9 MP: 198 MB after the
session, **696 MB** after inference, 0.85 s per image.

**VTracer**, three runs per size: 0.5 MP → 48 MB peak, 253–318 ms; 1.9 MP → 111 MB peak,
723–1,086 ms; 6 MP → 273 MB peak, 2.4–2.8 s. Interpreter baseline 27/35/59 MB respectively;
`import vtracer` added nothing measurable. The 6 MP trace produced a **1.1 MB SVG**.

**One bug found while measuring, and worked around in the code:**
`vtracer.convert_raw_image_to_svg` (the bytes API) segfaulted CPython 3.14.6 with vtracer 0.6.15 on
every input tried, including a 64×64 PNG, while the path-based `convert_image_to_svg_py` returned
correct SVG for the same bytes. On CPython 3.12.10 both worked. A segfault cannot be caught, so the
provider uses the path API and writes a temporary file — negligible next to the trace itself.
vtracer 1.0.0 renamed the path API to `convert_file`, which takes a `Config`; its `clustering`
is `color-cluster` for `AI_VECTOR_COLORMODE=color` and `bw` for `binary`.

The hosted providers were **not** measured: that needs an account, and the calls cost credits. Their
RAM and latency figures are labelled ESTIMATED and their pricing VENDOR-STATED for that reason.
Before enabling either, re-check the vendor's current pricing page.

---

## 8. Tests

```bash
cd backend
./.venv/Scripts/python.exe -m pytest tests/test_ai_features.py tests/test_ai_features_providers.py -q
```

55 tests, and they run **with none of the optional dependencies installed** — which is the point.
They assert that every module imports on stdlib alone, that a clean interpreter importing
`app.ai_features` loads no `rembg`/`onnxruntime`/`torch`/`numpy`/`PIL`/`vtracer` (checked in a
subprocess, so an unrelated test cannot pollute the result), that the flags default off, and that
calling a disabled or uninstalled capability raises a typed error naming the variable or package
rather than an `ImportError`.

The hosted providers are exercised end to end against a stub placed in `sys.modules` — possible
only because the real import happens inside the function, so the lazy-import rule buys testability
as well as boot time. Every status code they can return is covered: 402 out of credits, 429 with
`Retry-After`, 403 bad key, timeouts, an unreachable host, a 200 that is not an image, and a
response too large to buffer.

What the automated tests cannot cover: a provider actually producing a good cutout. That needs the
dependency installed and, for the hosted pair, an account. §4 has the one-liner to try it by hand.

Both **local** providers were run by hand through the public entry points on 2026-07-26, in the
same throwaway venvs used for the measurements:

- `vectorise_image()` through `vtracer_local` returned 25 KB of real SVG for a 400×300 motif in
  142 ms.
- `remove_background()` and `separate_foreground()` through `rembg_local` (with `u2netp`) returned
  a PNG cutout and three layers at the source resolution — foreground RGBA, background RGBA, matte
  L. The layer invariants were checked pixel by pixel: the foreground's alpha is exactly the matte,
  the background's alpha is exactly its inverse, and the two layers carry identical RGB.

The hosted providers have never been run against the real services. Their request shape follows the
vendors' documentation and is covered by the stub tests; the first person with an account should
expect to spend ten minutes confirming it.

---

## 9. What is deliberately not done

- **No route, no queue job, no UI.** Nothing calls this package. Wiring it into
  `fieldrepo-queue` and storing derived assets is a separate decision with its own storage and
  cost consequences.
- **No fields in `app/core/config.py`.** The package reads its own settings so that a strictly
  optional feature cannot break the file that must never fail to load. When these features are
  turned on for real, the 26 names in `ai_features/settings.py::ENV_VARS` can be moved into
  `Settings` verbatim — the aliases are already the variable names — and `get_ai_settings()`
  changed to read from it. Every other module in the package goes through that one function, so it
  is a one-file change.
- **No entry in `backend/.env.example` for the image capabilities.** This document is the reference
  until somebody enables one. The three transcript-insights switches (§10) are there, commented out,
  because they are on the launch list (D7).
- **No local `potrace` provider.** It is the better tool for pure black-and-white line art, but it
  is an external binary rather than a wheel, and VTracer's `binary` colormode covers the block-print
  case adequately. If the tracing quality on real motifs turns out not to be good enough, potrace
  is the next provider to add: implement the interface in `providers/base.py`, add a descriptor to
  `registry.py`, keep every import inside the method.

---

## 10. Interview summaries, key quotes and translations

**Status: on in production since 0.0.4 (31 Oct 2026).** Since 0.0.5 the one Gemini pass of the
transcript pipeline writes the English of every turn together with the summary and quotes
([TRANSCRIPT_PIPELINE.md](TRANSCRIPT_PIPELINE.md)); the job and the table below are that pass's
summary half, and since 0.0.10 Android can edit and regenerate it too (H1).

For every transcript, the queue writes a five-line English summary, up to five key quotes (the
speaker's own words and their English) and, when the transcript is not in English, an English
translation of the whole of it. Researchers see it under the transcript on the web and in the app;
the uploader or an admin can edit it or regenerate it, on the web and, since 0.0.10, in the app.

| Variable | Default | Meaning |
|---|---|---|
| `AI_TRANSCRIPT_INSIGHTS_ENABLED` | `false` | On only together with `AI_FEATURES_ENABLED`. |
| `AI_TRANSCRIPT_INSIGHTS_PROVIDER` | `auto` | `auto` or `text_verbs`. |
| `AI_TRANSCRIPT_INSIGHTS_MAX_TRANSLATE_CHARS` | `96000` | Longest translation per run; past it the translation is PARTIAL and says how much was done. Below 4000 or unreadable falls back to the default with a probe note. |

These are flags, not secrets. When they are switched on they go in the box `.env` **and** the
deploy workflow's env.

**How it runs.** Code: `backend/app/services/transcript_insights.py`. A `TRANSCRIPT_INSIGHTS` job is
queued when a transcript lands (worker or "Transcribe now") and when a researcher replaces a
transcript, unless the current summary was edited by a researcher; then nothing is queued and the
summary is marked stale. The job never loads the audio and is not held back by the off-peak window
or the transcription rate-limit cooldown. While the switches are off queued jobs stay queued. One
summary call (task SUMMARISE, JSON reply), then translation in paragraph-bounded chunks of 12,000
characters, one at a time (task TRANSLATE). A quote whose original words are not in the transcript
is dropped.

**Which key pays.** `user_ai_keys.resolve`: automatic runs and the backfill use the deployment's
key; Regenerate uses the researcher's own key when they have one. About two calls per transcript.
Regenerate on an edited summary while an automatic job is active claims that job for the
researcher, so it runs on their key instead of being skipped.

**When it fails.** A refusal (key not accepted, request turned down, model declined) closes the job
at once. A busy or unreachable provider retries. A failed translation keeps the summary and says
only that the translation couldn't be finished, since read-only viewers and Android see it too.

**What leaves the building.** The transcript text goes to Gemini on the deployment's key (OpenAI or
Anthropic only when `AI_TEXT_PROVIDER` selects them, or when a person runs their own key). Since 0.0.5
this portal re-reads consent before every external send, like the designer portal
(`backend/app/services/transcript_portal.py`, `may_send`, through the one consent ledger), and a
refusal sends nothing. Logs carry exception classes and ids, never text or keys.

**Storage.** One `TranscriptInsight` row per run, with provider, model, model version and prompt
version (`transcript-insights/1`). A regeneration keeps the old row with `supersededAt` set. An edit
changes only the current row and stamps `editedAt` from the server; the machine output stays frozen
in `generated`. See [DATA_MODEL.md](DATA_MODEL.md).

**API.** Every route is 404 while the switches are off.

| Route | Who | |
|---|---|---|
| `GET /api/media/{id}/insights` | any signed-in account | state, stale flag, the insight with its full translation |
| `GET /api/media/insights?ids=a,b` | any signed-in account | up to 50 at once (422 past that), translation text left out |
| `PATCH /api/media/{id}/insights` | uploader or admin | `{version, summaryLines?, quotes?, translationText?}`; 409 `VERSION_CONFLICT` |
| `POST /api/media/{id}/insights/regenerate` | uploader or admin | `{discardEdits}`; 202; 409 `EDITS_WOULD_BE_REPLACED`; 422 with no transcript |

**Backfill.** After switching on:

```
cd backend
python -m scripts.backfill_transcript_insights                 # dry run: counts, characters, first 20 ids
python -m scripts.backfill_transcript_insights --execute       # queue at priority 90
```

`--limit N`, `--media-id ID`, `--since YYYY-MM-DD` and `--include-stale` narrow it. `--execute`
refuses (exit 2) while the switches are off. It only queues; the worker does the work, and re-running
it queues nothing twice.

**Tests.** `backend/tests/test_transcript_insights.py` (in-memory; runs everywhere) and
`backend/tests/test_transcript_insights_db.py` (real Postgres, opt-in with
`TRANSCRIPT_INSIGHTS_DB_TESTS=1`); `frontend/e2e/transcript-insights-unit.spec.ts`;
`android/app/src/test/java/com/fieldrepository/app/data/TranscriptInsightsDtoTest.kt`.


## Release 0.0.10: AI fixes

**Translation of unintelligible speech.** Gemini is told to write `[unclear]` when it cannot make out the original. Before 0.0.10 such an answer was shorter than 30% of the original, so the check that catches summaries rejected it twice and marked the turn FAILED. In the Field Repository on 3 November 2026 this happened to 16 single-turn transcripts made from older text transcripts (Hindi, Gujarati, Kannada, Tamil, Telugu and one with no detected language). Their source text was mostly repetitive or garbled speech-to-text output. From 0.0.10, an English answer that contains `[unclear]` skips the length check and the strict number check. An empty answer, or a short answer with no `[unclear]` marker, still fails. Digits in any Unicode script are read as ASCII digits when numbers are compared (`translate.numbers_in`).

**Models.** `GEMINI_MEASUREMENT_MODEL` defaults to `gemini-3.5-flash-lite` since 0.0.15, an owner choice "for now" recorded in DEFERRED_FOR_LAUNCH.md. Grid measurement moves to `gemini-3.7-flash` when the configured model returns 404. It is the only reader of this setting here. `OPENAI_CHAT_MODEL` now defaults to `gpt-6-luna` (GPT-6 Luna). An OpenAI model in the GPT-5, GPT-6 or o-series is sent no `temperature`, because those models accept only the default (`ai_providers.openai_sampling`). A box that sets either variable keeps its own value.

**Refusals.** A Gemini prompt block (`promptFeedback.blockReason`), an empty candidate that finished for a safety reason, or an OpenAI `refusal` is now reported as declined (`ModelDeclined`), not as an empty answer. Text verbs return `REFUSED`, and the user sees that the model declined. They are not asked to try again. Transcript summaries close with `MODEL_DECLINED` and are not retried. Gemini's internal thought parts are never shown as the answer.

**Billing and timeouts.** A provider's HTTP 402 is reported as "the service's credit has run out", not as a refused request. A summary job that hits 402 is held for 15 minutes and spends no attempt, as the Gemini transcript pipeline already does. A timeout is reported as "took too long to answer".

**Text provider (coordinator decision, 4 November 2026).** Every text verb on the deployment's key (proofread, expand, summarise, translate, captions, refine transcript, answer drafts, transcript summaries) runs on Gemini 3.8 Flash and falls back to Gemini 3.7 Flash when 3.8 returns 404 (`ai_providers.post_gemini`, `gemini_models`). An OpenAI or Anthropic deployment key is not used for these jobs, even when it is configured, unless an operator sets `AI_TEXT_PROVIDER=OPENAI` or `AI_TEXT_PROVIDER=ANTHROPIC` in the box `.env`. A user's own key still runs their own choice. When OpenAI is selected, the default model is `gpt-6-luna` (GPT-6 Luna). When Anthropic is selected, the default model is `claude-sonnet-5-5` (Claude Sonnet 5.5). Transcription keeps its own provider order. Prices per million tokens, input / output, as `price_per_mtok` in `ai_providers.py` records them: Gemini 3.8 Flash and 3.7 Flash USD 0.75 / 3.75, GPT-6 Luna USD 0.10 / 0.50 (its published price, set on 4 November 2026), Claude Sonnet 5.5 USD 2.00 / 10.00. On `GET /transcripts/{id}/versions`, cost and badges follow one rule: ADMIN, MASTER_ADMIN and MINISTRY_ADMIN see them, and no one else does.
**Summary edit and regenerate on Android (H1).** Both apps now offer the web's Edit and Regenerate under a transcript's summary, gated by the server's `canEdit` and `canRegenerate`. Edit sends `PATCH /media/{id}/insights` with the version read, at most five lines of 400 characters and eight quotes, and the English only when it was opened for editing. Regenerate sends `POST /media/{id}/insights/regenerate` and, over a researcher's edits, asks "Regenerating replaces your edits." (Keep / Replace) before sending `discardEdits: true`. A version conflict, a consent refusal or a used-up allowance shows the server's own sentence. The logic is `data/TranscriptInsightEditing.kt`; the screens are `ui/TranscriptInsightEditor.kt`.
**Refine transcript on the web (R1).** Under a stored transcript, the uploader and the content admins see Refine transcript and Refine & translate (`components/media/TranscriptRefine.tsx`, `lib/transcriptRefine.ts`, identical in both portals). The cost confirmation, its "Do not remind me again" switch (kept in this browser), the refined Markdown and Approve or Reject match Android. Approve saves through `POST /media/{id}/transcript`. Read-only record pages and held workshops show no control.

## Release 0.0.2: speech-to-text cost

Scribe v3 is billed at ElevenLabs' published batch rate, USD 0.20 an hour, plus USD 0.05 an hour for
keyterm prompting when key terms are sent ([pricing](https://elevenlabs.io/pricing/api)). A request
carries the recording's key terms (at most 1,000, the Scribe v3 limit), so it counts USD 0.25 an hour;
the `scribe_v2` retry sends none and counts USD 0.20. One rule, `chain.hourly_rate` in
`backend/app/transcription/chain.py`, sets the `SttUsage` ledger, the minutes a provider's spend cap
still buys, the monthly budget, the admin cost columns and the backfill estimate. Rows written before
0.0.2 keep the USD 0.22 an hour they were counted at.

## How this document is kept true

| Claim class | Kept true by |
|---|---|
| Model ids and defaults | `backend/app/services/ai_providers.py` (`GEMINI_DEFAULT_MODEL`, `GEMINI_FALLBACK_MODEL`, the catalogue) and `backend/app/core/config.py`; re-read both when either changes |
| The image capabilities and their flags | `backend/app/ai_features/settings.py`; the probe (§6) prints what is on |
| MEASURED, ESTIMATED and VENDOR-STATED numbers | labelled where they appear; §7 says how each measurement was taken |
| The transcript summaries (§10) | `backend/tests/test_transcript_insights.py` and the transcript pipeline's own tests, listed in [TRANSCRIPT_PIPELINE.md](TRANSCRIPT_PIPELINE.md) |
| The production box | `infra/terraform/main.tf` (`instance_type`) |

**Review triggers:** a model or provider default changes, a capability is switched on, or the box is resized.
