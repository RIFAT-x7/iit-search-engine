# Known limitations and evidence

Phase 7G is closed for local acceptance. Student-reported browser checks and automated verification are recorded separately. [Phase 7G measurement details](PHASE_7G_OPERATIONAL_CAPACITY.md) | [Academic roadmap](SPL1_FINAL_ROADMAP.md) | [Post-SPL roadmap](POST_SPL_PRODUCT_ROADMAP.md) | [Master inventory](../PLANNED_FEATURES.md)

- Mixed collections allow 250 documents, previously 100, with the 32 MiB aggregate original-byte ceiling unchanged. DOCX admits 5 MiB; TXT, PDF and restricted DOC admit 1 MiB each. Parser, text, token, candidate, metadata, worker and timeout safeguards remain independently enforced.
- Unchanged mixed documents reuse normalized tokens, while each update still builds a complete index generation. In the matched 96-document workload, median replacement-thread allocation was 41,326,832 bytes before and 9,149,176 after. Observed peak process working set was 240,750,592 and 187,326,464 bytes respectively. These are local measurements, not general guarantees.
- The 250-document near-cap workload held 32,414,906 original bytes. Median replacement was 276.87 ms, same-JVM reopen 370.56 ms, and observed peak process working set 557,481,984 bytes. Fixture construction and the harness contributed.
- A genuine 31,232-byte DOC conversion recorded separate worker G1 heap-pool peaks of 7,340,032 Eden, 3,387,848 old and 1,048,576 survivor bytes. These are not a simultaneous total or worker process peak. Genuine large native DOC profiling remains open.
- Two native Bangla PDFs returned a known keyword but missed a known phrase. The pure legacy PDF yielded no Bangla letters. Text order, font mapping and broader extraction fidelity need representative evaluation.
- DOC font inheritance remains unresolved. No inherited-only legacy-font control was established. Genuine binary DOC HTTP verification above 256 eligible groups remains open. The earlier oversized binary DOC HTTP rejection exercised the byte limit.
- PDF and DOCX admit bounded supported profiles. DOC uses a restricted worker whose process boundary is not a complete operating-system sandbox. Independent extraction and collection ceilings can reject a file before its byte limit.
- The full offline regression recorded 1,069 passes, zero failures and three Windows symlink privilege skips, native exit 0 in 71.10 seconds, including 26 LAN HTTP checks. Skips are not passes. Automated and student-operated evidence are distinct.
- Phase 7E direct Bijoy query encoding controls were deliberately withdrawn. The recovery archive is at 71b78a45886f73e72d2406ac336d135cdfa9a6ca. Document conversion remains explicit and review-based.
- Historical Phase 8A three-device acceptance is student-reported. Current-build bilingual physical LAN acceptance remains pending. The read-only LAN prototype uses plain HTTP and lacks institutional identity, TLS and per-document authorization.
- Updates may need reconciliation after a lost response. Persistent files and in-memory publication are not fully crash-atomic. Installation, backup and recovery are not an accepted institutional operating procedure.
- Mapping provenance and distribution clearance, representative OCR quality, larger-scale capacity, accessibility and target-environment security remain open. Academic release and institutional deployment are separate decisions.


- The student reports the 251st upload showed a generic resource-limit error. Final academic UI/UX polishing must investigate accurate, actionable collection-count feedback and compact MB-style upload-limit presentation while preserving internal precision and safeguards.
