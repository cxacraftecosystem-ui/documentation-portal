import asyncio
import hashlib
import logging
import os
import stat as stat_module
from collections import OrderedDict
from dataclasses import dataclass
from enum import Enum
from pathlib import Path

from app.core.config import get_settings

logger = logging.getLogger(__name__)

_DIGEST_CHUNK_BYTES = 1024 * 1024

_DIGEST_CACHE_MAX_ENTRIES = 64


def _is_sha256(value: str) -> bool:
    return len(value) == 64 and all(c in "0123456789abcdef" for c in value)


def _is_bare_name(value: str) -> bool:
    if not value or value in {".", ".."} or ".." in value:
        return False
    return not ({"/", "\\"} & set(value))


@dataclass(frozen=True)
class ModelArtifactFile:
    file_name: str
    sha256: str
    bytes: int
    media_type: str = "application/octet-stream"

    def __post_init__(self) -> None:
        if not _is_bare_name(self.file_name):
            raise ValueError(
                f"an artifact file needs a bare file name: {self.file_name!r} is not one"
            )
        if not _is_sha256(self.sha256):
            raise ValueError(
                f"{self.file_name}: an artifact file needs the full 64-character lower-case hex "
                "SHA-256 of the exact file being published. A blank or short digest would make the "
                "verification below vacuous, and it is the only thing standing between a designer "
                "and a truncated download."
            )
        if self.bytes <= 0:
            raise ValueError(f"{self.file_name}: an artifact file needs its real size in bytes")


IMAGE_MODEL_ROLES = ("edge", "denoise", "runtime")

DEVICE_CLASSES = ("LOW_RAM", "SMALL_4GB", "MID_6_TO_8GB", "LARGE_12GB_PLUS")


@dataclass(frozen=True)
class ImageModelArtifact:
    artifact_id: str
    version: str
    role: str
    precision: str
    min_device_class: str
    required_abis: tuple[str, ...]
    web_min_device_memory_gb: float
    web_requires_webgpu: bool
    licence: str
    upstream_version: str
    provenance: str
    files: tuple[ModelArtifactFile, ...]

    def __post_init__(self) -> None:
        if not _is_bare_name(self.artifact_id):
            raise ValueError(
                f"an artifact id is also a directory name: {self.artifact_id!r} is not a bare name"
            )
        if not self.files:
            raise ValueError(f"{self.artifact_id}: an artifact with no files is not an artifact")
        names = [f.file_name for f in self.files]
        if len(set(names)) != len(names):
            raise ValueError(f"{self.artifact_id}: two files with one name — {sorted(names)}")
        if self.role not in IMAGE_MODEL_ROLES:
            raise ValueError(
                f"{self.artifact_id}: role {self.role!r} is not one of {IMAGE_MODEL_ROLES}"
            )
        if self.min_device_class not in DEVICE_CLASSES:
            raise ValueError(
                f"{self.artifact_id}: minimum device class {self.min_device_class!r} is not one of "
                f"{DEVICE_CLASSES}"
            )
        if self.web_min_device_memory_gb <= 0:
            raise ValueError(f"{self.artifact_id}: the web memory floor must be positive")
        required = ("version", "precision", "licence", "upstream_version", "provenance")
        for field_name in required:
            if not str(getattr(self, field_name)).strip():
                raise ValueError(f"{self.artifact_id}: {field_name} is required and is blank")

    @property
    def kind(self) -> str:
        return "image"

    @property
    def total_bytes(self) -> int:
        return sum(f.bytes for f in self.files)

    def file(self, file_name: str) -> ModelArtifactFile | None:
        return next((f for f in self.files if f.file_name == file_name), None)


ModelArtifact = ImageModelArtifact
_EXPORT_MANIFEST = (
    "s3://designrepo-media-626159998512/model-artifacts/trace-models-opset17/manifest.json"
)

