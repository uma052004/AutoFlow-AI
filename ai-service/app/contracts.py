from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field

Category = Literal["BILLING", "TECHNICAL_SUPPORT", "ACCOUNT", "FEEDBACK", "GENERAL"]
Agent = Literal["classification", "extraction", "retrieval", "routing", "response", "validation"]


class Contract(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Policy(Contract):
    id: UUID
    title: str = Field(min_length=1, max_length=180)
    category: Category
    content: str = Field(min_length=1, max_length=2500)
    ranked: bool = False


class Department(Contract):
    id: UUID
    name: str = Field(min_length=1, max_length=120)


class Evaluation(Contract):
    organizationId: UUID
    runId: UUID
    lease: UUID
    attempt: int = Field(ge=1, le=3)
    subject: str = Field(min_length=1, max_length=180)
    message: str = Field(min_length=1, max_length=10000)
    customerName: str = Field(min_length=1, max_length=120)
    customerEmail: str = Field(min_length=3, max_length=254)
    policies: list[Policy] = Field(max_length=20)
    departments: list[Department] = Field(max_length=30)


class Classification(Contract):
    category: Category
    intent: str = Field(max_length=120)
    urgency: Literal["ROUTINE", "ELEVATED", "IMMEDIATE"]
    priority: Literal["NORMAL", "HIGH", "URGENT"]
    suspiciousInput: bool


class Amount(Contract):
    value: str
    currency: Literal["INR", "USD", "EUR"]
    display: str


class Extraction(Contract):
    customerName: str
    customerEmail: str
    invoices: list[str] = Field(max_length=8)
    amounts: list[Amount] = Field(max_length=8)
    dates: list[str] = Field(max_length=8)
    entities: list[str] = Field(max_length=8)
    missing: list[str] = Field(max_length=8)


class Evidence(Contract):
    id: UUID
    title: str = Field(max_length=180)
    excerpt: str = Field(max_length=2500)


class Retrieval(Contract):
    sources: list[Evidence] = Field(max_length=3)


class Routing(Contract):
    departmentId: UUID | None
    department: str | None
    reason: str = Field(max_length=240)


class Draft(Contract):
    subject: str = Field(min_length=1, max_length=180)
    body: str = Field(min_length=1, max_length=2500)
    citations: list[UUID] = Field(max_length=3)


class Validation(Contract):
    outcome: Literal["AWAITING_APPROVAL", "MANUAL_TRIAGE"]
    checks: list[str] = Field(max_length=8)
    missing: list[str] = Field(max_length=8)
    requiresHumanApproval: Literal[True] = True


class Result(Contract):
    provider: Literal["mock", "llm"]
    classification: Classification
    extraction: Extraction
    retrieval: Retrieval
    routing: Routing
    response: Draft | None
    validation: Validation


class Progress(Contract):
    agent: Agent
    status: Literal["RUNNING", "SUCCEEDED", "FAILED", "SKIPPED"]
    durationMs: int = Field(ge=0)
    output: dict | None = None
    errorCode: str | None = None
