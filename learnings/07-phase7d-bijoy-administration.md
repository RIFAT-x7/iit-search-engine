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

The student reports Phase 7D.5B.2 Batch 1 passed (13 checks) and Phase 7D.5B.2a passed (14 checks). Automated reports for the reversible-review implementation are Admin browser model 58/58 and search browser model 110/110, syntax checks, diff check, fresh Java compilation and launcher asset verification, all with native exit code zero. These evidence sources are distinct. Integrated Advanced review Batch 2 and all remaining acceptance batches are pending. Mapping distribution clearance remains unresolved; private fixtures and ignored evidence are preserved.