IMAGE_MODEL_ARTIFACTS: tuple[ImageModelArtifact, ...] = (
    ImageModelArtifact(
        artifact_id="teed-biped-5-opset17",
        version="2026-12-12",
        role="edge",
        precision="fp32",
        min_device_class="SMALL_4GB",
        required_abis=(),
        web_min_device_memory_gb=2,
        web_requires_webgpu=False,
        licence=(
            "TEED code MIT (xavysp/TEED). Weights checkpoints/BIPED/5/5_model.pth: MIT under the "
            "BIPED licensor's written exception for released checkpoints (xavysp/MBIPED "
            "DATASET_LICENSE.md at 90927a3c). Owner confirmation pending (risk R2)."
        ),
        upstream_version=(
            "xavysp/TEED 40fa4b1391dc6424f88989d0ca75d5b592c8681d, checkpoints/BIPED/5/5_model.pth "
            "(249,139 bytes, SHA-256 "
            "0322caf70f588355aaaf59c2bf5872b21a4b7e9f679971a7a3bb1f69b56a01ba)"
        ),
        provenance=(
            "Exported to ONNX opset 17 by designer-portal trace-models-export.yml (run "
            "48865395904): fused output with sigmoid in the graph, input [1,3,H,W] BGR minus the "
            "BIPED mean, H and W multiples of 8. Matches PyTorch within 1.9e-6. Manifest: "
            f"{_EXPORT_MANIFEST}; checkpoint mirror model-artifacts/teed-biped-5-source/5_model.pth."
        ),
        files=(
            ModelArtifactFile(
                file_name="model.fp32.onnx",
                sha256="040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be",
                bytes=254_585,
            ),
        ),
    ),
    ImageModelArtifact(
        artifact_id="nafnet-sidd-width32-opset17",
        version="2026-12-12",
        role="denoise",
        precision="fp16-stored weights, fp32 compute",
        min_device_class="MID_6_TO_8GB",
        required_abis=("arm64-v8a",),
        web_min_device_memory_gb=8,
        web_requires_webgpu=True,
        licence=(
            "NAFNet code MIT, BasicSR portions Apache-2.0 (megvii-research/NAFNet). Weights "
            "NAFNet-SIDD-width32 carry no separate licence and are treated as MIT; trained from "
            "scratch on SIDD (MIT). Owner confirmation pending (risk R3)."
        ),
        upstream_version=(
            "megvii-research/NAFNet 2b4af71ebe098a92a75910c233a3965a3e93ede4, NAFNet-SIDD-width32 "
            "(116,861,841 bytes, SHA-256 "
            "89c70e808d1783b6c07911306e106aaf0d4f7f3da8c61078b99ff7f8929a26f4)"
        ),
        provenance=(
            "Exported to ONNX opset 17 by designer-portal trace-models-export.yml (run "
            "48865395904) with a scaled-reduction LayerNorm; weights stored as FP16 and cast to "
            "FP32 at load. Matches PyTorch within 3.8e-4 on a 256x256 tile. Input [1,3,T,T] RGB "
            f"0-1, T a multiple of 16. Manifest: {_EXPORT_MANIFEST}; checkpoint mirror "
            "model-artifacts/nafnet-sidd-width32-source/NAFNet-SIDD-width32.pth."
        ),
        files=(
            ModelArtifactFile(
                file_name="model.fp16.onnx",
                sha256="2ebb2a0b6787aac210c26b7e4fa971bf4bfafa29623d076844b75c3f913f3246",
                bytes=58_852_486,
            ),
        ),
    ),
    ImageModelArtifact(
        artifact_id="onnxruntime-web-1.31.1",
        version="2026-12-12",
        role="runtime",
        precision="WebAssembly",
        min_device_class="LOW_RAM",
        required_abis=(),
        web_min_device_memory_gb=2,
        web_requires_webgpu=False,
        licence="onnxruntime-web 1.31.1 (microsoft/onnxruntime), MIT.",
        upstream_version=(
            "npm onnxruntime-web 1.31.1: dist/ort-wasm-simd-threaded.wasm for the CPU build and "
            "dist/ort-wasm-simd-threaded.asyncify.wasm for the WebGPU build"
        ),
        provenance=(
            "Copied byte for byte from the npm package by .github/workflows/trace-ort-web.yml into "
            "model-artifacts/onnxruntime-web-1.31.1/. The trace worker hands the file to ONNX Runtime "
            "as wasmBinary after the digest check; only the small loader modules stay under /ort/ on "
            "the web host."
        ),
        files=(
            ModelArtifactFile(
                file_name="ort-wasm-simd-threaded.wasm",
                sha256="4b884c203b0fa48d057be3332c65513ff85aa3c5bddd6946acc0fab7ecda001d",
                bytes=14_848_852,
            ),
            ModelArtifactFile(
                file_name="ort-wasm-simd-threaded.asyncify.wasm",
                sha256="ca319e9539cd0f1e291cf56074760121eaf39650f5dbf84b6e52c07f4b2944ec",
                bytes=28_747_738,
            ),
        ),
    ),
)


