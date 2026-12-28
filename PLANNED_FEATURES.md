# Planned Features and Supervisor Decisions

This document separates completed implementation from remaining plans and
unconfirmed supervisor decisions. The [README](README.md) explains the current
application and run commands. On November 9, clean local main and fetched
origin/main were verified at `ab6eacc43b9b8424f332304f18729255ef45d3a0`.
The original November planning checkpoint was `bfb28f676a73443a9cc383cb9ccad52b415b94c8`;
Phase 3.4B was integrated earlier at `39f835359860866b504a487eef929a273c41c614`.
Listing a future feature here does not establish approval or implementation.

## Completed milestone: Phase 6F multi-format acceptance

Phase 6E is integrated at `f5d1d71f4964f171bbff0060b6a9772508edf422`.
The complete offline application regression recorded 975 passes, zero failures
and three Windows symlink skips. The student separately confirmed all 17
headed Edge checks, including native uploads, byte-exact downloads and restart
persistence. See the [final runbook](docs/PHASE_6F_FINAL_ACCEPTANCE_RUNBOOK.md).

## Phase 7D and Phase 7E status

Phase 7A/7B Unicode search, Phase 7C restricted Bijoy ingestion and Phase 7D local administration are implemented. Phase 7D.5A through 7D.5C delivered local review and capacity improvements. The Phase 7D.5 usability follow-up clarifies review and supported formats and identifies candidate-limit rejections. Phase 7D.6 adds a bounded sequential browser upload queue. The historical Phase 7D.6 local-closure record predates this queue. Phase 7D.5 and 7D.6 are closed for local acceptance after the student passed the queue acceptance and all four final spinner and wording retest checks. Institutional deployment remains pending. See [the ingestion acceptance guide](docs/PHASE_7D_6_UPLOAD_QUEUE.md).

Phase 7E direct legacy query conversion was implemented and tested, then deliberately withdrawn after the student selected Unicode typing for a simpler interface. The accepted implementation remains on local archive branch `archive/phase-7e-query-accepted` at `71b78a45886f73e72d2406ac336d135cdfa9a6ca`. Unicode Bangla and English queries remain supported. At that historical checkpoint Bengali PDF extraction fidelity, OCR, physical LAN acceptance and institutional deployment remained open; subsequent Phase 9B and 9C progress is recorded below.

Phase 7F raises the DOCX original limit to 5 MiB, reuses checked archive parts during extraction, and lowers copying during index publication. Phase 7F is closed for local acceptance after the student-operated browser checks passed. Institutional deployment remains pending. See the [Phase 7F capacity record](docs/PHASE_7F_CAPACITY_RELIABILITY.md).

Preserve local-only administration, read-only LAN, restricted DOC admission and earlier deferred security and acceptance requirements. Mapping provenance and distribution clearance remain unresolved.
Phase 7G raises the managed mixed document-count ceiling to 250 and reuses normalized tokens during rebuilds. The retained-corpus and populated-collection measurements leave real-world Bangla PDF fidelity, larger byte limits and genuine large legacy DOC profiling open. Phase 7G is closed for local acceptance following the student-reported browser checks. See the [Phase 7G operational record](docs/PHASE_7G_OPERATIONAL_CAPACITY.md).

## Current SPL-1 and office scope

The student has revised the strategy: complete the SPL-1 academic final first,
then pursue comprehensive institutional product development. The
[academic roadmap](docs/SPL1_FINAL_ROADMAP.md) defines the current sequence,
the [post-SPL roadmap](docs/POST_SPL_PRODUCT_ROADMAP.md) retains longer-term
work, and [known limitations](docs/KNOWN_LIMITATIONS.md) records current
evidence. This file remains the master feature inventory and historical
commitment record. Academic release does not imply institutional readiness.

The student reaffirms both the final SPL-1 academic requirements and a usable IIT or hall office deployment. The student reports that basic fuzzy retrieval was a supervisor requirement and partial or substring retrieval was planned. Both were deferred during midterm. Phase 9A implements bounded classical fuzzy, prefix and substring retrieval for normalized English and Bangla and is locally closed after automated verification and student-reported browser acceptance. See the [Phase 9A implementation and evaluation](docs/PHASE_9A_CLASSICAL_RETRIEVAL.md). Semantic retrieval, wildcard search and autocomplete remain optional proposals whose scope needs confirmation.

