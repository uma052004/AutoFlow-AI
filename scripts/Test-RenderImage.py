"""Run only against the loopback Render rehearsal and dedicated synthetic accounts."""

import http.client
import json
import os
import subprocess
import sys
import time
from urllib.parse import urlencode
from uuid import uuid4


class Client:
    latencies = []

    def __init__(self):
        self.cookie = None
        self.secure_cookie = False

    def request(self, path, status=200, *, method="GET", body=None, headers=None, csrf=True):
        request_headers = dict(headers or {})
        if method != "GET" and csrf:
            token = self.request("/api/v1/auth/csrf")
            request_headers[token["headerName"]] = token["token"]
        if self.cookie:
            request_headers["Cookie"] = self.cookie
        if isinstance(body, dict):
            body = json.dumps(body)
            request_headers["Content-Type"] = "application/json"
        # Keep the test client below the proxy's upstream timeout while allowing
        # a new session to contend with recovery work on the Free CPU quota.
        conn = http.client.HTTPConnection("127.0.0.1", 19000, timeout=55)
        began = time.monotonic()
        try:
            conn.request(method, path, body, request_headers)
            result = conn.getresponse()
            cookie = result.getheader("Set-Cookie", "")
            if cookie.startswith("JSESSIONID="):
                self.cookie = cookie.split(";", 1)[0]
                self.secure_cookie = all(flag in cookie.lower() for flag in ("secure", "httponly", "samesite=lax"))
            data = result.read()
            self.latencies.append(time.monotonic() - began)
            assert result.status == status, f"{method} {path}: expected {status}, got {result.status}"
            if data and "json" in result.getheader("Content-Type", ""):
                return json.loads(data)
            return data
        finally:
            conn.close()

    def login(self, email):
        self.request("/api/v1/auth/login", 204, method="POST",
                     body=urlencode({"email": email, "password": os.environ["RENDER_SMOKE_PASSWORD"]}),
                     headers={"Content-Type": "application/x-www-form-urlencoded"})
        assert self.secure_cookie
        return "/api/v1/orgs/" + self.request("/api/v1/me")["memberships"][0]["organizationId"]


