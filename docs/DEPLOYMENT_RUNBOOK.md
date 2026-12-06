# Deployment and credential runbook

## Local credential rotation

Treat the previously exposed PostgreSQL passwords, demo password and shared AI token as compromised. The steps below require the owner's approval and a maintenance window. They interrupt local sessions and temporarily stop workflow processing.

1. Keep the current Docker volume. Record service health and create an encrypted logical backup. Verify a restore on separate storage before rotating. Use the backup commands below with the base `docker compose` configuration for the local stack.
2. Generate distinct replacement credentials in a password manager for PostgreSQL `postgres`, `autoflow_owner` and `autoflow_app`, the demo password, and the shared AI token. Generate at least 32 random bytes for the token. Keep the replacements out of shell history and chat. Store the PostgreSQL credentials and token as single-line values. A hexadecimal encoding avoids Compose interpolation and quoting issues.
3. Let active workflows reach a terminal state, then run `docker compose stop backend ai`. Leave the database running.
4. Open `docker compose exec db psql -X -U postgres -d autoflow`. Run each command below and enter the corresponding replacement in the hidden prompts. `\password` updates the actual role in the existing cluster. Confirm each command succeeds before leaving the session.

   ```text
   \password postgres
   \password autoflow_owner
   \password autoflow_app
   \q
   ```

5. In the ignored local `.env`, set `POSTGRES_PASSWORD`, `DB_OWNER_PASSWORD`, and `DB_APP_PASSWORD` to their corresponding new role values, and set `AI_INTERNAL_TOKEN` and `DEMO_PASSWORD` to their new values. Clear any PowerShell environment overrides for the changed keys. The PostgreSQL entrypoint applies initialization variables only on a new cluster. The demo seeder rehashes the configured password for the three built-in local accounts on backend restart. Handle any separately created accounts through their own credential reset procedure.
6. Run `docker compose up -d --force-recreate --wait db ai backend`. The new backend invalidates its previous in-memory sessions. Check all four services and run `pwsh -NoProfile -File scripts/Test-LocalStack.ps1`. Verify the new demo login and the existing live run from the workspace. To test AI service authentication after rotation without inference, use a synthetic request that the workflow skips for instruction injection or run the workflow suite in an explicitly selected simulated environment. Revoke the prior Groq key in the provider dashboard only if it was exposed or rotation has been approved.
7. If any service fails, keep writes paused while correcting the secret mismatch. Verify the role in PostgreSQL and the matching secret source. If a second reset is required, generate a fresh value. Keep logs restricted and record only health, exit statuses, and secret names.

## Deploy the production Compose profile after approval

Start with a single Linux VM with 2 vCPU and 4 GiB RAM. This is an initial sizing estimate. Build on a larger machine if the Java or frontend build exhausts memory, and measure peak memory, database growth and request latency before committing to a host size.

1. Obtain approval for the host and domain. Install supported Docker Engine and Compose on the approved host. Restrict SSH to the operator network. Point the domain's DNS at the VM and allow inbound TCP 80 and 443 for the HTTPS edge. Leave application and database ports closed. Copy only reviewed project source and dependency locks to the host. Exclude developer data, credentials, backups and generated artifacts.
2. Copy `.env.production.example` to `.env.production` in the release directory. On Linux, run `chmod 600 .env.production`. Use distinct production secrets, set the public DNS name in `APP_DOMAIN` and the ACME contact email in `TLS_IDENTITY`. Compose already sets secure cookie flags and disables public Swagger and demo provisioning. Keep the provider in simulated mode for the first deployment. A hosted drafting key belongs in a restricted secret store or an operator-only environment file. Access to Docker is equivalent to host administrative access, including access to injected container environment values.
3. From the release directory, validate and start the stack:

   ```powershell
   docker compose --env-file .env.production -f compose.production.yaml config --quiet
   docker compose --env-file .env.production -f compose.production.yaml up -d --build --wait
   docker compose --env-file .env.production -f compose.production.yaml ps
   ```

   Use `config --quiet`. The expanded configuration contains secrets. The standalone manifest creates a separate project and volume. It applies Flyway migrations with the owner role and uses the restricted app role at runtime. Run the same sequence in staging first, including a backup and restore rehearsal. Keep the release private to operators during identity provisioning.
4. Provision an initial verified account, organization and active membership through an authorized database operator. Use a BCrypt hash generated offline with cost 12 and the schema in `V1__tenant_foundation.sql`. Review the operator's inputs and SQL before executing. The application has no production enrollment or password reset UI. For an existing eligible member, run the audited first-admin bootstrap below. Then grant only the required operator, approver and auditor roles through Settings. Use separate named users when demonstrating segregation of duties. Never reuse the built-in demo identities or their password in production. A restore from development requires explicit removal of demo access and a data review before exposure.

   For a fresh installation, the database operator can supply these psql variables from a restricted input file or approved secret store. Verify the person's identity before setting `verified_at`. Keep the password hash out of shell arguments, database query logs, and version control. Run the inserts in a single transaction with `ON_ERROR_STOP`.

   ```sql
   BEGIN;
   INSERT INTO organizations (id, slug, name)
   VALUES (gen_random_uuid(), :'workspace_slug', :'workspace_name') RETURNING id AS org_id \gset
   INSERT INTO users (id, email, password_hash, verified_at)
   VALUES (gen_random_uuid(), lower(btrim(:'verified_email')), :'bcrypt_hash', clock_timestamp())
   RETURNING id AS user_id \gset
   INSERT INTO memberships (org_id, user_id) VALUES (:'org_id', :'user_id');
   COMMIT;
   ```

   ```powershell
   Get-Content -Raw scripts/Provision-FirstWorkspaceAdmin.sql |
     docker compose --env-file .env.production -f compose.production.yaml exec -T db psql -X -U postgres -d autoflow -v workspace=approved-slug -v email=operator@example.com
   ```

