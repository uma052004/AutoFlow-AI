import base64
import hashlib
import io
import math
import os
import re
from urllib.parse import urlsplit

import httpx
from pydantic import Field

from .contracts import Contract
from .providers import ProviderFailure

DIMENSIONS = 384


class Source(Contract):
    format: str
    data: str = Field(max_length=2_800_000)
    size: int = Field(ge=200, le=2000)
    overlap: int = Field(ge=0, le=300)


class Query(Contract):
    text: str = Field(min_length=1, max_length=3000)


def extract(kind: str, raw: bytes) -> str:
    if len(raw) > 2_000_000:
        raise ValueError("File exceeds the size limit")
    if kind == "pdf":
        if not raw.startswith(b"%PDF-"):
            raise ValueError("Invalid PDF")
        from pypdf import PdfReader

        reader = PdfReader(io.BytesIO(raw))
        if reader.is_encrypted or len(reader.pages) > 40:
            raise ValueError("PDF must be unencrypted and at most 40 pages")
        parts, length = [], 0
        for page in reader.pages:
            text = page.extract_text()
            length += len(text)
            if length > 80_000:
                raise ValueError("Extracted text exceeds the limit")
            parts.append(text)
        text = "\n\n".join(parts)
    elif kind in {"txt", "md"}:
        text = raw.decode("utf-8-sig")
    else:
        raise ValueError("Unsupported file")
    if not text.strip() or len(text) > 80_000 or re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f]", text):
        raise ValueError("A nonempty text document is required")
    return text.strip()


def chunks(text: str, size: int, overlap: int) -> list[str]:
    if overlap >= size:
        raise ValueError("Overlap must be smaller than the chunk size")
    output = []
    start = 0
    while start < len(text):
        end = min(len(text), start + size)
        if end < len(text):
            boundary = text.rfind(" ", start + size // 2, end)
            if boundary > start + overlap:
                end = boundary
        chunk = text[start:end].strip()
        if chunk:
            output.append(chunk)
        if end == len(text):
            break
        start = end - overlap
    return output


def mock_vector(text: str) -> list[float]:
    vector = [0.0] * DIMENSIONS
    for token in re.findall(r"[^\W_]+", text.casefold()):
        num = int.from_bytes(hashlib.blake2b(token.encode(), digest_size=4).digest())
        vector[num % DIMENSIONS] += 1 if num & 512 else -1
    norm = math.sqrt(sum(value * value for value in vector))
    if norm == 0:
        return [0.0] * (DIMENSIONS - 1) + [1.0]
    return [value / norm for value in vector]


def embed(texts: list[str]) -> tuple[str, list[list[float]]]:
    mode = os.getenv("AI_EMBEDDING_PROVIDER", "mock")
    if mode == "mock":
        return "mock-hash-384-v1", [mock_vector(text) for text in texts]
    endpoint = os.getenv("AI_EMBEDDING_ENDPOINT", "")
    model = os.getenv("AI_EMBEDDING_MODEL", "")
    key = os.getenv("AI_EMBEDDING_API_KEY", "")
    uri = urlsplit(endpoint)
    if mode != "remote" or uri.scheme != "https" or not uri.hostname or uri.username or uri.password or not model or not key:
        raise ProviderFailure("EMBEDDING_CONFIGURATION", False)
    try:
        with httpx.Client(timeout=12, follow_redirects=False) as client:
            vectors = []
            for start in range(0, len(texts), 32):
                batch = texts[start:start+32]
                response = client.post(endpoint, headers={"Authorization": "Bearer " + key},
                    json={"model": model, "input": batch, "dimensions": DIMENSIONS})
                if response.status_code == 429 or response.status_code >= 500:
                    raise ProviderFailure("EMBEDDING_UNAVAILABLE", True)
                response.raise_for_status()
                rows = sorted(response.json()["data"], key=lambda row: row["index"])
                if [row["index"] for row in rows] != list(range(len(batch))):
                    raise ValueError()
                for row in rows:
                    values = row["embedding"]
                    if len(values) != DIMENSIONS or not all(math.isfinite(value) for value in values) or not any(values):
                        raise ValueError()
                    vectors.append(values)
        profile = hashlib.sha256((endpoint + "\n" + model).encode()).hexdigest()[:24]
        return "remote-384-" + profile, vectors
    except httpx.TransportError:
        raise ProviderFailure("EMBEDDING_UNAVAILABLE", True) from None
    except (ValueError, KeyError, TypeError, httpx.HTTPStatusError):
        raise ProviderFailure("EMBEDDING_INVALID_RESPONSE", False) from None


def index(source: Source) -> dict:
    try:
        text = extract(source.format, base64.b64decode(source.data, validate=True))
        parts = chunks(text, source.size, source.overlap)
    except Exception:
        raise ProviderFailure("INVALID_OR_EMPTY_DOCUMENT", False) from None
    if len(parts) > 400:
        raise ProviderFailure("TOO_MANY_CHUNKS", False)
    profile, vectors = embed(parts)
    return {"preview": text, "profile": profile,
            "chunks": [{"content": part, "embedding": vector} for part, vector in zip(parts, vectors, strict=True)]}
