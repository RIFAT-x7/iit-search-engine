# Phase 7D: Bijoy administration and evidence

Phase 7D connects the restricted Phase 7C document conversion core to local administration. Read [Phase 7C ingestion](06-phase7c-bijoy-ingestion.md) first for encoding, mapping and worker details; this note focuses on the browser workflow and its evidence.

## From upload to searchable text

`AdminDocumentHandler.handle` accepts administrative requests through the existing local authentication and validation boundary. LAN remains read-only. `BijoyAdminSession` owns one bounded pending upload: at most 1 MiB and five minutes. Reservation and discovery use operation identifiers, so cancellation can invalidate an in-flight discovery without allowing its late result to create a usable session. A busy operation keeps ownership until it finishes. A lost reservation response can occupy the slot until expiry.

The browser in `web/admin.js` shows eligible groups with explicit selections. Nothing is converted merely because its text resembles Latin. For example, selecting group 0 while leaving group 1 unchecked requests conversion only for group 0. Native Unicode and English must remain intact. For DOCX, `DocxBijoySelection` binds selection to the uploaded bytes; for DOC the worker supplies bound ranges. The system rejects stale or invalid selections.

`BijoyAdminSession.preview` uses the existing converter and authoritative extraction, then reconstructs the document using the actual displayed converted group values. It compares that reconstruction with authoritative canonical text and rejects mismatches or unresolved conversion. This is stronger than calling extraction twice and comparing identical calls. Preview does not publish a collection change. Display truncation is separate from verification.

On confirmation `commit` calls the existing managed store, which persists the explicit selection with transaction and recovery handling. Original bytes remain available for download while the canonical extracted text drives indexing, snippets and the reader. Replacement checks the collection generation and uses the same transaction safeguards. See `DocumentStore` and the Phase 7C notes for persistence and rollback details.

## Restricted DOC and filesystem evidence

Ordinary startup keeps binary DOC disabled. The operator may start `SearchServer --managed-bijoy-doc` with a verified worker and private staging directory. The worker is process-isolated, not a complete operating-system sandbox; its deadline is cooperative for native filesystem operations. No browser request configures the worker.

A Windows cleanup failure initially appeared after six functional managed DOC checks. Controlled tests showed that Java deletion of an empty ReadOnly directory failed. A ProcMon capture then recorded GoogleDriveFS.exe setting ReadOnly on the test staging directory. The student exited Google Drive and both affected suites exited zero: six managed DOC functional groups and eight restricted DOC process checks. Keep Google Drive exited during compilation, testing and operation in this synchronized workspace; use unsynchronized, operator-controlled storage for deployment. This observation does not explain every historical Windows filesystem denial.

## Acceptance and remaining work

The student reports headed-browser acceptance of seven genuine Word fixtures, including byte-identical original downloads, mixed-language search and restart persistence. See the [acceptance record](../docs/PHASE_7D_BIJOY_MANUAL_ACCEPTANCE.md) for scope and remaining manual checks. Automated suite results, student reports and pending checks are different kinds of evidence.

Phase 7D.5A adds Select All and Clear All across the full discovered set, individual selection counts, and expandable candidate details. Candidates begin unchecked. Every effective selection change clears the authoritative preview; saving the selected conversion stays disabled until the current selection is previewed, and the commit still requires confirmation. Responsive CSS uses minimum-size grid columns, wrapping text that preserves line breaks, and separate backgrounds for original and converted previews. The student reports 15 successful headed-browser checks for these controls, conversion, retrieval, downloads and shutdown. Large candidate sets still require excessive scrolling; bulk does not provide assisted conversion. Large-document limits and legacy query input remain future work. PDF acceptance, complete independent linguistic transcription, inherited DOC font resolution, standalone visarga cases, power-loss durability, physical LAN acceptance and earlier mapping provenance remain open. No public distribution clearance follows from this local acceptance.

## Viva practice

1. Why is byte-bound explicit selection safer than converting every Latin-looking run?
2. How does reconstruction test the preview that the user actually sees?
3. Why does preserving original bytes not mean indexing those bytes directly?
4. What does a process boundary protect, and why is it not a complete sandbox?
5. What did ProcMon prove about one failure, and what did it not prove?