5. Check certificate validity, the HTTP redirect, Secure/HttpOnly/SameSite=Lax cookies, CSRF enforcement, authorization and a complete synthetic workflow. From outside the host, verify that Swagger, Actuator and the internal callback are inaccessible. Review the error telemetry and configure certificate expiration, disk capacity, readiness and backup alerts.
6. If live drafting is later approved for the deployment, use a separate capped or Free-plan provider project and only synthetic evidence for demonstrations. Configure `AI_PROVIDER=llm`, `AI_LLM_ENDPOINT`, `AI_LLM_MODEL`, and `AI_LLM_API_KEY`. Recreate the AI service with `docker compose --env-file .env.production -f compose.production.yaml up -d --no-deps --force-recreate --wait ai` and verify one workflow. The app keeps embeddings local. Restrict VM outbound traffic to approved destinations if required by the hosting policy.

## Exposure and usage limits

Caddy terminates HTTPS and overwrites the private client IP header. Nginx serves the frontend and proxies relative `/api` requests on the same origin. Only Caddy publishes network ports. Backend and AI traffic stays on the application network, and PostgreSQL is on a separate internal network. Only AI uses the dedicated provider egress network. A remote managed database requires a separate Compose adaptation, allowlisting and JDBC TLS with hostname verification.

The edge limits login and workflow starts per client IP and limits new workflow starts across the instance. Spring retains its CSRF checks and existing login guard. Spring sees the reverse proxy as the immediate client, so the process-local guard also limits sign-in attempts in aggregate for this single instance. The worker retains bounded attempts, and the AI adapter limits each request's time and output. Edge limits count HTTP admissions. They do not meter provider cost or queued workflow execution. Per-tenant quotas, durable distributed limits, and application-level spend accounting are out of scope. Set provider project limits and monitor usage before enabling live mode.

Readiness endpoints are checked inside containers. They do not make provider inference calls. The production proxy blocks public Swagger, Actuator, and internal callback paths. API diagnostics expose fixed error codes and Spring's default error payload excludes exceptions, stack traces, binding errors, and exception messages.

## Backups and recovery

The DB uses a named volume. A volume survives container recreation but does not protect against VM or disk loss. Schedule daily encrypted off-host logical backups with retention and test a restore into a separate PostgreSQL 17 cluster with pgvector and the app roles provisioned. Make an additional backup before migrations. The examples write a custom-format archive directly inside the DB container to avoid binary redirection differences in PowerShell.

```powershell
$composeArgs = @('--env-file','.env.production','-f','compose.production.yaml')
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$remoteBackup = "/tmp/autoflow-$stamp.dump"
New-Item -ItemType Directory -Force backups | Out-Null
docker compose @composeArgs exec -T db pg_dump -U postgres -d autoflow -Fc -f $remoteBackup
if ($LASTEXITCODE -ne 0) { throw 'Database backup failed' }
docker compose @composeArgs exec -T db pg_restore --list $remoteBackup | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Backup archive validation failed' }
docker compose @composeArgs cp "db:$remoteBackup" "backups/autoflow-$stamp.dump"
if ($LASTEXITCODE -ne 0) { throw 'Backup copy failed' }
```

Use an operator-only encrypted directory for the archive and securely clear the temporary copy after an independently verified encrypted backup exists. To recover, initialize only the database in a separate project, restore the archive with `pg_restore --exit-on-error`, then start the application to validate migrations, row-level security, workflow and approval history. Keep the existing volume available until recovery has been verified. Restoring app data does not reset provider keys or recreate the original role passwords.

## Local production-profile rehearsal

On Windows, create a separate ignored `.env.production-smoke` with fresh database secrets, a fresh internal token and the overrides below. Use the isolated project name and fresh storage. The smoke suite expects an empty users table and applies limits to unauthenticated requests, so run it only against this local project.

```dotenv
APP_DOMAIN=localhost
TLS_IDENTITY=internal
EDGE_BIND_IP=127.0.0.1
EDGE_HTTP_PORT=18080
EDGE_HTTPS_PORT=18443
AI_PROVIDER=mock
```

```powershell
$smokeArgs = @('--env-file','.env.production-smoke','-f','compose.production.yaml','-p','autoflow-production-smoke')
docker compose @smokeArgs config --quiet
docker compose @smokeArgs up -d --build --wait
pwsh -NoProfile -File scripts/Test-ProductionProfile.ps1
docker compose @smokeArgs stop
```

The smoke script skips certificate trust validation only for the local Caddy CA. Public DNS, ACME issuance and renewal need verification on the approved host. Stopping the smoke stack retains its isolated volume.

The local rehearsal passed all 15 smoke assertions. A separate connection verified the local CA chain and hostname. A logical dump restored into a fresh staging database with eight successful Flyway migrations, pgvector and forced enquiry row-level security. A near-idle snapshot showed about 400 MiB across the five containers. Build memory, peak workload and disk growth still need measurement on the target host.