def image_models_enabled() -> bool:
    return bool(getattr(get_settings(), "trace_image_models_enabled", False))


def offered_artifacts() -> tuple[ModelArtifact, ...]:
    return IMAGE_MODEL_ARTIFACTS if image_models_enabled() else ()


def offered_artifact_by_id(artifact_id: str) -> ModelArtifact | None:
    return next((a for a in offered_artifacts() if a.artifact_id == artifact_id), None)


def _unavailable_detail(artifact: ModelArtifact) -> str:
    return "This model isn't available to download right now."


def _try_later_detail(artifact: ModelArtifact) -> str:
    return "This model can't be downloaded right now. Try again later."


class ArtifactRefusal(str, Enum):
    NO_STORE_CONFIGURED = "NO_STORE_CONFIGURED"
    NOT_ON_DISK = "NOT_ON_DISK"
    NOT_A_FILE = "NOT_A_FILE"
    UNREADABLE = "UNREADABLE"
    WRONG_SIZE = "WRONG_SIZE"
    WRONG_DIGEST = "WRONG_DIGEST"


def store_root() -> Path | None:
    raw = (getattr(get_settings(), "model_artifact_dir", None) or "").strip()
    return Path(raw) if raw else None


def artifact_dir(artifact: ModelArtifact) -> Path | None:
    root = store_root()
    return None if root is None else root / artifact.artifact_id


_DIGEST_CACHE: OrderedDict[tuple[str, int, int, int], str] = OrderedDict()


def clear_digest_cache() -> None:
    _DIGEST_CACHE.clear()


def _sha256_of_file(path: Path) -> tuple[str, int]:
    digest = hashlib.sha256()
    read = 0
    with path.open("rb") as handle:
        while chunk := handle.read(_DIGEST_CHUNK_BYTES):
            digest.update(chunk)
            read += len(chunk)
    return digest.hexdigest(), read


async def file_digest(path: Path, stat: os.stat_result) -> tuple[str, int]:
    key = (str(path), stat.st_size, stat.st_mtime_ns, getattr(stat, "st_ctime_ns", 0))
    cached = _DIGEST_CACHE.get(key)
    if cached is not None:
        _DIGEST_CACHE.move_to_end(key)
        return cached, stat.st_size
    digest, read = await asyncio.to_thread(_sha256_of_file, path)
    if read == stat.st_size:
        _DIGEST_CACHE[key] = digest
        while len(_DIGEST_CACHE) > _DIGEST_CACHE_MAX_ENTRIES:
            _DIGEST_CACHE.popitem(last=False)
    return digest, read