def wait_for(check, label, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if result := check():
            return result
        time.sleep(1)
    raise AssertionError(label)


def main():
    if "--recovery-only" in sys.argv:
        operator = Client()
        north = operator.login("render-operator@example.test")
        verify_restart(operator, north, None, uuid4().hex)
        return

    public = Client()
    assert b"<title>AutoFlow AI</title>" in public.request("/")
    public.request("/healthz")
    for path in ("/actuator/health", "/v3/api-docs.yaml", "/swagger-ui/index.html",
                 "/internal/v1/workflow-progress", "/internal/v1/runs/evaluate"):
        public.request(path, 404)
    public.request("/api/v1/me", 401)
    public.request("/api/v1/auth/login", 403, method="POST", csrf=False)
    print("PASS landing, readiness, shielded internals, unauthenticated access and CSRF")

    operator, reviewer, harbor = Client(), Client(), Client()
    north = operator.login("render-operator@example.test")
    assert reviewer.login("render-reviewer@example.test") == north
    assert harbor.login("render-harbor@example.test") != north
    harbor.request(north + "/overview", 404)
    operator.request(north + "/overview")
    operator.request("/api/v1/me/preferences")
    operator.request(north + "/settings/departments", 403)
    print("PASS secure cookies, all three logins, workspace dashboard, settings and isolation")

    marker = "cloudfixture" + uuid4().hex
    evidence = f"{marker} duplicate payment refund invoice. Billing reviews invoice records before refund eligibility."
    doc = operator.request(north + "/knowledge/documents", 202, method="POST", body={
        "title": "Render synthetic refund policy " + marker, "category": "BILLING", "kind": "POLICY",
        "text": evidence, "chunkSize": 250, "overlap": 25,
    })
    doc_path = north + "/knowledge/documents/" + doc["document"]["id"]
    wait_for(lambda: operator.request(doc_path)["document"]["status"] == "READY", "Knowledge indexing did not finish")
    harbor.request(doc_path, 404)
    print("PASS synthetic Knowledge Base indexing and cross-tenant access restriction")

    enquiry = operator.request(north + "/enquiries", 201, method="POST", headers={"Idempotency-Key": str(uuid4())}, body={
        "customerName": "Synthetic Test Customer", "customerEmail": "render-customer@example.test",
        "subject": "Duplicate payment " + marker, "message": evidence + " I paid USD 12 twice for invoice INV-2026-2049.",
        "source": "WEB", "category": "GENERAL", "priority": "NORMAL",
    })["enquiry"]
    case_path = north + "/enquiries/" + enquiry["id"]
    run = operator.request(case_path + "/runs", 202, method="POST", headers={"Idempotency-Key": str(uuid4())})["run"]
    run_path = north + "/runs/" + run["id"]

    def completed():
        detail = operator.request(run_path)
        assert detail["run"]["state"] != "FAILED", detail["run"].get("errorCode")
        return detail if detail["run"]["state"] == "SUCCEEDED" else None

    detail = wait_for(completed, "Workflow did not finish")
    result = detail["run"]["result"]
    assert len(detail["steps"]) == 6 and result["provider"] == "mock"
    assert result["classification"]["category"] == "BILLING" and result["routing"]["department"] == "Billing"
    assert result["response"]["citations"] and result["validation"]["requiresHumanApproval"]
    assert any(marker in source["excerpt"] for source in result["retrieval"]["sources"])
    harbor.request(run_path, 404)
    operator.request(north + "/runs")
    print("PASS enquiry creation, Assistants execution data, workflow, scoped citations and internal progress")

    pending = operator.request(case_path)
    approval_path = north + "/approvals/" + pending["approvalId"]
    approval = reviewer.request(approval_path)
    payload = {"version": approval["version"], "revision": approval["revision"], "decision": "APPROVE"}
    operator.request(approval_path + "/decisions", 403, method="POST", body=payload)
    reviewed = reviewer.request(approval_path + "/decisions", method="POST", body=payload)
    assert reviewed["state"] == "APPROVED" and operator.request(case_path)["enquiry"]["status"] == "APPROVED"
    operator.request(north + "/analytics/dashboard")
    operator.request(north + "/audit-events")
    print("PASS role-scoped approval, persisted enquiry state, Reports & Insights and Activity Logs")
    latencies = sorted(Client.latencies)
    median = latencies[len(latencies) // 2]
    print(f"HTTP latency across {len(latencies)} completed requests: median {median:.2f}s; max {latencies[-1]:.2f}s")
    if "--recover" in sys.argv:
        verify_restart(operator, north, case_path, marker)


def verify_restart(operator, north, approved_case, marker):
    container = "autoflow-render-smoke"
    internal = """
import os, signal
from pathlib import Path
from urllib.request import Request, urlopen
from urllib.error import HTTPError
try:
    urlopen(Request('http://127.0.0.1:8000/internal/v1/knowledge/embed',
                    data=b'{"text":"synthetic"}', headers={'Content-Type':'application/json'}))
    raise AssertionError('Missing token was accepted')
except HTTPError as error:
    assert error.code == 403
for proc in Path('/proc').iterdir():
    if proc.name.isdecimal() and int(proc.name) != os.getpid():
        try:
            command = (proc / 'cmdline').read_bytes().split(b'\\0')
            if command[:4] == [b'python', b'-m', b'uvicorn', b'app.main:app']:
                os.kill(int(proc.name), signal.SIGSTOP)
                break
        except FileNotFoundError:
            continue
else:
    raise AssertionError('AI process unavailable')
"""
    subprocess.run(["docker", "exec", container, "python", "-c", internal], check=True)
    print("PASS missing AI service token rejected on loopback")
    case = operator.request(north + "/enquiries", 201, method="POST", headers={"Idempotency-Key": str(uuid4())}, body={
        "customerName": "Synthetic Restart Customer", "customerEmail": "render-restart@example.test",
        "subject": "Restart recovery duplicate payment " + marker,
        "message": "I paid USD 12 twice for invoice INV-2026-2049. Please review the duplicate payment.",
        "source": "WEB", "category": "GENERAL", "priority": "NORMAL",
    })["enquiry"]
    run = operator.request(north + "/enquiries/" + case["id"] + "/runs", 202, method="POST",
                           headers={"Idempotency-Key": str(uuid4())})["run"]
    path = north + "/runs/" + run["id"]
    wait_for(lambda: operator.request(path)["run"]["state"] == "RUNNING", "Run did not acquire a lease")
    print("Pre-restart cgroup workload peak bytes and CPU counters", flush=True)
    subprocess.run(["docker", "exec", container, "cat", "/sys/fs/cgroup/memory.peak",
                    "/sys/fs/cgroup/cpu.stat", "/sys/fs/cgroup/memory.events"], check=True)
    subprocess.run(["docker", "kill", container], check=True, stdout=subprocess.DEVNULL)
    if "--diagnostic-restart" in sys.argv:
        subprocess.run(["docker", "update", "--cpus", "0.5", container], check=True, stdout=subprocess.DEVNULL)
        print("Recovery diagnostic uses 0.5 CPU for startup")
    start = time.monotonic()
    subprocess.run(["docker", "start", container], check=True, stdout=subprocess.DEVNULL)

    def ready():
        try:
            Client().request("/healthz")
            return True
        except (OSError, AssertionError, http.client.HTTPException):
            return False

    wait_for(ready, "Restart did not become ready", timeout=660)
    print(f"PASS restart readiness in {time.monotonic() - start:.1f}s")
    if "--diagnostic-restart" in sys.argv:
        subprocess.run(["docker", "update", "--cpus", "0.1", container], check=True, stdout=subprocess.DEVNULL)
    operator.request("/api/v1/me", 401)
    signing_in = time.monotonic()
    assert operator.login("render-operator@example.test") == north
    print(f"PASS old session rejected; fresh sign-in and workspace read in {time.monotonic() - signing_in:.2f}s")
    if approved_case:
        assert operator.request(approved_case)["enquiry"]["status"] == "APPROVED"

    def recovered():
        detail = operator.request(path)
        state = detail["run"]
        assert state["state"] != "FAILED", state["errorCode"]
        return detail if state["state"] == "SUCCEEDED" else None

    detail = wait_for(recovered, "Leased workflow did not recover", timeout=180)
    assert detail["run"]["attempts"] == 2
    successful = [step for step in detail["steps"] if step["status"] == "SUCCEEDED"]
    assert len(successful) == 6 and all(step["attempt"] == 2 for step in successful)
    case_path = north + "/enquiries/" + case["id"]
    assert [item["id"] for item in operator.request(case_path + "/runs")] == [run["id"]]
    recovered_case = operator.request(case_path)
    assert recovered_case["enquiry"]["status"] == "AWAITING_APPROVAL"
    assert recovered_case["approvalId"] == run["id"]
    reviewer = Client()
    assert reviewer.login("render-reviewer@example.test") == north
    approval = reviewer.request(north + "/approvals/" + recovered_case["approvalId"])
    assert approval["state"] == "PENDING"
    assert sum(item["action"] == "SUBMITTED" for item in approval["history"]) == 1
    harbor = Client()
    assert harbor.login("render-harbor@example.test") != north
    harbor.request(path, 404)
    print("PASS same job recovered on attempt 2 with six successful steps, one run, one approval, and tenant isolation")


if __name__ == "__main__":
    main()
