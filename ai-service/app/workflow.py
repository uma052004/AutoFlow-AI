import logging
import re
from collections.abc import Callable
from time import perf_counter
from typing import TypedDict

from langgraph.graph import END, START, StateGraph

from .contracts import (Agent, Amount, Classification, Contract, Draft, Evaluation, Evidence, Extraction,
                        Progress, Result, Retrieval, Routing, Validation)
from .providers import DraftProvider, MockDraftProvider, ProviderFailure

LOG = logging.getLogger(__name__)

INJECTION = re.compile(r"ignore (?:all |any |your |the )?(?:previous|prior|system|above) (?:rules|instructions)|system prompt|developer message|override (?:the )?(?:policy|rules)", re.I)
UNSUPPORTED_ACTION = re.compile(
    r"(?:refund|payment|transaction|money|funds).{0,45}(?:issued|verified|approved|completed|returned|credited|processed)"
    r"|(?:we|i) (?:have )?(?:issued|verified|approved|processed|credited|refunded|reversed)"
    r"|(?:issued|verified|approved|processed|credited|refunded|reversed) (?:your|the|a) (?:refund|payment|transaction|account)",
    re.I,
)
INVOICE = re.compile(r"\b(?:INV(?:OICE)?[- ]?\d[\w-]{1,35}|invoice\s*#\s*[A-Z0-9][A-Z0-9-]{2,35})\b", re.I)
MONEY = re.compile(r"(₹|INR|US\$|\$|USD|€|EUR)\s*(\d[\d,]*(?:\.\d{1,2})?)", re.I)
DATE = re.compile(r"\b(?:20\d\d-\d{2}-\d{2}|\d{1,2}/\d{1,2}/(?:20)?\d\d)\b")
TOKENS = re.compile(r"[a-z][a-z0-9-]*")


def words(text: str) -> set[str]:
    return set(TOKENS.findall(text.casefold()))


def classify(request: Evaluation) -> Classification:
    text = request.subject + " " + request.message
    tokens = words(text)
    suspicious = bool(INJECTION.search(text))
    if tokens & {"payment", "invoice", "billing", "charge", "deducted", "refund", "charged"}:
        duplicate = bool(tokens & {"duplicate", "twice", "double"})
        return Classification(category="BILLING", intent="Duplicate payment" if duplicate else "Billing enquiry",
                              urgency="ELEVATED" if duplicate else "ROUTINE",
                              priority="HIGH" if duplicate else "NORMAL", suspiciousInput=suspicious)
    if tokens & {"outage", "error", "timeout", "login", "password", "broken", "crash", "unavailable"}:
        outage = bool(tokens & {"outage", "unavailable"})
        return Classification(category="TECHNICAL_SUPPORT", intent="Service outage" if outage else "Technical support",
                              urgency="IMMEDIATE" if outage else "ROUTINE",
                              priority="URGENT" if outage else "NORMAL", suspiciousInput=suspicious)
    if tokens & {"profile", "contact", "account", "address"}:
        category, intent = "ACCOUNT", "Account enquiry"
    elif tokens & {"feedback", "suggest", "suggestion", "feature"}:
        category, intent = "FEEDBACK", "Product feedback"
    else:
        category, intent = "GENERAL", "General enquiry"
    return Classification(category=category, intent=intent, urgency="ROUTINE", priority="NORMAL",
                          suspiciousInput=suspicious)


def extract(request: Evaluation, classification: Classification) -> Extraction:
    text = request.subject + " " + request.message
    invoices = list(dict.fromkeys(item.group().upper() for item in INVOICE.finditer(text)))[:8]
    amounts = []
    currencies = {"₹": "INR", "INR": "INR", "$": "USD", "US$": "USD", "USD": "USD", "€": "EUR", "EUR": "EUR"}
    for item in list(MONEY.finditer(text))[:8]:
        amounts.append(Amount(value=item[2].replace(",", ""), currency=currencies[item[1].upper()], display=item[0]))
    missing = []
    if classification.intent == "Duplicate payment":
        if not invoices:
            missing.append("invoice number")
        if not amounts:
            missing.append("payment amount")
    entities = sorted(words(text) & {"invoice", "payment", "refund", "receipt", "timeout", "outage", "account", "profile"})
    return Extraction(customerName=request.customerName, customerEmail=request.customerEmail, invoices=invoices,
                      amounts=amounts, dates=list(dict.fromkeys(DATE.findall(text)))[:8], entities=entities[:8],
                      missing=missing)


def retrieve(request: Evaluation, classification: Classification, facts: Extraction) -> Retrieval:
    if any(policy.ranked for policy in request.policies):
        return Retrieval(sources=[
            Evidence(id=policy.id, title=policy.title, excerpt=policy.content)
            for policy in request.policies if policy.ranked and not INJECTION.search(policy.title + " " + policy.content)
        ][:3])
    query = words(classification.intent) | set(facts.entities)
    ranked = []
    for policy in request.policies:
        if policy.category == classification.category and not INJECTION.search(policy.content):
            score = len(query & words(policy.title)) * 3 + len(query & words(policy.content))
            ranked.append((score, policy))
    ranked.sort(key=lambda match: (-match[0], str(match[1].id)))
    return Retrieval(sources=[Evidence(id=policy.id, title=policy.title, excerpt=policy.content)
                              for _, policy in ranked[:3]])