## Document-wide canonical preview contract

The authenticated preview route has two request modes. A form request with `view=canonical` and the active `session` plus selected `group` values returns `previewId`, `complete: true`, and the full canonical extracted `text`. Without `view=canonical`, the route retains the per-group original and converted preview used for granular review. The canonical response is produced by the same extraction and conversion path as indexing. It is not assembled by joining group strings.

The extractor accepts at most 200,000 UTF-16 code units. JSON escaping can use up to six ASCII bytes per code unit for control characters. The handler still measures the serialized response as UTF-8 bytes and enforces the 4 MiB cap, returning HTTP 413 above it. It returns complete text or an error and does not truncate. `previewId` identifies the returned response. Session identifiers, exact uploaded bytes and selected groups bind each request. Expired, cancelled, consumed or superseded sessions fail. The server stores no canonical preview cache or continuation token. Preview does not mutate the collection.

Focused automated verification reported 5 preview-equivalence, 24 session/DOC, 17 administrative HTTP, 4 restricted DOC HTTP, 26 LAN HTTP and 51 admin-browser checks. All native exits were zero. Frontend use of canonical mode and headed-browser acceptance remain pending for Phase 7D.5B.2.


## Reversible Simple review acceptance

In Simple review, ?Review without conversion? remembers the current nonempty selection, clears the active selection and requests authoritative canonical extraction without group IDs. ?Review with conversion? restores that selection, or selects all eligible groups if none was remembered, and requests a fresh canonical preview while remaining in Simple review. Zero-candidate documents do not show an unavailable conversion action. Effective selection changes invalidate preview and save eligibility; request generation, session and selection identity continue to reject stale responses. Remembered selection is cleared with session cancellation and belongs to that review only. Advanced review selection and paging remain available. Preview performs no collection mutation, and saving still requires an authoritative canonical preview and explicit confirmation.

The student reports Phase 7D.5B.2 Batch 1 passed (13 checks) and Phase 7D.5B.2a passed (14 checks). Automated reports for the reversible-review implementation are Admin browser model 58/58 and search browser model 110/110, syntax checks, diff check, fresh Java compilation and launcher asset verification, all with native exit code zero. These evidence sources are distinct. Integrated Advanced review Batch 2 and all five integrated acceptance batches are passed; the two timing-sensitive cancellation scenarios remain unexercised manually. Mapping distribution clearance remains unresolved; private fixtures and ignored evidence are preserved.


## Integrated Phase 7D.5B closure

Simple review automatically requests authoritative document-wide canonical text with all eligible groups selected. Advanced review retains global selection and eight-group pagination, per-group previews, and mode switching. Selection changes invalidate canonical text and save availability. The reversible Simple workflow remembers a nonempty selection before ordinary extraction, clears active groups, and requests canonical extraction without group IDs; returning to conversion restores the remembered set or selects all eligible groups and automatically refreshes canonical text. Zero-candidate documents hide this action. Session, generation and selection identity checks reject obsolete responses. Preview does not mutate the collection, and explicit confirmation remains required to save. Original document bytes are preserved.

The canonical preview contract uses authenticated `POST /admin/bijoy/preview` with the active session, `view=canonical`, and selected group IDs. Omitting group IDs performs ordinary extraction; omitting `view=canonical` preserves the advanced per-group preview API. The response is complete canonical extracted text with `previewId` and `complete: true`, generated through the production conversion and extraction path used for indexing. Extraction and serialized-response limits remain 200,000 UTF-16 code units and 4 MiB UTF-8 respectively; oversize content is rejected rather than truncated. Preview stores no cache or retrieval token and does not mutate the collection.

Reported automated evidence: 127 focused Phase 7D.5B.1 backend checks passed, all native exits zero; frontend Admin browser model 58/58 and Search browser model 110/110, syntax checks, fresh Java compilation, launcher asset verification and diff check passed, all reported native exits zero. Student-reported integrated acceptance totals 78 checks: Simple Batch 1 13/13, reversible conversion 14/14, Advanced Batch 2 16/16, pure/mixed Bijoy Batch 3 13/13, ordinary extraction/cancellation Batch 4 12/12, and final Batch 5 10/10. Seven Word documents uploaded; retrieval, seven readers, source-matching original download hashes, graceful shutdown and port release passed. Cancellation during discovery and cancellation during automatic canonical preview were not manually exercised due to fast completion and are not manual passes; automated cancellation coverage is distinct.

