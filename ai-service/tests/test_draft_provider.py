import json

import httpx
import pytest

from app.providers import OpenAICompatibleDraftProvider, ProviderFailure
from app.workflow import classify, extract, retrieve
from test_workflow import case


def completion(content, finish_reason="stop"):
    return httpx.Response(200, json={
        "choices": [{"message": {"content": content}, "finish_reason": finish_reason}]
    })


@pytest.mark.parametrize(("response", "code", "retryable"), [
    (httpx.Response(401), "PROVIDER_AUTHENTICATION", False),
    (httpx.Response(403), "PROVIDER_AUTHENTICATION", False),
    (httpx.Response(400), "PROVIDER_REQUEST_REJECTED", False),
    (httpx.Response(429), "PROVIDER_RATE_LIMITED", True),
    (httpx.Response(503), "PROVIDER_UNAVAILABLE", True),
    (httpx.Response(408), "PROVIDER_TIMEOUT", True),
    (httpx.Response(200, content=b""), "PROVIDER_EMPTY_RESPONSE", False),
    (httpx.Response(200, content=b"{"), "PROVIDER_INVALID_JSON", False),
    (httpx.Response(200, json={"choices": []}), "PROVIDER_RESPONSE_STRUCTURE", False),
    (completion({"subject": "Unexpected object"}), "PROVIDER_RESPONSE_STRUCTURE", False),
    (completion(None), "PROVIDER_EMPTY_RESPONSE", False),
    (completion("  "), "PROVIDER_EMPTY_RESPONSE", False),
    (completion("{", "length"), "PROVIDER_INCOMPLETE_RESPONSE", False),
    (completion("{"), "PROVIDER_INVALID_JSON", False),
    (completion('{"subject":"Missing fields"}'), "PROVIDER_SCHEMA_INVALID", False),
    (completion('{"subject":"Billing","body":" ","citations":[]}'), "PROVIDER_SCHEMA_INVALID", False),
])
def test_provider_response_failures(response, code, retryable):
    with pytest.raises(ProviderFailure) as error:
        OpenAICompatibleDraftProvider.parse_response(response)
    assert (error.value.code, error.value.retryable) == (code, retryable)


@pytest.mark.parametrize(("transport_error", "code"), [
    (None, None),
    (httpx.ReadTimeout, "PROVIDER_TIMEOUT"),
    (httpx.ConnectError, "PROVIDER_UNAVAILABLE"),
])
def test_groq_draft_payload_and_transport(monkeypatch, transport_error, code):
    item = case()
    classification = classify(item)
    facts = extract(item, classification)
    evidence = retrieve(item, classification, facts)
    original = httpx.Client

    def respond(request):
        payload = json.loads(request.content)
        assert payload["max_completion_tokens"] == 1024
        assert "max_tokens" not in payload
        assert payload["reasoning_effort"] == "low"
        assert payload["response_format"] == {"type": "json_object"}
        assert item.customerEmail not in payload["messages"][1]["content"]
        if transport_error:
            raise transport_error("synthetic transport error")
        return completion(json.dumps({
            "subject": "Billing enquiry",
            "body": "Billing can review the invoice and the reported duplicate charge.",
            "citations": [str(evidence.sources[0].id)],
        }))

    monkeypatch.setattr("app.providers.httpx.Client",
        lambda **options: original(transport=httpx.MockTransport(respond), **options))
    provider = OpenAICompatibleDraftProvider(
        "https://api.groq.com/openai/v1/chat/completions", "openai/gpt-oss-20b", "test-key")
    if not transport_error:
        assert provider.draft(classification, facts, evidence).citations == [evidence.sources[0].id]
    else:
        with pytest.raises(ProviderFailure) as error:
            provider.draft(classification, facts, evidence)
        assert (error.value.code, error.value.retryable) == (code, True)


def test_http_diagnostics_exclude_provider_body(caplog):
    response = httpx.Response(400, json={"error": {"message": "synthetic-confidential-content"}})
    with pytest.raises(ProviderFailure):
        OpenAICompatibleDraftProvider.parse_response(response)
    assert "HTTP 400" in caplog.text
    assert "synthetic-confidential-content" not in caplog.text