@dataclass(frozen=True)
class FileVerdict:
    artifact: ModelArtifact
    spec: ModelArtifactFile
    path: Path | None = None
    stat: os.stat_result | None = None
    sha256: str | None = None
    refusal: ArtifactRefusal | None = None
    detail: str = ""

    @property
    def ready(self) -> bool:
        return self.refusal is None


@dataclass(frozen=True)
class ArtifactVerdict:
    artifact: ModelArtifact
    files: tuple[FileVerdict, ...]

    @property
    def ready(self) -> bool:
        return all(f.ready for f in self.files)

    @property
    def first_refusal(self) -> FileVerdict | None:
        return next((f for f in self.files if not f.ready), None)

    @property
    def total_bytes(self) -> int | None:
        if not self.ready:
            return None
        return sum(f.stat.st_size for f in self.files if f.stat is not None)


async def verify_file(artifact: ModelArtifact, spec: ModelArtifactFile) -> FileVerdict:
    root_dir = artifact_dir(artifact)
    if root_dir is None:
        return FileVerdict(
            artifact=artifact,
            spec=spec,
            refusal=ArtifactRefusal.NO_STORE_CONFIGURED,
            detail=_unavailable_detail(artifact),
        )

    path = root_dir / spec.file_name
    try:
        stat = await asyncio.to_thread(os.stat, path)
    except OSError as exc:
        if isinstance(exc, FileNotFoundError):
            return FileVerdict(
                artifact=artifact,
                spec=spec,
                path=path,
                refusal=ArtifactRefusal.NOT_ON_DISK,
                detail=_unavailable_detail(artifact),
            )
        logger.warning(
            "Model artifact %s/%s could not be stat'ed", artifact.artifact_id, spec.file_name
        )
        return FileVerdict(
            artifact=artifact,
            spec=spec,
            path=path,
            refusal=ArtifactRefusal.UNREADABLE,
            detail=_try_later_detail(artifact),
        )

    if not stat_module.S_ISREG(stat.st_mode):
        return FileVerdict(
            artifact=artifact,
            spec=spec,
            path=path,
            stat=stat,
            refusal=ArtifactRefusal.NOT_A_FILE,
            detail=_try_later_detail(artifact),
        )

    if stat.st_size != spec.bytes:
        logger.error(
            "Model artifact %s/%s is %d bytes on disk, published as %d — refusing to serve it",
            artifact.artifact_id,
            spec.file_name,
            stat.st_size,
            spec.bytes,
        )
        return FileVerdict(
            artifact=artifact,
            spec=spec,
            path=path,
            stat=stat,
            refusal=ArtifactRefusal.WRONG_SIZE,
            detail=_try_later_detail(artifact),
        )

    try:
        digest, read = await file_digest(path, stat)
    except OSError:
        logger.warning(
            "Model artifact %s/%s could not be read", artifact.artifact_id, spec.file_name
        )
        return FileVerdict(
            artifact=artifact,
            spec=spec,
            path=path,
            stat=stat,
            refusal=ArtifactRefusal.UNREADABLE,
            detail=_try_later_detail(artifact),
        )

    if read != stat.st_size or digest != spec.sha256:
        logger.error(
            "Model artifact %s/%s hashes to %s (%d bytes read), published as %s — refusing to "
            "serve it",
            artifact.artifact_id,
            spec.file_name,
            digest,
            read,
            spec.sha256,
        )
        return FileVerdict(
            artifact=artifact,
            spec=spec,
            path=path,
            stat=stat,
            sha256=digest,
            refusal=ArtifactRefusal.WRONG_DIGEST,
            detail=_try_later_detail(artifact),
        )

    return FileVerdict(artifact=artifact, spec=spec, path=path, stat=stat, sha256=digest)


async def verify_artifact(artifact: ModelArtifact) -> ArtifactVerdict:
    verdicts = [await verify_file(artifact, spec) for spec in artifact.files]
    return ArtifactVerdict(artifact=artifact, files=tuple(verdicts))
