# Phase 9E.6 integrated security acceptance

The audit started at Phase 9E.5 commit `42a901046c1ae93d2652225d1b4df26498c541e0`, whose direct parent is the Phase 9E.4 commit `2a1e31369a88c1a01966a0a114a7518a2c6c0044`. The earlier Phase 9E refs and Phase 9D ancestor `3819830aecfc49c5635e90caee6d5122a77b7fbb` were verified before branching. Development and verification took place on `feature/phase-9e-security-acceptance` with disposable collections and a temporary TLS CA trusted by the test client.

## Scope and threat model

The application boundary separates unauthenticated peers, readers with explicitly published documents, and administrators with full collection and account access. It covers network and cross-origin browser requests, direct object references, changes concurrent with a read, and accidental loss or interruption of local metadata. The deployment trusts the operating system, the installation operator, the account and collection directory permissions, and the issuing CA. Direct filesystem access, an administrator's deliberate publication, a compromised client or operator, and obsolete or raw-file tools are outside that boundary. The academic deployment uses a selected private IPv4 interface, verified client trust and restricted host firewall access. TLS terminates in the application.

The source review covered the schema, atomic account updates and last-administrator checks in `AccountStore`, `AccountBootstrap` and `AccountManagementService`. It covered Argon2id settings and bounded password input in `PasswordHasher`, bounded credential verification in `AuthenticationService`, and verifier-backed sessions, deadlines, CSRF and revision checks in `SessionService`. It covered certificate dates, SAN, key use, supported protocols, bind restrictions, worker bounds and lifecycle in `HttpsTransport` and `SearchServer`. It also covered raw path and method dispatch, request limits, JSON and cache headers in `AuthorizationHttp` and the document handlers, browser storage and DOM sinks, manifest and relocation recovery, both retrieval generations, exact-name document resolution, account and visibility changes, and session ownership of Bijoy operations. [Authorization guidance](https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html) · [Password storage guidance](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html) · [TLS guidance](https://cheatsheetseries.owasp.org/cheatsheets/Transport_Layer_Security_Cheat_Sheet.html)

## Findings

| Severity and evidence | Finding and remediation | Regression evidence |
| --- | --- | --- |
| High, confirmed by source | In the Phase 9E.5 `DocumentStore` startup and `readOrganizationFiles`, the visibility manifest and sole protection marker shared one private directory. Loss of the directory could leave originals that looked like a legacy collection. The current `DocumentStore` writes and forces a collection-root witness before the private marker and v4 publication. A surviving root witness with missing or damaged private state blocks startup and legacy scanning. An intact v4 collection adopts the new witness only after validation in authenticated mode. | `DocumentVisibilityTests` verifies restarts with missing private state, damaged or interrupted markers and intact Phase 9E.5 adoption. `HttpsAuthorizationTests` verifies legacy startup refusal with a disposable protected collection whose private state is unavailable. |
| Medium, application gap confirmed and browser-specific behavior unmeasured | Protected pages in Phase 9E.5 `web/auth.js` exited before the navigation lifecycle hooks. A history snapshot restored by the browser could retain a protected rendering without a fresh request. Protected pages now conceal the body on `pagehide`, clear in-memory CSRF, and stay concealed on cached `pageshow` while requesting a fresh server-authorized page. `Cache-Control: no-store` still applies. | `AuthBrowserTests.js` verifies concealment and refresh. This is browser-model coverage. Browser history-cache eligibility varies. [Chrome history-cache behavior](https://developer.chrome.com/docs/web-platform/bfcache-ccns) |
| Medium, availability gap confirmed by source | The shared pending login challenge pool in `LoginChallenge` had a global limit with no individual peer limit. The application now permits up to 16 pending challenges per direct TLS peer and retains the global ceiling of 512 and the 120-second expiry. Consumption and replacement use the same direct peer. Credential throttling remains independent. | `LoginChallengeTests` verifies per-peer capacity, peer binding, single use, expiry and release. `HttpsAuthorizationTests` exercises the normal trusted TLS sign-in flow. |

The changed source locations are the collection open and manifest checks, the navigation guard, and the challenge service and HTTPS caller. [DocumentStore open](../src/DocumentStore.java#L201) · [Manifest check](../src/DocumentStore.java#L1001) · [Browser navigation](../web/auth.js#L48) · [Challenge bound](../src/LoginChallenge.java#L31) · [HTTPS challenge endpoint](../src/AuthorizationHttp.java#L211)

## Authenticated HTTPS endpoint matrix

This matrix follows the registries in `AuthorizationHttp.routes` and `AdminDocumentHandler.ROUTES`. Paths are exact and case-sensitive. The role column assumes a valid session where required and a method listed in the table. Unsafe requests require the configured Origin and valid proof. Unsupported or unauthorized requests fail before the handler action. Unknown paths and unregistered spellings return 404.

| Method and exact paths | Anonymous | Reader | Administrator |
| --- | --- | --- | --- |
| GET `/`, `/auth.js`, `/styles.css`, `/ready` | Allowed | Allowed | Allowed |
| POST `/login/challenge`, `/login` | Allowed with login-specific request and challenge checks | Same | Same |
| GET `/session` | 401 | Own identity, role, CSRF and collection availability | Own identity, role, CSRF and collection availability |
| POST `/logout` | 401 | Revoke own session and clear cookie | Revoke own session and clear cookie |
| GET `/search.html`, `/reader.html`, `/app.js`, `/reader.js`, `/highlight.js`, `/document-ui.js` | 401 | Available after visibility migration | Allowed |
| GET `/search`, `/categories` | 401 | Authorized index and visible category counts after migration | Complete index and categories |
| GET `/document/text`, `/document/view`, `/document/download` | 401 | Exact authorized name after migration. Hidden and absent names return the same 404 | Exact name in the complete collection |
| GET `/admin.html`, `/admin.js`, `/admin.css` | 401 | 403 | Allowed |
| GET, POST, PUT, DELETE `/admin/documents` | 401 | 403 | Complete inventory and permitted document operations |
| POST `/admin/organization` | 401 | 403 | Organization, visibility migration and publication |
| GET, POST `/admin/accounts` | 401 | 403 | Account listing and permitted account changes |
| POST `/admin/bijoy/reservation`, `/admin/bijoy/discover`, `/admin/bijoy/preview`, `/admin/bijoy/commit` | 401 | 403 | Review operations bound to the owning session |
| DELETE `/admin/bijoy/discovery`, `/admin/bijoy/session` | 401 | 403 | Cancellation and closure for the owning session |

The separate readiness-only TLS mode serves only `GET /ready` and cannot open a protected collection. Authenticated deployment disables both plain HTTP listeners, including loopback. Legacy launch modes keep their historical behavior for unprotected collections.

## Security and isolation evidence

- Authentication tests verify normalized account uniqueness, transactional rollback, last-administrator protection, Argon2id v1.3 at 19 MiB with two iterations and parallelism one, generic failures, attempt bounds and revision invalidation. HTTPS tests verify the host-only, `Secure`, `HttpOnly`, `SameSite=Strict`, `Path=/` cookie and matching logout clear. The server retains only a verifier for the opaque session token. Sessions default to 30 minutes idle, eight hours absolute and five per account.
- Real JSSE clients verify the temporary trusted certificates. Tests cover TLS 1.3 and 1.2, incorrect trust or endpoint names, inappropriate certificate properties, invalid configuration, bind failure and listener cleanup. Origin and Fetch Metadata checks precede login and other unsafe actions. The login challenge and the session synchronizer token use separate proofs. Protected responses carry `Cache-Control: no-store`, and authenticated routes enforce a same-origin content security policy.
- Paired corpora that differ in hidden originals test keyword, phrase, Boolean, fuzzy, prefix and substring retrieval. Reader results, scores, matched terms, snippets, counts, category filtering, Top-K, expansion and work budgets derive from the authorized corpus. Tests exercise direct text, original and metadata requests, default-private ingest, publication, rename, replacement, deletion and restart.
- Latch-controlled HTTPS tests establish the response admission boundary. Revocation before admission rejects a captured stale generation with 409. A later read of the newly hidden document receives 404. A response admitted before revocation may finish. An account disabled before admission results in 401. Account role, revision and reset checks also invalidate old sessions. This boundary applies to future admissions and cannot retract files or bytes already delivered.
- The tracked-file review checked secret file types, application state paths and common credential signatures. It also inspected the tracked prototype ZIP directory and entry contents. Evidence is limited to the reviewed current tracked files and staged change.

## Deployment, restore and residual risks

1. Provision a restricted private-interface deployment. Place the PKCS12 file and any protected password file outside the repository. Trust the issuing CA on each device and connect to the exact SAN-matching hostname or IP. Verify the setup using the current authenticated build and trusted clients. [Provisioning and bootstrap](PHASE_9E_AUTH_FOUNDATION.md)
2. Stop the process before backup. Preserve the entire collection including original bytes, `.iit-visibility-required` and all of `.iit-store`. Preserve the account database and its independent initialization marker as a matching restricted backup. Keep TLS material in a separate protected backup. Record hashes and verify restoration on a disposable installation.
3. After an interruption, preserve the damaged tree, restore a matching whole protected backup, and reopen it only in authenticated mode. An intentional return to the pre-migration state requires an intact pre-migration backup in an isolated target and explicit operator review of its access policy. Copying only the old manifest is insufficient. Older executables must never open protected originals. Simultaneous offline loss of all protection evidence cannot be distinguished from a legacy tree.
4. Shared CPU, memory, disk and workers allow resource contention and may affect timing. Shared-address users can compete for the same login challenge slots. The design assumes direct TLS peers. Sessions and throttle state reset on restart. Certificate revocation, broader browser history-cache behavior, hostile-host protection and institutional deployment remain outside local acceptance.

## Verification and student acceptance

The focused run exited 0 in 77.34 seconds. It passed 132 account foundation, 89 HTTPS transport, 252 HTTPS authorization, 43 organization, 54 visibility and 10 challenge checks. The browser-model suites passed 25 authentication, 76 Manager and 114 search checks. The managed Bijoy and temporary review suites exited 0. Real Tesseract 5.4.0 passed six visibility and extraction checks with the recorded English and Bengali Phase 9C model hashes. Fixtures used temporary keys, synthetic originals and bounded local listeners.

The OCR model SHA-256 values were `7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2` for English and `31163084c279aaebd376216f0c3d5c17ad4b5fee8db49dae79c20000b5de5964` for Bengali.

The full offline regression exited 0 in 154.42 seconds with 1,810 passes, zero failures and three Windows symlink privilege skips. The pass total includes 31 legacy LAN checks and retains all 1,731 Phase 9E.5 checks. The 79 additions comprise 56 HTTPS authorization, nine visibility, ten login challenge and four authentication browser-model checks. No baseline assertion was removed. The Windows host could not create symlinks for indexed, managed TXT and managed mixed collections. Some extraction suites emitted Log4j provider notices and completed successfully.

All 221 source, test, web, collection and installation-state snapshot entries matched before and after. Both snapshot files had SHA-256 `f6c38d931a211475d78b84617e2c4c5466e50ce0ccb5d73fc29016dffaafc2f3`. Port 8080 was free, the HTTPS suites verified temporary listener release, and no owned test process remained. The full-regression temporary directory was empty, and removal of the single new LAN fixture restored the prior fixture list. The run left the real collection unchanged.

Phase 9E is locally accepted. The security review found and addressed one high and two medium findings within scope. The reviewed scope has no unresolved critical or high findings.

Physical multi-device, headed-browser and final deployment acceptance remain pending. For Phase 10B, the student should verify certificate trust and the advertised name on each intended device, sign in as both roles, verify anonymous denial and hidden direct-document denial, search and download an allowed bilingual fixture, check history after logout, check revocation from another session, confirm plain HTTP is closed, and verify shutdown releases the listener. Use only authorized fixture documents and retain observations with the exact tested commit. [Academic roadmap](SPL1_FINAL_ROADMAP.md)