Phase 9D implements categories, tags, category-filtered retrieval, safe rename and collection statistics. Phase 9E.1 and 9E.2 implement SQLite, Argon2id, interactive bootstrap, and Java account and session services. Phase 9E.3 adds verified HTTPS transport. Phase 9E.4 integrates browser sign-in and administrator authorization over HTTPS. Phase 9E.5 implements protected document visibility and isolated reader retrieval. Date filtering and broader filename retrieval remain future work. Evaluate genuine incremental indexing and persisted index structures against measured rebuild, retrieval and restart behavior before changing the publication model. Phase 9C implements optional bounded OCR for scanned PDFs and images with English, Bangla and mixed-language evaluation. The student reports all 36 manual acceptance checks passed. Current-build physical LAN browser acceptance remains pending. [Phase 9E implementation record](docs/PHASE_9E_AUTH_FOUNDATION.md)

Institutional deployment requires database-backed accounts, secure sessions, roles and document-level authorization, together with approved network security, document rights, installation, backup, restore, upgrades and recovery. The Phase 8A record has an earlier student-operated three-device pass. Current-build bilingual physical LAN acceptance and tests on the intended institutional network remain open. Mapping provenance and dependency distribution clearance remain separate requirements.

Modern XLSX and legacy XLS spreadsheet ingestion and search are planned after SPL, outside the current academic final. Evaluate worksheet-aware and row/cell-aware extraction, context and previews, original-byte downloads, English and Unicode Bangla, and Bijoy support with explicit evaluation. Require bounded parsing, no macro or formula execution, and document authorization. See the [post-SPL product roadmap](docs/POST_SPL_PRODUCT_ROADMAP.md).

## Final UI/UX polishing after core development

A dedicated final polishing milestone remains planned after core development. The student reported that the upload-limit paragraph is excessively verbose and should eventually be presented more compactly. Replace exact byte counts with compact MB-style labels or bullets while preserving precise internal limits. Investigate the generic 251st-document resource-limit error and provide accurate, actionable collection-count feedback. Preserve accessibility, validation and security. The consolidated review must group formats sharing a limit, show formats according to actual configuration, improve upload progress and OCR feedback, simplify Bijoy review controls, address responsive layout and text overflow, improve actionable rejection messages, and consider drag-and-drop and consistent visual styling. The verbose paragraph reported during Phase 9C is a UI polishing requirement, not an OCR implementation defect.

## Remaining post-midterm milestones

Final presentation, timed rehearsal and skill exam preparation remain open.

The following table retains the historical milestone grouping; the current continuation above supersedes its earlier ordering.
Phase numbers retain their place in the post-midterm roadmap. The later IIT
and university hall office use cases depend on approved security and
document-access policies.

| Phase | Status and scope |
| --- | --- |
| 7 — Bangla Unicode/Bijoy | Unicode search and restricted explicit document conversion implemented; direct legacy query conversion was tested and withdrawn as described above. |
| 8 — LAN and practical security | Phase 8A implements a private-interface, read-only LAN listener and keeps administration on the hosting desktop. Historical three-device acceptance is student-reported. Current-build bilingual acceptance is pending. Later practical access controls and institutional deployment require separate approval. |
| 9A — Classical retrieval | Locally closed after student-reported browser acceptance and automated verification. |
| 9B — Representative native Bangla PDF fidelity | Targeted cluster repair and evaluation locally closed after student-reported browser acceptance. [Phase 9B record](docs/PHASE_9B_BANGLA_PDF_FIDELITY.md) |
| 9C — OCR and images | Optional offline English/Bangla OCR for PNG, JPEG and eligible scanned PDF pages, with 36/36 student-reported manual acceptance checks passed. [Phase 9C record](docs/PHASE_9C_OFFLINE_OCR.md) |
| 10 — Final acceptance | Overall SPL-1 final acceptance after the remaining milestones and their scoped verification. |

Read the [Phase 8A LAN procedure](docs/PHASE_8A_LAN_FOUNDATION.md) for the
fictional home-network prototype and the physical acceptance checklist.

<a id="current-checkpoint-phase-5-final-closure-november-24-2026"></a>

## Historical checkpoint: Phase 5 final closure, November 24, 2026

