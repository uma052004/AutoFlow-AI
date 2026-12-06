import pytest
from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)


@pytest.mark.parametrize("path", ["/health/live", "/health/ready"])
def test_health(path):
    assert client.get(path).json() == {"status": "UP"}


@pytest.mark.parametrize(("text", "category"), [
    ("Duplicate charge on my invoice", "BILLING"),
    ("I cannot login", "TECHNICAL_SUPPORT"),
    ("General question", "UNKNOWN"),
])
def test_mock_classification(text, category):
    expected = {"provider": "mock", "category": category, "requires_review": True}
    for _ in range(2):
        assert client.post("/internal/v1/mock/classify", json={"text": text}).json() == expected


def test_invalid_input():
    assert client.post("/internal/v1/mock/classify", json={"text": ""}).status_code == 422
