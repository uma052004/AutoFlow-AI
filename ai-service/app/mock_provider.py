import re


class MockProvider:
    """Deterministic classification for local contract checks."""

    def classify(self, text: str) -> str:
        words = set(re.findall(r"[a-z]+", text.casefold()))
        if words & {"invoice", "billing", "charge", "refund"}:
            return "BILLING"
        if words & {"login", "outage", "password", "error"}:
            return "TECHNICAL_SUPPORT"
        return "UNKNOWN"
