import hmac
import logging
import os

import httpx
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, Field
from typing import Literal

from .mock_provider import MockProvider
from .contracts import Evaluation, Progress, Result
from .providers import ProviderFailure, configured_provider
from .workflow import run_workflow
from .knowledge import Query, Source, embed, index

app = FastAPI(title="AutoFlow AI internal service", version="0.1.0")
provider = MockProvider()
log = logging.getLogger(__name__)


class Sample(BaseModel):
    text: str = Field(min_length=1, max_length=2000)


class Recommendation(BaseModel):
    provider: Literal["mock"] = "mock"
    category: str
    requires_review: Literal[True] = True


@app.get("/health/live")
@app.get("/health/ready")
def health() -> dict[str, str]:
    return {"status": "UP"}


@app.post("/internal/v1/mock/classify")
def classify(sample: Sample) -> Recommendation:
    return Recommendation(category=provider.classify(sample.text))


def require_token(supplied: str) -> None:
    token = os.getenv("AI_INTERNAL_TOKEN", "")
    if len(token) < 32 or not hmac.compare_digest(token.encode(), supplied.encode()):
        raise HTTPException(403, detail={"code": "SERVICE_AUTH_REQUIRED"})


@app.post("/internal/v1/knowledge/index")
def index_knowledge(source: Source, x_autoflow_token: str = Header(default="")):
    require_token(x_autoflow_token)
    try:
        return index(source)
    except ProviderFailure as error:
        raise HTTPException(503 if error.retryable else 422, detail={"code": error.code}) from None


@app.post("/internal/v1/knowledge/embed")
def embed_query(query: Query, x_autoflow_token: str = Header(default="")):
    require_token(x_autoflow_token)
    try:
        profile, vectors = embed([query.text])
        return {"profile": profile, "embedding": vectors[0]}
    except ProviderFailure as error:
        raise HTTPException(503 if error.retryable else 422, detail={"code": error.code}) from None


@app.post("/internal/v1/runs/evaluate", response_model=Result)
def evaluate(request: Evaluation, x_autoflow_token: str = Header(default="")) -> Result:
    token = os.getenv("AI_INTERNAL_TOKEN", "")
    if len(token) < 32 or not hmac.compare_digest(token.encode(), x_autoflow_token.encode()):
        raise HTTPException(403, detail={"code": "SERVICE_AUTH_REQUIRED"})
    callback = os.getenv("AI_CALLBACK_URL", "http://backend:8080/internal/v1/workflow-progress")
    try:
        timeout = float(os.getenv("AI_PROGRESS_TIMEOUT_SECONDS", "3"))
        if not 1 <= timeout <= 10:
            raise ValueError("Invalid progress timeout")
        with httpx.Client(timeout=timeout, headers={"X-AutoFlow-Token": token}, follow_redirects=False) as client:
            def report(event: Progress) -> None:
                try:
                    response = client.post(callback, json={
                        "organizationId": str(request.organizationId), "runId": str(request.runId),
                        "lease": str(request.lease), "attempt": request.attempt, **event.model_dump(mode="json"),
                    })
                    response.raise_for_status()
                except httpx.HTTPStatusError as error:
                    log.warning("Workflow progress callback returned HTTP %d", error.response.status_code)
                    raise ProviderFailure("PROGRESS_UNAVAILABLE", True) from None
                except httpx.RequestError as error:
                    log.warning("Workflow progress callback failed: %s", type(error).__name__)
                    raise ProviderFailure("PROGRESS_UNAVAILABLE", True) from None

            return run_workflow(request, configured_provider(), report)
    except ProviderFailure as error:
        raise HTTPException(503 if error.retryable else 422, detail={"code": error.code}) from None
    except Exception:
        raise HTTPException(500, detail={"code": "WORKFLOW_FAILURE"}) from None
