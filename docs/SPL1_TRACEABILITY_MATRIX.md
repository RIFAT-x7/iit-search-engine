# SPL-1 feature traceability

See the [decision register](SPL1_SCOPE_DECISIONS.md) for the exact selections. Rows that depend on future phases list planned acceptance criteria.

Phase 9D implementation for R01–R05 and R13–R14 is locally completed. The student reports 48/48 browser checks on the pre-remediation build. Phase 9D.1 passed 35 focused storage checks and 1,239 full regression checks. Phase 9D.2 passed 43 focused storage checks and 1,247 full regression checks with three symlink privilege skips. R12 visibility remains planned in Phase 9E.

| ID | Implementation or planned phase | Tests and acceptance criteria |
| --- | --- | --- |
| SPL1-R01 | `DocumentOrganization`, `DocumentStore` | `DocumentOrganizationTests`. Create a single-level category and see it in the editor and dashboard. |
| SPL1-R02 | `AdminDocumentHandler`, `OrganizationHttp`, `admin.js` | `AdminHttpTests`, `LanHttpTests`, `AdminBrowserTests.js`. Authorized local CRUD, duplicate names, protected default, nonempty delete rejection. |
| SPL1-R03 | `DocumentOrganization.Entry`, `OrganizationManifest` | `DocumentOrganizationTests`. Edit multiple Unicode tags under one category and reopen. |
| SPL1-R04 | `SearchEngine`, `ClassicalRetrieval`, `app.js`, `reader.js` | `DocumentOrganizationTests`, `AdminHttpTests`, `BrowserClientTests.js`. Compare All, one and empty category, including lower global rank under Top 1. |
| SPL1-R05 | Implicit legacy default in `DocumentOrganization`, initialization and digest verification in `DocumentStore` and `OrganizationManifest` | `DocumentOrganizationTests`. Verify legacy defaults, manifest or marker loss, one-byte category and tag changes, interrupted publication and restoration of matching metadata. Real OCR test opens a preexisting PNG. |
| SPL1-R06 | `AccountStore`, `PasswordHasher`, `AuthenticationService`, `SessionService` | `AuthenticationFoundationTests` verifies both account types, session lifecycle, logout and generic failure. Browser sign-in and HTTP session acceptance are pending. |
| SPL1-R07 | `AccountBootstrap`, `AccountManagementService` | `AuthenticationFoundationTests` verifies bootstrap, reader provisioning, role and password changes, disablement and revision-based revocation. Administrator UI acceptance is pending. |
| SPL1-R08 | Phase 9E | Reader can retrieve permitted documents. Verify all mutation routes deny the reader. |
| SPL1-R09 | Phase 9E | Test direct requests, retrieval, matched terms, snippets, previews, downloads and statistical disclosure using both roles. |
| SPL1-R10 | Phase 9E and 10B | Authorized LAN administrator completes a mutation over verified HTTPS. Other roles and absent credentials are rejected. |
| SPL1-R11 | Phase 9E and 10B | LAN reader routes and files require sign-in and deny invalid or expired sessions. |
| SPL1-R12 | `DocumentStore`, `DocumentOrganization`; visibility in Phase 9E | Check filename and category through rename and restart. Verify visibility enforcement in 9E. |
| SPL1-R13 | `DocumentStore.relocate`, `IndexedContent`, `OrganizationManifest` | `DocumentOrganizationTests`, `AdminHttpTests`. Match original SHA-256, preserve extracted text/Bijoy/tags, reject collisions and resolve interruptions. |
| SPL1-R14 | `OrganizationHttp.inventory`, `admin.js` | `AdminHttpTests`, `AdminBrowserTests.js`. Validate category counts, format/source counts, byte total and LAN denial. |
| SPL1-R15 | `SearchEngine`, `ClassicalRetrieval`, `app.js` | Existing Java, HTTP and browser suites plus six-mode filtered regression. |
| SPL1-R16 | Phase 10A | Verify clear sections, visible validation feedback, confirmations, hover and motion, searchable document selection, statistics visualizations, responsive design and accessibility. |
| SPL1-R17 | `TextProcessor`, extraction pipeline, English browser views | `UnicodeRetrievalTests`, `DocumentOrganizationTests`, actual bilingual OCR check. |
| SPL1-R18 | Phase 10A | Verify feasible authorized PDF/image previews, original download and controlled fallback. |
| SPL1-R19 | Phase 9E.3 `HttpsTransport`, `TlsIdentity` and `SearchServer`. Complete authorization in Phase 9E and physical acceptance in Phase 10B. | `HttpsTransportTests` verifies certificate trust, SAN, protocol negotiation, readiness isolation and listener rollback on the test host. Secure browser sessions and direct URL denial on physical devices remain pending. |
| SPL1-R20 | Existing extraction, search and store budgets | Full regression, Phase 7G and Phase 9C evidence. Verify existing limits with and without a category. |
| SPL1-R21 | Provisional final demonstration plan | Rehearse end-to-end workflow on the frozen release using fictional originals. |
| SPL1-R22 | Phase 10C | Build and launch on the supported environment from the documented setup. Verify shutdown and startup from a backed-up collection. |