Phase 7D.5B integrated manual acceptance is complete. Later Phase 7D.5C acceptance and Phase 7D.6 local closure are recorded below. Phase 7E query conversion was later tested and withdrawn as recorded in `PLANNED_FEATURES.md`. Remaining work includes Phase 7F Bangla PDF extraction and four retained PDF fixtures; LAN integration and physical acceptance; OCR and institutional deployment; and mapping provenance and distribution clearance. Private fixtures and ignored evidence remain preserved.


## Phase 7D.5C student acceptance and 7D.6 gate

The student reports 20 consolidated Phase 7D.5C checks passed, including review and ingestion of a 512-group DOCX, 64 Advanced pages, cross-page and bulk selection, reversible conversion, canonical preview, search and reader, rejection of 513 groups without collection mutation, and graceful shutdown and port release. The browser showed a generic discovery failure for the rejected document. HTTP 413 is established by automated evidence, not independently by the screenshot. The student confirmed that the original groups-512.docx download SHA-256 matched after correcting the verification path. Earlier hash commands failed due to the working directory and protected test-directory traversal; they did not establish a content mismatch.

Phase 7D.5B contributed 78 student-reported passes and Phase 7D.5C contributed 20, for 98 total. The two earlier in-flight cancellation scenarios remain unexercised manually. Seven genuine Word documents and seven matching original SHA-256 comparisons were reported in Phase 7D.5B. These student reports remain distinct from automated checks.

Phase 7D.6 scoped local engineering closure is complete following the offline regression recorded below. Institutional deployment readiness remains pending.


## Phase 7D.6 offline regression and local closure

The established command `powershell.exe -NoProfile -File tests/RunFullRegression.ps1 -Offline` completed with native exit 0 in 77.09 seconds using a process-local PATH with one Node executable and LAN test address 192.168.0.107. Its 32 suite summaries total 1,042 passes, plus 14 tokenizer parity passes, for 1,056 reported passes, zero failures and three skips. The skips were Windows symlink creation checks lacking the required privilege. LAN HTTP ran and passed 26 checks. The runner reported managed processes exited and port 8080 free; the regression temporary directory was empty after the run. Google Drive was absent from the checked process list. Results are automated evidence and remain separate from the 98 student-reported checks.

An earlier run stopped after fresh compilation and Java suites because `RunHttpIntegrationTests.ps1` expected an obsolete startup usage string that omitted `--managed-bijoy-doc`. The server exited 1 and printed the correct current usage. The test now checks both the current usage and LAN usage. The complete runner was then rerun successfully. The established runner does not include every separate Bijoy-specific focused suite; the Phase 7D.5C focused results above remain distinct. Logs are retained under ignored `out/phase-7d-6-regression-resumed.log` and `out/phase-7d-6-regression-corrected.log`.

This is scoped local engineering closure. Institutional deployment requires the provisional Phase 9B capacity, reliability and usability work in `PLANNED_FEATURES.md`, including mapping provenance and distribution clearance. Phase 7E query conversion was later tested and withdrawn as recorded in `PLANNED_FEATURES.md`. Phase 7F Bangla PDF work, OCR and physical LAN acceptance remain future work.


## Phase 7E query decision

The student reports all 18 physical acceptance checks passed for the implemented legacy query conversion controls. Phase 7E.2A/2B and 7E.3A previously reported 193 and 219 automated passes respectively, with zero failures. The student subsequently chose the simpler Unicode search interface. The tested query implementation is preserved on local branch `archive/phase-7e-query-accepted`, commit `71b78a45886f73e72d2406ac336d135cdfa9a6ca`. Phase 7D code was restored at `9479cae6a591219ea87442f2809179bbffb5684f`, with 204 focused passes and six managed Bijoy document groups reported. The student also reports successful visual checks with Avro Unicode, Bijoy Unicode and English.

