import argparse
import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile
from datetime import UTC, datetime
from pathlib import Path

import requests

DEFAULT_API = "https://d2b34i3e92al6i.cloudfront.net"
DRIVE_URL = "https://drive.usercontent.google.com/download?id={id}&export=download&confirm=t"
SOURCE = "google-drive-import"
CEILING = 1_073_741_824
TARGET = int(CEILING * 0.9)
CREATE_ORDER = ("crafts", "workshops", "artisans", "tools", "products", "processes")


class Refused(RuntimeError):
    pass


def stamp() -> str:
    return datetime.now(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


class Log:
    def __init__(self, path: Path | None) -> None:
        self.path = path
        self.counts: dict[str, int] = {}

    def __call__(self, event: str, **fields: object) -> None:
        self.counts[event] = self.counts.get(event, 0) + 1
        if self.path is None:
            return
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with self.path.open("a", encoding="utf-8") as handle:
            handle.write(json.dumps({"at": stamp(), "event": event, **fields}, ensure_ascii=False, default=str) + "\n")

    def say(self, line: str) -> None:
        print(line, flush=True)


class Api:
    def __init__(self, base: str, log: Log) -> None:
        self.base = base.rstrip("/")
        self.session = requests.Session()
        self.session.headers.update({"accept": "application/json", "cache-control": "no-cache"})
        self.log = log
        self.user: dict = {}

    def call(self, method: str, path: str, body: object | None = None, params: dict | None = None) -> tuple[int, object]:
        for attempt in range(6):
            try:
                response = self.session.request(method, self.base + path, json=body, params=params, timeout=300)
            except requests.RequestException as exc:
                self.log("api-retry", method=method, path=path, error=type(exc).__name__)
                time.sleep(5 * (attempt + 1))
                continue
            if response.status_code in (429, 502, 503, 504):
                self.log("api-retry", method=method, path=path, status=response.status_code)
                time.sleep(10 * (attempt + 1))
                continue
            try:
                parsed = response.json() if response.content else None
            except ValueError:
                parsed = {"detail": response.text[:500]}
            return response.status_code, parsed
        return 599, {"detail": "no answer after retries"}

    def sign_in(self) -> None:
        email = os.environ.get("IMPORT_ADMIN_EMAIL", "")
        password = os.environ.get("IMPORT_ADMIN_PASSWORD", "")
        if not email or not password:
            raise Refused("set IMPORT_ADMIN_EMAIL and IMPORT_ADMIN_PASSWORD (an admin account)")
        status, payload = self.call("POST", "/api/auth/login", {"email": email, "password": password})
        if status != 200 or not isinstance(payload, dict):
            raise Refused(f"sign-in answered {status}")
        if payload.get("two_factor_required"):
            code = os.environ.get("IMPORT_ADMIN_TOTP", "")
            if not code:
                raise Refused("this account has two-factor sign-in; set IMPORT_ADMIN_TOTP")
            status, payload = self.call(
                "POST", "/api/auth/two-factor/verify", {"challenge_token": payload.get("challenge_token", ""), "code": code}
            )
            if status != 200 or not isinstance(payload, dict):
                raise Refused(f"two-factor verify answered {status}")
        token = payload.get("accessToken") or payload.get("access_token") or ""
        if not token:
            raise Refused("sign-in answered 200 with no token")
        self.session.headers["authorization"] = f"Bearer {token}"
        self.user = payload.get("user") or {}
        if str(self.user.get("role") or "") not in {"ADMIN", "MASTER_ADMIN"}:
            raise Refused(f"the import account must be an admin, it is {self.user.get('role')}")


def safe_error(payload: object) -> object:
    if isinstance(payload, dict):
        detail = payload.get("detail")
        if isinstance(detail, list):
            return [{"type": d.get("type"), "loc": d.get("loc")} for d in detail if isinstance(d, dict)]
        if isinstance(detail, dict):
            return {k: detail.get(k) for k in ("code",) if k in detail}
        if isinstance(detail, str):
            return detail[:160]
    return None


class Records:
    def __init__(self, api: Api, plan: dict, ids: dict[str, str], apply: bool, log: Log) -> None:
        self.api = api
        self.plan = plan
        self.ids = ids
        self.apply = apply
        self.log = log

    def resolve(self, key: str | None) -> str | None:
        if not key:
            return None
        if key in self.ids:
            return self.ids[key]
        if not self.apply:
            return f"dry:{key}"
        self.log("missing-id", key=key)
        raise Refused("a record this one links to was not created")

    def bind(self, body: dict, refs: dict) -> dict:
        out = dict(body)
        for field, key in refs.items():
            if isinstance(key, list):
                out[field] = [self.resolve(k) for k in key]
            else:
                out[field] = self.resolve(key)
        return out

    def run(self) -> None:
        for kind in CREATE_ORDER:
            for item in self.plan.get(kind, []):
                handler = getattr(self, f"_{kind}")
                handler(item)
        for item in self.plan.get("workshopLinks", []):
            self._workshop_links(item)
        for item in self.plan.get("artisanFills", []):
            self._artisan_fill(item)

    def _known(self, item: dict) -> bool:
        if item.get("id"):
            self.ids[item["key"]] = item["id"]
            return True
        return item["key"] in self.ids

    def _create(self, kind: str, path: str, item: dict) -> None:
        body = self.bind(item["create"], item.get("refs", {}))
        if not self.apply:
            self.ids.setdefault(item["key"], f"dry:{item['key']}")
            self.log("would-create", kind=kind, key=item["key"])
            return
        status, payload = self.api.call("POST", path, body)
        if status in (200, 201) and isinstance(payload, dict) and payload.get("id"):
            self.ids[item["key"]] = payload["id"]
            self.log("created", kind=kind, key=item["key"], id=payload["id"], status=status)
            return
        found = self._find_existing(kind, item, body, status, payload)
        if found:
            self.ids[item["key"]] = found
            self.log("found", kind=kind, key=item["key"], id=found, status=status)
            return
        self.log("create-failed", kind=kind, key=item["key"], status=status, error=safe_error(payload))
        raise Refused(f"a {kind} create answered {status}")

    def _find_existing(self, kind: str, item: dict, body: dict, status: int, payload: object) -> str | None:
        if kind == "crafts" and status == 409:
            code, page = self.api.call("GET", "/api/crafts", params={"search": body["name"], "pageSize": 50})
            rows = page.get("items", page) if isinstance(page, dict) else page
            for row in rows or []:
                if isinstance(row, dict) and str(row.get("name", "")).strip().lower() == body["name"].strip().lower():
                    return row.get("id")
        return None

    def _crafts(self, item: dict) -> None:
        if self._known(item):
            return
        create = dict(item["create"])
        if "subCategory" in item and "subCategoryId" not in create and self.apply:
            create["subCategoryId"] = self._sub_category(item["subCategory"])
        self._create("crafts", "/api/crafts", {**item, "create": create})

    def _sub_category(self, wanted: dict) -> str:
        status, tree = self.api.call("GET", "/api/craft-categories")
        if status != 200 or not isinstance(tree, list):
            raise Refused(f"craft categories answered {status}")
        for category in tree:
            if str(category.get("name", "")).strip().lower() != wanted["category"].strip().lower():
                continue
            for sub in category.get("subCategories") or category.get("children") or []:
                if str(sub.get("name", "")).strip().lower() == wanted["sub"].strip().lower():
                    return sub["id"]
        raise Refused("the planned craft sub-category does not exist")

    def _workshops(self, item: dict) -> None:
        if self._known(item):
            return
        self._create("workshops", "/api/workshops", item)

    def _artisans(self, item: dict) -> None:
        if self._known(item):
            return
        body = self.bind(item["create"], item.get("refs", {}))
        workshop_id = body.get("workshopId")
        if self.apply and workshop_id:
            status, page = self.api.call(
                "GET", "/api/artisans", params={"search": body["name"], "workshopId": workshop_id, "pageSize": 50}
            )
            rows = page.get("items", []) if isinstance(page, dict) else []
            for row in rows:
                if str(row.get("name", "")).strip().lower() == body["name"].strip().lower():
                    self.ids[item["key"]] = row["id"]
                    self.log("found", kind="artisans", key=item["key"], id=row["id"])
                    return
        self._create("artisans", "/api/artisans", item)

    def _tools(self, item: dict) -> None:
        if self._known(item):
            return
        self._create("tools", "/api/tools", item)

    def _products(self, item: dict) -> None:
        if self._known(item):
            return
        self._create("products", "/api/products", item)

    def _processes(self, item: dict) -> None:
        if self._known(item):
            return
        self._create("processes", "/api/processes", item)

    def _workshop_links(self, item: dict) -> None:
        workshop_id = self.resolve(item["workshopKey"])
        add_crafts = [self.resolve(k) for k in item.get("craftKeys", [])]
        add_artisans = [self.resolve(k) for k in item.get("artisanKeys", [])]
        if not self.apply:
            self.log("would-link", workshop=item["workshopKey"], crafts=len(add_crafts), artisans=len(add_artisans))
            return
        status, current = self.api.call("GET", f"/api/workshops/{workshop_id}")
        if status != 200 or not isinstance(current, dict):
            raise Refused(f"a workshop read answered {status}")
        have_crafts = [c.get("craftId") or (c.get("craft") or {}).get("id") for c in current.get("crafts") or []]
        have_artisans = [a.get("artisanId") or (a.get("artisan") or {}).get("id") for a in current.get("artisans") or []]
        have_crafts = [c for c in have_crafts if c]
        have_artisans = [a for a in have_artisans if a]
        body: dict = {}
        new_crafts = [c for c in add_crafts if c not in have_crafts]
        new_artisans = [a for a in add_artisans if a not in have_artisans]
        if new_crafts:
            body["craftIds"] = have_crafts + new_crafts
        if new_artisans:
            body["artisanIds"] = have_artisans + new_artisans
        if not body:
            self.log("links-present", workshop=workshop_id)
            return
        status, payload = self.api.call("PATCH", f"/api/workshops/{workshop_id}", body)
        if status != 200:
            self.log("link-failed", workshop=workshop_id, status=status, error=safe_error(payload))
            raise Refused(f"a workshop link update answered {status}")
        self.log("linked", workshop=workshop_id, crafts=len(new_crafts), artisans=len(new_artisans))

    def _artisan_fill(self, item: dict) -> None:
        artisan_id = self.resolve(item["artisanKey"]) if item.get("artisanKey") else item["artisanId"]
        if not self.apply:
            self.log("would-fill", artisan=artisan_id, fields=sorted(item["fields"]))
            return
        status, current = self.api.call("GET", f"/api/artisans/{artisan_id}")
        if status != 200 or not isinstance(current, dict):
            self.log("fill-skipped", artisan=artisan_id, status=status)
            return
        body = {k: v for k, v in item["fields"].items() if v not in (None, "") and current.get(k) in (None, "", [])}
        if not body:
            self.log("fill-nothing", artisan=artisan_id)
            return
        status, payload = self.api.call("PATCH", f"/api/artisans/{artisan_id}", body)
        if status != 200:
            self.log("fill-failed", artisan=artisan_id, status=status, error=safe_error(payload))
            return
        self.log("filled", artisan=artisan_id, fields=sorted(body))


def mime_kind(path: str) -> tuple[str, str]:
    ext = Path(path).suffix.lower()
    table = {
        ".jpg": ("image/jpeg", "IMAGE"), ".jpeg": ("image/jpeg", "IMAGE"), ".png": ("image/png", "IMAGE"),
        ".heic": ("image/heic", "IMAGE"), ".gif": ("image/gif", "IMAGE"), ".webp": ("image/webp", "IMAGE"),
        ".emf": ("image/emf", "IMAGE"), ".wmf": ("image/wmf", "IMAGE"),
        ".mp4": ("video/mp4", "VIDEO"), ".mov": ("video/quicktime", "VIDEO"),
        ".m4a": ("audio/mp4", "AUDIO"), ".aac": ("audio/aac", "AUDIO"), ".mp3": ("audio/mpeg", "AUDIO"),
        ".wav": ("audio/wav", "AUDIO"), ".ogg": ("audio/ogg", "AUDIO"),
        ".pdf": ("application/pdf", "PDF"),
        ".docx": ("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "DOCUMENT"),
        ".pptx": ("application/vnd.openxmlformats-officedocument.presentationml.presentation", "DOCUMENT"),
        ".xlsx": ("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "DOCUMENT"),
        ".doc": ("application/msword", "DOCUMENT"),
    }
    if ext not in table:
        raise Refused(f"no media type for {ext}")
    return table[ext]


def download(drive_id: str, dest: Path, expected: int | None, log: Log) -> tuple[int, str]:
    for attempt in range(6):
        digest = hashlib.sha256()
        size = 0
        try:
            with requests.get(DRIVE_URL.format(id=drive_id), stream=True, timeout=(30, 600)) as response:
                if response.status_code != 200 or "text/html" in response.headers.get("content-type", ""):
                    raise IOError(f"drive answered {response.status_code} {response.headers.get('content-type', '')[:30]}")
                with dest.open("wb") as handle:
                    for chunk in response.iter_content(8 << 20):
                        handle.write(chunk)
                        digest.update(chunk)
                        size += len(chunk)
            if expected is not None and size != expected:
                raise IOError(f"got {size} bytes, expected {expected}")
            return size, digest.hexdigest()
        except (requests.RequestException, IOError) as exc:
            log("download-retry", drive=drive_id, attempt=attempt, error=str(exc)[:120])
            time.sleep(15 * (attempt + 1))
    raise Refused(f"could not download {drive_id}")


def probe_seconds(path: Path) -> float:
    out = subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", str(path)],
        capture_output=True, text=True, check=True,
    )
    return float(out.stdout.strip() or 0)


def transcode(src: Path, dest: Path, log: Log, drive_id: str) -> None:
    seconds = max(probe_seconds(src), 1.0)
    factor = 1.0
    for _ in range(3):
        video_kbps = int(min(8000, max(600, (TARGET * 8 * factor / seconds) / 1000 - 160)))
        command = [
            "ffmpeg", "-y", "-loglevel", "error", "-i", str(src),
            "-vf", "scale='if(gt(ih,1080),-2,iw)':'if(gt(ih,1080),1080,ih)'",
            "-c:v", "libx264", "-preset", "veryfast", "-b:v", f"{video_kbps}k", "-maxrate", f"{int(video_kbps * 1.3)}k",
            "-bufsize", f"{video_kbps * 2}k", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128k",
            "-movflags", "+faststart", str(dest),
        ]
        subprocess.run(command, check=True)
        if dest.stat().st_size <= CEILING:
            log("transcoded", drive=drive_id, seconds=round(seconds), kbps=video_kbps, bytes=dest.stat().st_size)
            return
        factor *= 0.75
    raise Refused(f"could not bring {drive_id} under the ceiling")


def imported_media(api: Api) -> list[dict]:
    found: list[dict] = []
    page = 1
    while True:
        status, payload = api.call(
            "GET", "/api/media", params={"uploadedBy": api.user.get("id"), "page": page, "pageSize": 100}
        )
        if status != 200 or not isinstance(payload, dict):
            raise Refused(f"media list answered {status}")
        items = payload.get("items") or []
        for row in items:
            meta = row.get("extraMetadata") or {}
            if isinstance(meta, dict) and meta.get("source") == SOURCE and meta.get("importKey"):
                found.append(row)
        if len(items) < 100:
            break
        page += 1
    return found


def already_imported(api: Api, log: Log) -> set[str]:
    done = {row["extraMetadata"]["importKey"] for row in imported_media(api)}
    log("already-imported", count=len(done))
    return done


def approve_phase(api: Api, args: argparse.Namespace, log: Log) -> int:
    if str(api.user.get("role") or "") != "MASTER_ADMIN":
        raise Refused("imported files are approved by the Master Admin only")
    pending = [row["id"] for row in imported_media(api) if str(row.get("status") or "").upper() == "PENDING"]
    log.say(f"{len(pending)} imported files are pending review")
    if not args.apply:
        log("would-approve", count=len(pending))
        return 0
    failures = 0
    for start in range(0, len(pending), 200):
        batch = pending[start:start + 200]
        status, payload = api.call("POST", "/api/review/bulk-approve", {
            "items": [{"recordType": "media", "id": media_id} for media_id in batch],
            "notes": "Imported from the workshop Google Drive folders; approved by the Master Admin.",
        })
        if status != 200 or not isinstance(payload, dict):
            failures += len(batch)
            log("approve-failed", status=status, count=len(batch), error=safe_error(payload))
            continue
        failures += int(payload.get("failed") or 0)
        log("approved", count=int(payload.get("approved") or 0), failed=int(payload.get("failed") or 0))
        for result in payload.get("results") or []:
            if result.get("outcome") != "APPROVED":
                log("approve-refused", id=result.get("id"), detail=safe_error({"detail": result.get("detail")}))
    log.say(f"approved {len(pending) - failures} of {len(pending)}")
    return failures


def import_key(item: dict) -> str:
    return f"{item['drive']}#{item['part']}" if item.get("part") else item["drive"]


def put_file(url: str, headers: dict, path: Path) -> None:
    for attempt in range(5):
        try:
            with path.open("rb") as handle:
                response = requests.put(url, data=handle, headers={**headers, "Content-Length": str(path.stat().st_size)}, timeout=(30, 1800))
            if response.status_code in (200, 201, 204):
                return
            error = f"s3 answered {response.status_code}"
        except requests.RequestException as exc:
            error = type(exc).__name__
        time.sleep(10 * (attempt + 1))
    raise Refused(error)


def media_phase(api: Api, plan: dict, ids: dict[str, str], args: argparse.Namespace, log: Log) -> int:
    items = [m for m in plan.get("media", []) if m.get("shard", 0) % args.shards == args.shard]
    if args.limit:
        items = items[: args.limit]
    done = already_imported(api, log) if args.apply else set()
    work = Path(tempfile.mkdtemp(prefix="drive-import-", dir=os.environ.get("RUNNER_TEMP")))
    failures = 0
    docx_cache: dict[str, Path] = {}
    log.say(f"shard {args.shard}/{args.shards}: {len(items)} planned, {sum(1 for m in items if import_key(m) in done)} already imported")
    for index, item in enumerate(items, 1):
        key = import_key(item)
        if key in done:
            log("skip-done", key=key)
            continue
        link_id = ids.get(item["link"]["key"]) or item["link"].get("id")
        if not link_id:
            if args.apply:
                log("skip-unlinked", key=key, link=item["link"]["key"])
                failures += 1
                continue
            link_id = f"dry:{item['link']['key']}"
        if not args.apply:
            log("would-upload", key=key, bytes=item.get("bytes"), transcode=bool(item.get("transcode")))
            continue
        try:
            upload_one(api, item, key, link_id, work, docx_cache, log)
        except (Refused, subprocess.CalledProcessError, OSError) as exc:
            failures += 1
            log("upload-failed", key=key, error=str(exc)[:200])
        if index % 25 == 0:
            log.say(f"shard {args.shard}: {index}/{len(items)} processed, {failures} failed")
    shutil.rmtree(work, ignore_errors=True)
    for path in docx_cache.values():
        path.unlink(missing_ok=True)
    return failures


def upload_one(api: Api, item: dict, key: str, link_id: str, work: Path, docx_cache: dict[str, Path], log: Log) -> None:
    source_meta: dict = {"source": SOURCE, "importKey": key, "driveFileId": item["drive"], "driveFolder": item.get("folder")}
    if item.get("part"):
        container = docx_cache.get(item["drive"])
        if container is None:
            container = work / f"container-{item['drive']}"
            download(item["drive"], container, item.get("containerBytes"), log)
            docx_cache[item["drive"]] = container
        with zipfile.ZipFile(container) as archive:
            data = archive.read(item["part"])
        path = work / f"part{Path(item['part']).suffix.lower()}"
        path.write_bytes(data)
        source_meta["docxPart"] = item["part"]
        source_meta["sha256"] = hashlib.sha256(data).hexdigest()
    else:
        raw = work / f"raw{Path(item.get('sourceName') or item['name']).suffix.lower()}"
        size, digest = download(item["drive"], raw, item.get("bytes"), log)
        source_meta["sha256"] = digest
        source_meta["sourceBytes"] = size
        path = raw
        if item.get("transcode"):
            out = work / "transcoded.mp4"
            transcode(raw, out, log, item["drive"])
            raw.unlink(missing_ok=True)
            path = out
            source_meta["transcoded"] = "1080p H.264 copy under the upload limit; the original is in the Drive folder"
    mime, media_type = mime_kind(item["name"])
    size_bytes = path.stat().st_size
    link = item["link"]
    status, signed = api.call("POST", "/api/media/presign", {
        "filename": item["name"], "mimeType": mime, "mediaType": media_type, "sizeBytes": size_bytes,
        "linkedRecordType": link["type"], "linkedRecordId": link_id,
    })
    if status != 200 or not isinstance(signed, dict) or not signed.get("uploadUrl"):
        raise Refused(f"presign answered {status} {safe_error(signed)}")
    put_file(signed["uploadUrl"], signed.get("headers") or {"Content-Type": mime}, path)
    body = {
        "originalFilename": item["name"], "mediaType": media_type, "mimeType": mime, "sizeBytes": size_bytes,
        "objectKey": signed["objectKey"], "bucket": signed.get("bucket"), "caption": item.get("caption"),
        "linkedRecordType": link["type"], "linkedRecordId": link_id, "processingRequests": [],
        "extraMetadata": {**source_meta, **(item.get("extra") or {})},
    }
    if item.get("recordedAt"):
        body["recordedAt"] = item["recordedAt"]
    status, created = api.call("POST", "/api/media/complete", body)
    path.unlink(missing_ok=True)
    if status not in (200, 201) or not isinstance(created, dict) or not created.get("id"):
        raise Refused(f"complete answered {status} {safe_error(created)}")
    log("uploaded", key=key, id=created["id"], bytes=size_bytes, link=link["type"])


def load_plan(path: Path) -> dict:
    data = path.read_bytes()
    key = os.environ.get("DRIVE_IMPORT_KEY", "")
    if path.suffix == ".enc":
        if not key:
            raise Refused("set DRIVE_IMPORT_KEY to open the encrypted plan")
        opened = subprocess.run(
            ["openssl", "enc", "-d", "-aes-256-cbc", "-pbkdf2", "-iter", "200000", "-pass", "env:DRIVE_IMPORT_KEY"],
            input=data, capture_output=True, check=True,
        )
        data = opened.stdout
    return json.loads(data.decode("utf-8"))


def main() -> int:
    parser = argparse.ArgumentParser(description="Bring the workshop Google Drive folders into the Field Repository, through its own API.")
    parser.add_argument("--api", default=os.environ.get("IMPORT_API_BASE", DEFAULT_API))
    parser.add_argument("--plan", type=Path, required=True)
    parser.add_argument("--phase", choices=("records", "media", "approve"), required=True)
    parser.add_argument("--ids", type=Path, default=Path("ids.json"))
    parser.add_argument("--shard", type=int, default=0)
    parser.add_argument("--shards", type=int, default=1)
    parser.add_argument("--log", type=Path, default=None)
    parser.add_argument("--limit", type=int, default=0)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--dry-run", dest="apply", action="store_false")
    mode.add_argument("--apply", dest="apply", action="store_true")
    args = parser.parse_args()
    log = Log(args.log)
    plan = load_plan(args.plan)
    api = Api(args.api, log)
    api.sign_in()
    log.say(f"signed in as a {api.user.get('role')}; phase {args.phase}; {'APPLY' if args.apply else 'DRY RUN'}")
    ids: dict[str, str] = json.loads(args.ids.read_text(encoding="utf-8")) if args.ids.exists() else {}
    failures = 0
    try:
        if args.phase == "records":
            Records(api, plan, ids, args.apply, log).run()
            args.ids.write_text(json.dumps(ids, indent=1, sort_keys=True), encoding="utf-8")
        elif args.phase == "approve":
            failures = approve_phase(api, args, log)
        else:
            failures = media_phase(api, plan, ids, args, log)
    except Refused as exc:
        log.say(f"stopped: {exc}")
        failures += 1
        if args.phase == "records":
            args.ids.write_text(json.dumps(ids, indent=1, sort_keys=True), encoding="utf-8")
    summary = " · ".join(f"{k} {v}" for k, v in sorted(log.counts.items()))
    log.say(f"done: {summary}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
