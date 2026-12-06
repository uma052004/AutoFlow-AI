# Publication review

The proposed Git staging manifest is [PUBLICATION_FILES.txt](PUBLICATION_FILES.txt). Review it from the AutoFlow AI repository root. The manifest is a proposal and does not stage files.

## Candidate contents

The list covers project source, reproducible dependency files, the Maven Wrapper, Docker configuration, database migrations, automated tests and synthetic fixtures, architecture and API documentation, and sanitized environment templates. It excludes live environment files, keys, backups, local rotation tooling, browser profiles, caches, logs and build outputs.

## Owner approval required

| Scope | Confirm before publication |
| --- | --- |
| Application source and test tooling | You own or have permission to publish the implementation. Confirm any material written during employment or copied from another project is cleared. |
| Logo and favicon | Confirm rights to publish `frontend/public/autoflow-ai.svg` and `frontend/public/favicon.ico`. |
| Example organizations, policies, and test fixtures | Confirm the names and text are fictional or cleared. The release list excludes database contents, uploaded documents and local screenshots. |
| Repository instructions and operational documentation | Confirm internal instructions and workflow details can be shared. |
| Third-party dependencies and wrapper | Review applicable license and notice obligations. Choose a project license only after confirming the ownership and publication decision. |
| Screenshots or recordings | Review each capture before adding it. Use synthetic records and keep credentials, browser profile details and unrelated material out of frame. |

A source scan can flag patterns and identifiers. It cannot establish copyright ownership or certify that text is free of confidential material. Keep the repository local until the owner approves the exact list and confirms publication rights.

## Verification checkpoint

The 141 proposed paths were checked for exact matches to active local secret values, hardcoded credential patterns, private keys, provider tokens, non-fixture email addresses, selected phone patterns and known company or confidentiality markers. No matches were found. The scan covered candidate files only and printed no matched values or secret data. Git reported zero staged paths. The ignored live environment, backup files, caches and build outputs were outside the candidate set.

The local credential rotation passed after a full isolated restore of an encrypted archive. Post-rotation smoke tests passed sign-in, sessions, CSRF, two-tenant authorization and PostgreSQL row-level isolation. The saved live Groq workflow and its approval remained accessible, and a synthetic workflow verified the rotated internal token without sending another Groq request.