Document ingestion still converts explicitly selected legacy Bijoy into canonical Unicode and preserves original bytes. Search uses Unicode Bangla and English without encoding selectors. Direct legacy query conversion is archived and inactive. The restored full offline runner exited 0 in 79.63 seconds with 1,056 reported passes, zero failures and three Windows symlink privilege skips. Port 8080 was released and the regression temporary directory was empty. See `PLANNED_FEATURES.md` for the production-readiness backlog and scope of local closure.

## Phase 7D.5 and 7D.6 local closure

The browser queue accepts at most 25 selected files and processes one at a time. Each confirmed upload publishes through the existing managed index and refreshes inventory. Word review pauses the queue for a canonical preview and explicit confirmation or skip. A review session, its selected groups and its preview are scoped to the current document. Waiting files can be cancelled while the current operation finishes. Authorization loss, unconfirmed writes and failed inventory refresh prevent automatic continuation. The server retains final duplicate and filename validation, and originals remain available as uploaded bytes.

Candidate discovery uses legacy-font evidence, so the administrator checks the preview. DOCX allows 512 eligible groups and restricted DOC allows 256. The worker now identifies the DOC candidate cap separately from other output limits; updated worker builds need matching pins. Older worker bundles can still return the general output-limit response. The 1 MiB per-file limit and existing extraction bounds remain in effect.

The student reports the 20-file batch, Bijoy review and mixed outcomes, error handling, cancellation, search and reader, original DOC hash, replacement and deletion passed. The student separately reports all four final browser retests passed: the one-uploaded/one-skipped summary, no stale spinner, plural upload button and plural empty-selection wording. The full automated offline regression reported 1,067 passes, zero failures, three Windows symlink privilege skips and native exit 0 in 73.22 seconds, including 26 LAN HTTP checks. Browser-model checks and student-operated checks are separate evidence. Phase 7D.5 and 7D.6 are closed locally; institutional deployment and physical multi-device LAN acceptance remain open. See the [acceptance record](../docs/PHASE_7D_6_UPLOAD_QUEUE.md) and [roadmap](../PLANNED_FEATURES.md).

## Phase 7F follow-up

The 1 MiB upload limit in the earlier Phase 7D entries describes that checkpoint. The current server supplies per-format byte limits to the Document Manager. DOCX can now reach 5 MiB, while extracted text and archive expansion have their own fixed budgets. POI consumes the same parts that passed bounded inflation and validation. Unchanged published documents can share immutable original bytes across index generations while each generation still assigns its own document IDs. See the [Phase 7F capacity record](../docs/PHASE_7F_CAPACITY_RELIABILITY.md) for workloads and remaining limits.

The student reports Phase 7F browser acceptance passed for the exact 5 MiB DOCX and one-byte-over rejection, queue outcomes, highly compressible review and save, matching download SHA-256, and replacement with immediate highlighted retrieval. This student report is separate from the 1,069-pass automated offline regression. Phase 7F is closed locally. A final UI/UX polishing milestone remains planned, including compact presentation of the upload-limit paragraph. Institutional deployment and the remaining capacity, DOC reliability, provenance, OCR and physical LAN tasks remain open.

## Phase 7G operational capacity

A populated mixed collection still builds a complete candidate before publication. The builder reuses immutable normalized token sequences for unchanged documents, preserving stop-word positions and recalculating postings and document IDs for the new generation. This reduces short-lived allocations during writes, while retaining tokens adds live heap usage. The mixed document ceiling is 250. Original byte, extracted text, token, file and worker bounds still apply independently. Review transactions apply the existing serialized metadata byte bound to both pending and settled states before writing staging files. The [Phase 7G record](../docs/PHASE_7G_OPERATIONAL_CAPACITY.md) separates measurements, retained fixture observations, and pending student acceptance.

The student reports Phase 7G browser acceptance passed at the 250-document boundary, including rejection of a 251st upload, immediate search, original SHA-256 equality, replacement at capacity, rejected oversized replacement preserving the prior document, and deletion. The rejection displayed a generic resource-limit message. Academic UI/UX polishing will investigate accurate collection-count feedback and compact MB-style limit labels while retaining internal precision. The 1,069-pass automated regression is separate evidence. Spreadsheet ingestion is planned for the post-SPL product track.
