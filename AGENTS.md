# AutoFlow AI repository instructions

- Keep work scoped to this repository. The owner approved Phase 6 human approvals. Wait for approval before delivery or subsequent phases.
- Read the relevant design documents before changing contracts. Update affected documentation when an approved implementation changes a decision.
- Organize Spring code by business capability. Keep domain rules independent of HTTP, persistence and AI providers. Keep the Python graph behind a versioned internal contract.
- Derive tenant access from authenticated memberships. Apply tenant scope to foreign keys, queries, background jobs, retrieval and analytics. Test with at least two tenants.
- Require explicit human approval for each exact external communication. No template, role or delivery adapter may waive this gate. Keep email credentials and execution outside the AI service. Record decisions and execution outcomes in the audit trail.
- Use synthetic fixtures and the deterministic mock provider by default. Keep secrets in environment configuration and document names in a sanitized example file.
- Use PowerShell-compatible examples and the committed Maven Wrapper. Keep dependency versions and lockfiles reproducible. Cover Java domain rules with JUnit and Mockito and Python graph behavior with Pytest.
- Obtain owner approval before global installs, publishing, deployment or paid API calls.