Phase 5 implementation is complete. Clean local `main` and fetched `origin/main`
were independently verified at `52c6778340621d9521fb2485144ba10b3e012a73` before
creating `docs/phase-5-final-closure`. The approved batches, automated evidence,
student-reported native Edge acceptance, optional unperformed personal persistence
repetition and safe server shutdown are recorded in the
[final closure record](README.md#phase-5-final-closure). Historical full regression:
**790 passed, 0 failed, 2 Windows symlink fixtures skipped**; a later automated
acceptance session recorded the same fresh full-run totals. No application tests
were rerun for this documentation-only Stage 1, and publication is not yet authorized.

At that checkpoint the student proposed **Phase 6 — Multi-format Document Ingestion**, limited at
this stage to continued TXT support, text-based PDF extraction and DOCX extraction.
Architecture, extraction libraries, dependencies, build-system choices, classes
and APIs await a separate planning session. This direction does not establish
supervisor approval or implementation. Earlier roadmap proposals remain future,
unconfirmed scope; the old proposed phase numbering is superseded below.

<a id="current-checkpoint-november-10-2026"></a>

## Historical checkpoint: November 10, 2026

The final audit started from clean local/fetched main at Premium UI
commit `143ab553095b95b572ae55016de3850180054fef`. The approved showcase application
commit `28a26ab986351b5d99d29aba26e873e30793c931` has since been independently
source-reviewed on GitHub and fast-forward integrated into local main.
Phase 3.5D Part 1 documentation
was already reviewed and integrated at `cdc3b504f231d9fc961648970318f103c6543b59`.
The Midnight Scholar UI and adaptive Advanced Search are integrated and have
student-reported manual Edge acceptance. No UI/retrieval redesign is part of this audit.

The original regression passed freshly before and after this change: **562 passed,
0 failed, 1 Windows symlink fixture skipped** (100 Java, 320 HTTP, 107 browser-model,
35 highlighting/reader). The explicitly authorized optional showcase adds 25
original fictional text files, the fixed startup flag `--showcase`, 18 Java and
70 HTTP checks: **650 passed overall**, 0 failed, 1 skipped. On November 10, 2026,
the student confirmed successful manual Edge acceptance of all six showcase
scenarios; these are student-reported, not Codex-run browser tests.
See the [audit](docs/FINAL_REPOSITORY_AUDIT_2026-11.md) and
[showcase guide](data/showcase/README.md). It is not supervisor approval of
real-document ingestion, deployment or additional algorithms.

Earlier dated records below retain their original checkpoints. Where they say
547, that is the November 9 historical suite, not the current total. Slides,
timed rehearsal and viva practice remain open preparation items.

## Supervisor-feedback checkpoint: November 2026

The student reports that the supervisor considers the existing algorithmic work
sufficient for the November 12, 2026 SPL-1 midterm and wants practical usability
improvements. This records the student's account, without invented quotations,
a precise meeting date or blanket approval of later proposals.

The reported priorities are Advanced Search keyword rows with AND/OR over the
existing Boolean engine, opening and downloading indexed text, contextual
snippets and highlighting, and hiding browser keyword scores while preserving
ranking. Midterm work stays on localhost and the current text-file scope.
Fuzzy/semantic and other new retrieval algorithms are not current priorities;
PDF, images/OCR, Bangla processing and date filters are deferred after midterm.

The clarified Phase 3.5A design uses AND-linked single-word inputs within each
Advanced Search group and OR between complete groups, with Add AND Word, Add OR
Group, remove controls, validation and an expression preview. For the intended
`computer AND (java OR python)`, compose groups computer AND java and computer AND
python, generating `computer AND java OR computer AND python` with `mode=boolean`.
`computer AND java OR python` would wrongly allow python-only matches. Parentheses
are explanatory, not supported parser syntax; the evaluator and operand/stop-word
restrictions remain unchanged. No nested query grammar or new ranking is planned.
Basic Keyword Search remains OR-like candidate retrieval with TF-IDF-style ranking,
not strict AND or identical to score-free Boolean OR. Hide only browser numerical
scores; preserve ranking, Top-K and the HTTP numeric score contract. The detailed
plan retains the matching table; expansion and retrieval behavior have been tested.
The seven temporary Phase 3.5A truth-table checks are historical evidence, not
part of the persistent original regression (now 562 checks).

The [detailed Phase 3.5 plan](docs/MIDTERM_SUPERVISOR_PLAN_2026-11.md) defines
acceptance criteria, tests, boundaries and risks. Phase 3.5R is integrated;
3.5A, 3.5B and 3.5C are completed and integrated. Phase 3.5D is active
stabilization, awaiting acceptance. Application features are now frozen.
The earlier November 9-10 implementation window is superseded: November 9 is
stabilization/documentation, November 10 slides/speech, and November 11 rehearsal,
code explanation and viva preparation. No slides are created in Part 1.

The implementation decisions are now fixed: exact indexed filenames map to
private original-byte snapshots; `/document/view` and `/document/download` remain
raw-byte routes; `/reader.html` uses the same browser matcher as snippets.
Phrase highlights require complete normalized occurrences. Boolean highlights
include only operands from satisfied AND groups, evaluated document-wide. Real IIT
ingestion, identity, permissions, document rights and deployment architecture
still require agreement. The earlier November 1 agenda is retained below as a
historical record; this checkpoint updates the current priorities.

## Current implementation

Phases 1 and 2 established the midterm baseline. Phases 3.1-3.4, the Phase 3.5
usability work, Phases 5A/5B and Phase 6E are integrated. Phase 6 connects
mixed-format ingestion to the existing retrieval algorithms. Current capabilities include:

- A custom Java IR core with in-memory frequency postings and complete zero-based
  positional postings. Positions include stop words, gaps and repeated occurrences;
  searchable frequencies exclude the configured twelve stop words.
- Three retrieval algorithms: ranked keyword search over distinct filtered terms,
  exact normalized phrase matching using positions, and explicit Boolean AND/OR
  using document-ID sets. AND takes precedence over OR. Phrase and Boolean
  matches are unique documents in filename order, without ranking scores.
- Optimized keyword Top-K through `searchTopK(query, k)`: sparse posting-driven
  scoring and a manually implemented bounded binary heap retain the exact
  ranking prefix and numerical scores of full keyword search. It does not call
  full search then truncate or sort every matching document. Candidate scoring
  is still required; core optimization does not establish browser-level speedup.
- A CLI and a separate Java HTTP server that reuse the same IR core. The CLI
  supports keyword search and manual rebuilds. HTTP demo modes build at startup;
  managed mode publishes a rebuilt collection after each successful mutation.
  The HTTP server exposes all three retrieval modes.
- `GET /search?q=...&mode=...` accepts keyword, phrase or boolean, plus the
  separate `GET /health` endpoint. Missing mode
  preserves legacy keyword JSON with numeric scores; phrase/Boolean responses
  include mode and filenames only. Invalid/duplicate modes and invalid Boolean
  expressions produce escaped descriptive JSON HTTP 400.
- Optional keyword-only `k` calls `searchTopK()` directly, reusing legacy keyword
  JSON. Absent K means unrestricted search, without a default server limit.
  Accept one ASCII-decimal positive int through 2147483647, including leading
  zeros. Reject blanks, zero, negatives/signs, fractions, exponents, Unicode
  digits, overflow, duplicate K and K supplied with phrase/Boolean mode.
- A plain HTML/CSS/JavaScript client with three accessible radio modes, in-page
  results, responsive styling and error/loading feedback. The keyword limit
  select offers All results (default), Top 1, Top 3, Top 5 and Top 10. It is
  disabled outside keyword mode and preserves the chosen limit across modes;
  only limited keyword requests send K. JavaScript-free keyword GET remains
  unrestricted because the select begins disabled and has no form name. Mode or limit changes
  clear results and cancel/invalidate stale requests; safe textContent renders
  output in server order, without client-side sorting or truncation.
- Three separate fixed fictional corpora: default startup loads the six immediate
  `.txt` files in `data/`; `--phrase-demo` loads only the nine samples in
  `data/phrase_samples/`; the optional `--showcase` loads 25 files only from
  `data/showcase/`. None is an official IIT document collection. There is no
  browser/API collection switch or recursive merging.
- Opt-in `--managed` opens a separate persistent UTF-8 TXT collection. Atomic
  engine generations preserve coherent search/statistics/original bytes while
  serialized full rebuilds run. Valid disk documents are reindexed on restart;
  this is persistent document storage, not a saved on-disk index or posting-level
  incremental updates. Failed rebuilds retain the prior published generation.
- Opt-in `--managed-mixed` opens an independent persistent collection for UTF-8
  TXT, supported machine-readable PDF and supported DOCX. PDFBox 3.0.8 and POI
  OOXML 6.0.0 extract canonical text. The same Java IR core indexes it and
  each exact original stays available for download.
- A localhost Document Manager and bearer-authenticated administration API add,
  replace and delete managed documents without restarting. Validation, staged
  atomic moves, rollback/recovery and uncertain-response handling are implemented.
  Demo modes expose no administrative assets or routes. Public search and document
  reads remain unauthenticated; administration does not make the collection private.
- Grouped Advanced Search, browser-only hiding of numerical keyword scores,
  exact filename links and separate original downloads. Basic Keyword Search
  still ranks OR-like candidates; Advanced Search remains filename-ordered Boolean
  matching through `mode=boolean`, with no `k` and no new parser grammar.
- Original-byte snapshots published after successful indexing; failed builds
  preserve the prior index and bytes. Request names only look up indexed records,
  never resolve arbitrary filesystem paths. Source changes do not alter snapshots
  until a deliberate successful rebuild/restart. This is not per-user authorization.
- Shared safe source-offset highlights and contextual previews; a complete reader
  preserves canonical whitespace and links to TXT raw text and original downloads.
  Failed previews do not remove results; query/group edits invalidate stale work.
- Historical November 9 Phase 3.5D regression: **100 Java passed, 1 Windows symlink
  fixture skipped; 320 HTTP passed; 94 browser-model and 33 highlighting/reader
  passed; 547 passed, 0 failed overall**. Temurin JDK 25.0.3 compilation, five
  JavaScript syntax checks and seven PowerShell parses passed. Both collections
  ran through the ownership-checked runner; port 8080 was free after cleanup.
  The historical Phase 3.4 evidence remains **287/287** (86 Java, 159 HTTP, 42
  browser model), not the current total. See the
  [verification record](README.md#testing-and-verification-record).
- **Student-reported manual Edge acceptance** of 3.5A-3.5C: keyword/Top-K,
  phrases, grouped Advanced Search, opening/downloading, contextual snippets,
  keyword/phrase/Boolean highlighting, reader and raw-text access on both
  collections. Codex did not independently perform these manual checks; no
  comprehensive keyboard, responsive/zoom, assistive-technology or device matrix
  coverage is inferred. Automated models are not a real-browser suite.
- Existing modes and administrative access stay on loopback. Phase 8A
  adds opt-in read-only retrieval for an isolated fictional LAN collection.
  Cross-computer acceptance is pending. IIT and hall office deployment remain
  outside the prototype.
- Seventeen learning manuals, listed in the [learning journal](learnings/README.md),
  covering foundations through [optimized Top-K core retrieval](learnings/03-06-optimized-top-k.md)
  and [Top-K HTTP/browser integration](learnings/03-07-top-k-http-browser.md).
  Earlier manuals retain their historical milestone context. One new
  [consolidated Phase 3.5 manual](learnings/03-08-phase-35-midterm-features.md)
  and a [midterm demo runbook](docs/MIDTERM_DEMO_RUNBOOK_2026-11.md) were reviewed
  and integrated at `cdc3b50`. Their dated records are preserved. Presentation,
  timed rehearsal and viva preparation are separate from documentation acceptance.
  [Manual #16](learnings/04-phase5-live-document-management.md) explains the
  implemented Phase 5 lifecycle. [Manual #17](learnings/05-phase6-multiformat-ingestion.md)
  explains the complete Phase 6 pipeline.

Browser results show filename links, downloads and authentic previews without
numerical scores. Keyword JSON retains its original numeric scores and schema.
Fixed reader assets do not add a general file-serving route. Administrator bearer
authentication and persistent managed files are implemented. User accounts,
per-document authorization, OCR and semantic retrieval,
persisted index structures, metadata/date filtering and general Bangla/Unicode IR
are not implemented. Boolean parentheses, NOT,
phrase operands and wildcards remain unsupported. UTF-8 transport alone does
not establish multilingual search. Windows symlink-privilege skips limit the filesystem acceptance coverage.

## Proposed IIT deployment

The proposed final service would be available only within the approved IIT
internal network. The supervisor still needs to confirm the deployment arrangement.

- The main IIT server computer would store original documents, the index, and all
  backend processing, including ingestion, indexing, retrieval, and ranking.
- Clients would use browsers to submit searches, view permitted results, and access
  specifically permitted files through controlled server endpoints.
- Clients must not receive the complete index or access to the internal server
  filesystem. Responses expose only the information permitted for that user.
- Network membership alone must never imply authorization. Being connected to
  IIT's network does not grant permission to search or open every document.

Existing modes run on localhost. Phase 8A allows read-only retrieval of fictional material on the selected trusted home LAN.

## Identity and document access

The final service may need login accounts or another way to verify credentials.
That choice is still open. Authentication verifies who a user is. Server-side
authorization decides which searches, result information, and documents that
user may access. A login alone would not grant access to every document.

For future real documents, viewing and downloading require appropriate authorization.
The server would need to check permissions for every request, including direct
requests to a document endpoint. Hiding a browser link would not protect a file.
For the fictional localhost midterm prototype, viewing and downloading are
requested in the student's report. Download policy for real IIT documents
remains a question for the supervisor.

Document endpoints must use validated document identifiers that the server
maps to approved records, rather than arbitrary paths supplied by a client.
The implemented midterm mapping uses exact indexed filenames, not numeric IDs
or client paths. Numeric IDs still depend on sorted filenames; future stable
identities, renamed-file link lifetimes and per-user permissions need design.

Network controls and access restrictions must be in place and checked before
real IIT documents are exposed. Permissions also need to cover filenames,
metadata, snippets, and search matches, since these can reveal restricted
information. Prototype indexed-document endpoints are implemented for fictional
localhost data. Managed administration has bearer authentication; user accounts
and per-user document authorization remain unimplemented.

## PDF extraction, OCR, and Bengali support

Mixed mode extracts canonical text from supported machine-readable PDF and
DOCX documents. The result can differ from the original layout and reading
order. Legacy DOC is a restricted isolated experiment outside normal admission.

Phase 9B repairs selected native Bangla extraction failures. Phase 9C covers bounded printed-text OCR for eligible scanned files. Broader PDF fidelity and representative institutional OCR evaluation remain planned.
Unicode-aware indexing and Bengali retrieval for extracted text were implemented
after midterm. Institutional use requires separate authorization, privacy controls
and deployment evaluation.

## Roadmap

Milestones through Phase 3.4 are complete and integrated. The November feedback
replaced the earlier generic remaining-Phase-3 fuzzy priority with Phase 3.5
usability work, now implemented through 3.5C. Fuzzy retrieval was deferred at
midterm and later authorized for Phase 9A. The November 1 questions below retain
their original historical context. Future phases in this table are proposals,
not blanket supervisor approvals.

| Phase | Status | Scope |
| --- | --- | --- |
| 1-2.4 | Completed | Custom IR core, CLI, baseline tests, HTTP health/search, JSON API, and HTML/CSS/JavaScript browser client. |
| 2.5A | Completed | Sixteen repeatable HTTP integration smoke tests covering existing routes, JSON results, validation errors, and routing behavior. |
| 2.5B | Completed | Fast-forward integration of `feat/browser-client` into `main`, preserving all 11 feature commits. |
| 3.1A | Completed and integrated | Positional inverted index alongside searchable frequency postings; thirteen focused tests and learning manual. |
| 3.2A | Completed and integrated | Exact phrase retrieval in the Java core; eighteen tests and separate nine-document fictional corpus. |
| 3.2B | Completed and integrated | Browser/HTTP phrase mode, fixed --phrase-demo startup, HTTP/client regression coverage and learning manual. |
| 3.3A | Completed and integrated | Core Boolean AND/OR retrieval with AND precedence, strict validation, twenty-two tests and learning manual. |
| 3.3B | Completed and integrated | Browser/HTTP Boolean mode, shared score-free JSON, 175-check integration verification and Manual #12. |
| 3.4A | Completed and integrated | Optimized bounded-heap Top-K Java retrieval, exact ranking/score compatibility, 26 core checks and Manual #13; checkpoint 498de05. |
| 3.4B | Completed and integrated | Strict keyword K parameter, browser result-limit select, 287-check integration verification and Manual #14; checkpoint 39f8353. |
| 3.5R | Completed and integrated | Original planning plus grouped semantics correction; checkpoint `13ea98f`. |
| 3.5A | Completed and integrated (`35482fa`) | Advanced Search AND words within OR groups, add/remove controls, validation and preview; existing evaluator and mode=boolean compatibility; hide browser scores, preserve ranked keyword retrieval/HTTP scores/Top-K. |
| 3.5B | Completed and integrated (`e1f433c`) | Exact indexed-filename snapshots; raw view and exact original download; collection isolation. |
| 3.5C | Completed and integrated (`ab6eacc`) | Source excerpts, shared safe highlighting, reader and unchanged raw/download routes. |
| 3.5D | Part 1 documentation integrated (`cdc3b50`); preparation active | Manual/runbook accepted; final audit refreshes evidence; slides, rehearsal and viva practice pending. |
| Premium UI | Completed and integrated (`143ab55`) | Midnight Scholar, adaptive three/two/one-field wrapping, compact accessible controls and reduced motion; student-reported Edge acceptance. |
| Optional showcase | Reviewed and fast-forward integrated (`28a26ab`); student-reported Edge acceptance November 10 | 25 isolated fictional documents, fixed `--showcase` startup only; original collections preserved. Optional for midterm; no new retrieval/UI features. |
| 4 | Deferred; proposed after midterm | Document metadata and date filters; metadata model and date meaning need agreement. |
| 5A | Completed and integrated (`88d5ebe`) | Atomic index generations and safe runtime rebuilds. |
| 5B.1 | Completed and integrated (`ff8413e`) | Persistent managed TXT files, validation, live synchronization and rollback/recovery. |
| 5B.2A | Completed and integrated (`862e9e5`) | Authenticated local HTTP document administration. |
| 5B.2B | Completed and integrated (`0532b2b`) | Browser Document Manager; consolidated documentation integrated at `52c6778`; final closure documentation in Stage 1 review. |
| 6A–6C | Completed bounded extraction foundation | Immutable content, pinned PDFBox and POI, TXT/PDF/DOCX extraction and a separate experimental DOC adapter. |
| 6D–6E | Completed and integrated | Persistent mixed collections, HTTP administration, canonical previews and readers, original downloads and Midnight Scholar integration. |
| 6F | Multi-format milestone accepted | Offline application regression, student-operated Edge acceptance, learning manual and supervisor demonstration runbook. |
| 7–10 | Remaining post-midterm milestones | See the [current Phase 7–10 roadmap](#remaining-post-midterm-milestones). |
| 9A | Locally closed after student-reported browser acceptance | Explicit fuzzy, prefix and substring retrieval. |
| Future algorithms | Deferred | Semantic and other additions require separate agreement. |

Access controls cannot wait for a later milestone if nonpublic files or shared network
access are introduced earlier. The necessary identity checks, authorization,
and network restrictions must be agreed, implemented, and verified before that
exposure.

Reported functional Edge acceptance is recorded above. Broader keyboard-only,
zoom/reflow, screen-reader and device-matrix checks remain unverified; they are
not a claim that the student must repeat already accepted functional scenarios.
Part 1 documentation and the reviewed optional showcase are integrated into main.
Phases 5 and 6 were implemented after the historical midterm application freeze. Final preparation acceptance is not inferred from
either documentation or automated test success.

## Questions for the supervisor: November 1, 2026

This dated list was prepared when Phase 2 was the current baseline. It is retained
as a historical discussion agenda, not a record of answers. Positional indexing,
phrase retrieval, Boolean retrieval and optimized keyword Top-K have since been
implemented through Phase 3.4B; that progress does not confirm what the supervisor
required for the midterm or authorize future document/deployment scope.

1. **Midterm scope:** Is the current Phase 2 application sufficient for the
   midterm presentation? Are any changes needed before the demonstration?
2. **Advanced IR before midterm:** Are positional indexing, Boolean queries,
   phrase search, or other advanced algorithms expected before the midterm?
3. **Deployment:** Should the final application run centrally on an IIT server
   and be accessible only through the IIT network? Which computers or network
   segments may connect, and who will approve the network controls?
4. **Accounts:** Are individual accounts or credential verification required?
   Which account system may be used, and who manages access and revocation?
   If anonymous access is allowed, what public material may it expose?
5. **Document permissions:** Which documents may be collected, who authorizes
   their use, and which users may search them? Should filenames, metadata,
   snippets, and the existence of a match also be restricted?
6. **Viewing and downloading:** Should users view documents in the browser,
   download them, or both? Do these actions need different permissions?
7. **PDF and OCR:** Is text-based PDF extraction required? Is OCR needed for
   scanned PDFs or images? Which tools, languages, and accuracy checks are suitable?
8. **Bengali:** Is Bengali text indexing required? Is Bengali OCR also required,
   or should the project remain focused on English documents?
9. **Final deliverables:** What minimum algorithms, dataset size, Top-K policy,
   relevance measures, performance comparison, and other deliverables are expected?

Historical status when this November 1 agenda was recorded:
No supervisor answers or approvals for these decisions were documented in the
repository. Midterm sufficiency, remaining algorithm requirements, deployment,
identity, document permissions, viewing/downloading, PDF/OCR, Bengali scope and
final deliverables therefore remained unconfirmed. The November 2026 feedback
checkpoint above now records the student's account of midterm sufficiency,
usability priorities and deferrals. It does not settle real-document permissions,
deployment or final deliverables; completed code is not evidence of approval.


<a id="provisional-phase-9b-production-capacity-reliability-and-usability"></a>

## Post-SPL production capacity, reliability and usability

Complete this milestone before institutional deployment. Bring any item forward if it blocks PDF, OCR, LAN or other development. Phase 7D local engineering closure does not establish institutional deployment readiness.

- Evaluate larger TXT, PDF and restricted DOC byte limits, DOCX beyond 5 MiB, and representative populated collection throughput.
- Profile genuine large native legacy DOC workloads, including converted Bijoy content, and assess capacity beyond 256 groups.
- Evaluate DOCX candidate expansion beyond 512 using measured workloads.
- Measure peak worker heap and process memory across representative load and failure cases.
- Verify candidate-group-limit HTTP handling with a genuine binary DOC with more than 256 eligible groups. The larger binary DOC byte-limit check exercises a different limit.
- Investigate restricted DOC font inheritance and characterize its effect on Bijoy candidate discovery.
- Monitor DOCX package compatibility after the bounded compressibility fix and profile representative large image-heavy documents.
- Provide actionable candidate-limit and extraction rejection messages.
- Evaluate larger total collection capacity and measure performance with realistically populated institutional collections and validate lengthy institutional documents with appropriate authorization.
- Verify bounded resources, cleanup and failure recovery under load and interruption.
- Resolve mapping provenance and distribution clearance before distribution.


## Phase 7E decision and verified local closure

The student reported all 18 physical acceptance checks passed for the implemented legacy query controls, including keyboard compatibility, mixed input, Boolean search, Top-K, highlighting, error recovery, SHA-256 integrity and responsive layout. Automated Phase 7E.2A/2B verification reported 193 checks passed, and Phase 7E.3A browser-model verification reported 219 passes, with zero failures and no reported skips. These figures are separate checkpoints and must not be summed as distinct tests. The student then chose to withdraw the encoding controls for usability because Avro and Bijoy Unicode already provide familiar keyboard input for Unicode search. The implementation was successful and is preserved on `archive/phase-7e-query-accepted` at `71b78a45886f73e72d2406ac336d135cdfa9a6ca`.

The active code returned to Phase 7D closure `9479cae6a591219ea87442f2809179bbffb5684f`. Restoration checks reported 204 individual passes and six managed Bijoy document test groups, with zero failures. The student visually verified the restored interface and successful Avro Unicode, Bijoy Unicode and regular English searches. These are student reports, separate from automated evidence. Document ingestion continues to convert explicitly selected legacy Bijoy into canonical Unicode search text and preserve original bytes. Direct legacy Bijoy query conversion and its controls are archived and are not active search features.

The full restored offline runner `powershell.exe -NoProfile -File tests/RunFullRegression.ps1 -Offline` completed with native exit 0 in 79.63 seconds. Its 32 suite summaries report 1,042 passes, plus 14 tokenizer parity checks, for 1,056 passes, zero failures and three Windows symlink creation skips because the required privilege was unavailable. LAN HTTP ran. The runner reported managed processes exited and port 8080 free, and `target/regression-temp` was empty. The process-local PATH contained one Node executable. The log is retained at ignored `out/phase-7e-withdrawal-full-regression.log`. This is scoped local closure, not institutional deployment readiness.

## Post-SPL Smart Search planning

For the academic final, retain all six explicit modes and independently testable retrieval algorithms. The planned post-SPL primary interface would offer Smart Search, Exact Phrase Search and Advanced Search, with optional additional controls preserving individual retrieval modes. Smart Search would selectively coordinate Basic Keyword, Fuzzy, Prefix and Substring. Evaluate ranking fusion, exact-match priority, multi-term semantics, deduplication, false positives, work budgets, Top-K, highlighting consistency and English/Bangla relevance on representative institutional queries before choosing the coordination policy. Combining all results does not by itself establish better quality. See the [post-SPL roadmap](docs/POST_SPL_PRODUCT_ROADMAP.md).

## Phase 9B scope and Phase 9C

The student defers dedicated Bijoy Classic legacy-font PDF recovery to the post-SPL product track. Existing Bijoy DOC/DOCX conversion and native Unicode Bangla/English PDF support remain in academic scope. Phase 9C covers bounded English/Bangla OCR and image/scanned-PDF ingestion. General OCR may incidentally recognize a visually rendered legacy PDF. Dedicated legacy PDF compatibility is not an academic acceptance requirement. Organization, controlled access, UI/UX, LAN and final verification remain outstanding.
