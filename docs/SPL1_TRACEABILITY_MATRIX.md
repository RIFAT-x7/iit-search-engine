# SPL-1 feature traceability

See the [decision register](SPL1_SCOPE_DECISIONS.md) for the exact selections. Rows that depend on future phases list planned acceptance criteria.

Phase 9D implementation for R01–R05 and R13–R14 is locally completed. The student reports 48/48 browser checks on the pre-remediation build. Phase 9D.1 passed 35 focused storage checks and 1,239 full regression checks. Phase 9D.2 passed 43 focused storage checks and 1,247 full regression checks with three symlink privilege skips. Phase 9E.6 passed 1,810 full offline regression checks and completed local security acceptance. [Phase 9E.6 evidence and route matrix](PHASE_9E_SECURITY_ACCEPTANCE.md)

| ID | Implementation or planned phase | Tests and acceptance criteria |
| --- | --- | --- |
| SPL1-R01 | `DocumentOrganization`, `DocumentStore` | `DocumentOrganizationTests`. Create a single-level category and see it in the editor and dashboard. |
| SPL1-R02 | `AdminDocumentHandler`, `OrganizationHttp`, `admin.js` | `AdminHttpTests`, `LanHttpTests`, `AdminBrowserTests.js`. Authorized local CRUD, duplicate names, protected default, nonempty delete rejection. |
| SPL1-R03 | `DocumentOrganization.Entry`, `OrganizationManifest` | `DocumentOrganizationTests`. Edit multiple Unicode tags under one category and reopen. |
| SPL1-R04 | `SearchEngine`, `ClassicalRetrieval`, `app.js`, `reader.js` | `DocumentOrganizationTests`, `AdminHttpTests`, `BrowserClientTests.js`. Compare All, one and empty category, including lower global rank under Top 1. |
| SPL1-R05 | Implicit legacy default in `DocumentOrganization`, initialization and digest verification in `DocumentStore` and `OrganizationManifest` | `DocumentOrganizationTests`. Verify legacy defaults, manifest or marker loss, one-byte category and tag changes, interrupted publication and restoration of matching metadata. Real OCR test opens a preexisting PNG. |
| SPL1-R06 | `AccountStore`, `PasswordHasher`, `AuthenticationService`, `SessionService`, `AuthorizationHttp`, `LoginChallenge`, `auth.js` | Foundation and HTTPS authorization suites verify both roles, generic failure, expiry and logout. `LoginChallengeTests` verifies peer limits and single use. `AuthBrowserTests.js` covers sign-in, expiry and history reauthorization in the browser model. |
| SPL1-R07 | `AccountBootstrap`, `AccountManagementService`, `AuthorizationHttp`, `auth.js` | Foundation and HTTPS suites verify provisioning, role and password changes and revision-based revocation. The browser model exercises the administrator account controls. |
| SPL1-R08 | Phase 9E.5 `AuthorizationHttp`, `SearchEngine` | Reader search and permitted direct reads work after migration. Management routes still deny readers. |
| SPL1-R09 | `DocumentVisibilityTests`, `HttpsAuthorizationTests` | Compare reader scores, matched terms, snippets and work counters before and after hidden-corpus changes. Verify direct URLs, categories, administrative disclosure and response admission when a captured generation is revoked. |
| SPL1-R10 | Phase 9E.4 and 10B | The local HTTPS suite verifies administrator document and organization mutations and denied anonymous or reader access. Physical acceptance remains pending. |
| SPL1-R11 | Phase 9E.6 and 10B | HTTPS tests cover valid, expired and absent sessions, exact routes, direct reader authorization and refusal of legacy HTTP for migrated collections. Physical reader verification remains pending. |
| SPL1-R12 | `DocumentStore`, `DocumentOrganization`, `OrganizationManifest` | Verify explicit migration, protected defaults, stable visibility on replace and rename, grant removal on delete, adoption of the root protection witness, interrupted publication and startup refusal after private metadata loss. |
| SPL1-R13 | `DocumentStore.relocate`, `IndexedContent`, `OrganizationManifest` | `DocumentOrganizationTests`, `AdminHttpTests`. Match original SHA-256, preserve extracted text/Bijoy/tags, reject collisions and resolve interruptions. |
| SPL1-R14 | `OrganizationHttp.inventory`, `admin.js` | `AdminHttpTests`, `AdminBrowserTests.js`. Validate category counts, format/source counts, byte total and LAN denial. |
| SPL1-R15 | `SearchEngine`, `ClassicalRetrieval`, `app.js` | Existing Java, HTTP and browser suites plus six-mode filtered regression. |
| SPL1-R16 | Phase 10A.1 shared shell and search, later Phase 10A manager and reader batches | Phase 10A.1 covers shared navigation, confirmation and search presentation. Use its browser checklist for responsiveness, keyboard focus and motion. Manager sections, searchable document selection and statistics visualizations remain in the later manager batch. [Phase 10A.1 record](PHASE_10A_DESIGN_SEARCH.md) |
| SPL1-R17 | `TextProcessor`, extraction pipeline, English browser views | `UnicodeRetrievalTests`, `DocumentOrganizationTests`, actual bilingual OCR check. |
| SPL1-R18 | Phase 10A | Verify feasible authorized PDF/image previews, original download and controlled fallback. |
| SPL1-R19 | `HttpsTransport`, `TlsIdentity`, `SearchServer` and `AuthorizationHttp` | The HTTPS suites verify trusted TLS, SAN, listener isolation and rollback, secure cookies, and direct URL policy on the test host. Phase 10B covers physical devices. |
| SPL1-R20 | Existing extraction, search and store budgets | Full regression, Phase 7G and Phase 9C evidence. Verify existing limits with and without a category. |
| SPL1-R21 | Provisional final demonstration plan | Rehearse end-to-end workflow on the frozen release using fictional originals. |
| SPL1-R22 | Phase 10C | Build and launch on the supported environment from the documented setup. Verify shutdown and startup from a backed-up collection. |
