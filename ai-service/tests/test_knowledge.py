import base64
import io

import pytest
from pypdf import PdfWriter
from pypdf.generic import (DecodedStreamObject, DictionaryObject, NameObject)

from app.knowledge import Source, chunks, extract, index, mock_vector
from app.providers import ProviderFailure


def test_pdf_text_and_utf8_extraction():
    writer = PdfWriter()
    page = writer.add_blank_page(width=300, height=300)
    font = DictionaryObject({NameObject("/Type"): NameObject("/Font"),
        NameObject("/Subtype"): NameObject("/Type1"), NameObject("/BaseFont"): NameObject("/Helvetica")})
    page[NameObject("/Resources")] = DictionaryObject({
        NameObject("/Font"): DictionaryObject({NameObject("/F1"): font})})
    stream = DecodedStreamObject()
    stream.set_data(b"BT /F1 12 Tf 10 100 Td (Refund evidence) Tj ET")
    page[NameObject("/Contents")] = writer._add_object(stream)
    output = io.BytesIO()
    writer.write(output)
    assert extract("pdf", output.getvalue()) == "Refund evidence"
    assert extract("md", "# Refund policy".encode()) == "# Refund policy"


def test_chunks_overlap_and_embeddings_are_deterministic(monkeypatch):
    text = "refund " * 110
    parts = chunks(text, 200, 30)
    assert len(parts) > 2
    assert all(0 < len(part) <= 200 for part in parts)
    assert parts[0][-30:] == parts[1][:30]
    vec = mock_vector("refund evidence")
    assert vec == mock_vector("refund evidence")
    assert len(vec) == 384
    assert sum(x*x for x in vec) == pytest.approx(1)
    monkeypatch.setenv("AI_EMBEDDING_PROVIDER", "mock")
    result = index(Source(format="txt",data=base64.b64encode(text.encode()).decode(),size=200,overlap=30))
    assert result["profile"] == "mock-hash-384-v1"
    assert len(result["chunks"]) == len(parts)


@pytest.mark.parametrize(("kind","content"), [("pdf", b"%PDF-1.7 broken"), ("txt", b"  "), ("md", b"\x00"), ("zip", b"invalid")])
def test_index_rejects_malformed_or_empty_content(kind, content):
    with pytest.raises(ProviderFailure) as exc:
        index(Source(format=kind,data=base64.b64encode(content).decode(),size=200,overlap=0))
    assert exc.value.code == "INVALID_OR_EMPTY_DOCUMENT"
    assert not exc.value.retryable


def test_remote_vectors_with_local_transport(monkeypatch):
    import httpx
    from app.knowledge import embed

    monkeypatch.setenv("AI_EMBEDDING_PROVIDER", "remote")
    monkeypatch.setenv("AI_EMBEDDING_ENDPOINT", "https://embeddings.example.test/v1/embeddings")
    monkeypatch.setenv("AI_EMBEDDING_MODEL", "test-vector")
    monkeypatch.setenv("AI_EMBEDDING_API_KEY", "test-key")
    client = httpx.Client
    transport = httpx.MockTransport(lambda request: httpx.Response(
        200, json={"data": [{"index": 0, "embedding": [1.0] + [0.0] * 383}]}))
    monkeypatch.setattr("app.knowledge.httpx.Client", lambda **options: client(transport=transport, **options))
    profile, vectors = embed(["refund procedure"])
    assert profile.startswith("remote-384-")
    assert len(vectors[0]) == 384