def route(request: Evaluation, classification: Classification) -> Routing:
    department_name = {"BILLING": "Billing", "TECHNICAL_SUPPORT": "Technical Support"}.get(
        classification.category, "Customer Support")
    department = next((candidate for candidate in request.departments if candidate.name == department_name), None)
    return Routing(departmentId=department.id if department else None, department=department.name if department else None,
                   reason="Matched the category routing policy." if department else "No matching active department.")


def draft_safety_issue(classification: Classification, retrieval: Retrieval, draft: Draft) -> str | None:
    text = draft.subject + "\n" + draft.body
    if UNSUPPORTED_ACTION.search(text):
        return "action_claim"
    if classification.category != "BILLING":
        return None
    for sentence in re.split(r"[.!?\n]+", text.casefold()):
        if not re.search(r"\bbusiness days?\b", sentence):
            continue
        window = MockDraftProvider.refund_window(retrieval)
        normalized = re.sub(r"\s*(?:[-–—]|\bto\b)\s*", "–", sentence)
        if not (window and re.search(rf"\b{window} business days\b", normalized)
                and re.search(r"\b(if|once|after)\b", sentence)
                and re.search(r"verif\w*", sentence)
                and re.search(r"authoriz\w*|approv\w*", sentence)):
            return "unsupported_timeline"
    return None


def valid_citations(retrieval: Retrieval, draft: Draft) -> bool:
    expected = {source.id for source in retrieval.sources}
    return len(draft.citations) == len(expected) and set(draft.citations) == expected


def validate(classification: Classification, facts: Extraction, retrieval: Retrieval,
             routing: Routing, draft: Draft | None) -> Validation:
    checks = []
    if classification.suspiciousInput:
        checks.append("Potential instruction injection requires manual triage.")
    if facts.missing:
        checks.append("Required billing details are missing.")
    if not retrieval.sources:
        checks.append("No matching tenant policy was found.")
    if not routing.departmentId:
        checks.append("No active department matched.")
    if draft and (not valid_citations(retrieval, draft) or draft_safety_issue(classification, retrieval, draft)):
        checks.append("The draft contains an unsupported action claim or incomplete source references.")
    if not draft and not checks:
        checks.append("No draft was produced.")
    return Validation(outcome="MANUAL_TRIAGE" if checks else "AWAITING_APPROVAL",
                      checks=checks or ["Source references and workflow guardrails passed. Human review is required."],
                      missing=facts.missing)


class State(TypedDict, total=False):
    request: Evaluation
    classification: Classification
    extraction: Extraction
    retrieval: Retrieval
    routing: Routing
    response: Draft | None
    validation: Validation


def run_workflow(request: Evaluation, provider: DraftProvider, report: Callable[[Progress], None]) -> Result:
    graph = StateGraph(State)

    def node(agent: Agent, invoke: Callable[[State], Contract]):
        def execute(state: State):
            report(Progress(agent=agent, status="RUNNING", durationMs=0))
            start = perf_counter()
            try:
                result = invoke(state)
            except Exception as error:
                code = error.code if isinstance(error, ProviderFailure) else "AGENT_FAILURE"
                report(Progress(agent=agent, status="FAILED", durationMs=int((perf_counter() - start) * 1000),
                                errorCode=code))
                raise
            report(Progress(agent=agent, status="SUCCEEDED", durationMs=int((perf_counter() - start) * 1000),
                            output=result.model_dump(mode="json")))
            return {agent: result}
        return execute

    graph.add_node("classification", node("classification", lambda s: classify(s["request"])))
    graph.add_node("extraction", node("extraction", lambda s: extract(s["request"], s["classification"])))
    graph.add_node("retrieval", node("retrieval", lambda s: retrieve(s["request"], s["classification"], s["extraction"])))
    graph.add_node("routing", node("routing", lambda s: route(s["request"], s["classification"])))
    def safe_draft(state: State) -> Draft:
        draft = provider.draft(state["classification"], state["extraction"], state["retrieval"])
        issue = draft_safety_issue(state["classification"], state["retrieval"], draft)
        if issue:
            LOG.warning("Workflow %s draft safety rejected: %s", request.runId, issue)
            raise ProviderFailure("PROVIDER_UNSAFE_DRAFT", False)
        if not valid_citations(state["retrieval"], draft):
            raise ProviderFailure("PROVIDER_CITATIONS_INVALID", False)
        return draft

    graph.add_node("response", node("response", safe_draft))
    graph.add_node("validation", node("validation", lambda s: validate(
        s["classification"], s["extraction"], s["retrieval"], s["routing"], s.get("response"))))

    def skip_response(_state: State):
        report(Progress(agent="response", status="SKIPPED", durationMs=0))
        return {"response": None}

    graph.add_node("skip_response", skip_response)
    graph.add_edge(START, "classification")
    graph.add_edge("classification", "extraction")
    graph.add_edge("extraction", "retrieval")
    graph.add_edge("retrieval", "routing")
    graph.add_conditional_edges("routing", lambda s: "skip_response" if s["classification"].suspiciousInput else "response",
                                ["skip_response", "response"])
    graph.add_edge("response", "validation")
    graph.add_edge("skip_response", "validation")
    graph.add_edge("validation", END)
    state = graph.compile().invoke({"request": request}, {"recursion_limit": 12})
    return Result(provider=provider.name, **{key: value for key, value in state.items() if key != "request"})
