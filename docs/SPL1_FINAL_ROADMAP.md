# SPL-1 academic final roadmap

This track has priority until the academic final is completed. Semester theory examinations are expected to begin January 3, 2027. The SPL final is expected in late January, but its exact date is unconfirmed. These are planning assumptions, not verified institutional deadlines. Reserve 7–10 feature-free days for preparation when the confirmed schedule permits.

[Master inventory and history](../PLANNED_FEATURES.md) | [Post-SPL roadmap](POST_SPL_PRODUCT_ROADMAP.md) | [Known limitations](KNOWN_LIMITATIONS.md)

The historical midterm feedback is student-reported. The student separately reports that basic fuzzy retrieval was a supervisor requirement and partial/substring retrieval was planned. The exact final supervisor scope, especially accounts and access control, remains to be confirmed. This sequence records student-approved planning and does not authorize implementation by itself.

| Order and priority | Feature and status | Acceptance and dependencies |
| --- | --- | --- |
| A — Immediate | Phase 7G locally closed after student-reported browser acceptance and automated verification | The student reports the 249-to-250 workflow, rejection at 251, search, original hash, replacement, failed replacement and deletion passed. See the [Phase 7G record](PHASE_7G_OPERATIONAL_CAPACITY.md). |
| B — Core | Phase 9A bounded fuzzy, prefix and substring retrieval locally closed. Fuzzy is a student-reported supervisor requirement. | Java algorithms cover English and Unicode Bangla, bounded expansion, ranking, snippets and Top-K. Automated tests and synthetic evaluation are recorded. The student reports all 15 browser acceptance checks passed. [Phase 9A guide](PHASE_9A_CLASSICAL_RETRIEVAL.md) |
| C — Core | Native Bangla PDF fidelity and OCR for scanned PDFs and images planned | Characterize or improve reading order and font mappings. Evaluate English, Bangla and mixed-language OCR on an academic corpus with ground truth and explicit recognition limits. Preserve original downloads and searchable text, bound resources and report failures. Corpus rights and runtime choices are dependencies. |
| D — Core, scope decision | Document organization and controlled access planned | Support title/filename retrieval, basic metadata/date filtering, functional accounts, sessions, roles and access control within confirmed academic scope. Verify direct endpoints and UI. Student and supervisor must confirm roles, visibility and storage requirements. |
| E — Core integration | Current-build physical LAN demonstration pending | Demonstrate end-to-end with authorized documents and bilingual queries. Record actual hosts, original download checks and shutdown. Historical Phase 8A three-device acceptance was student-reported. Confirm safe demonstration exposure. |
| F — After functionality | Consolidated academic UI/UX polishing planned | Replace verbose upload-limit paragraphs and exact byte counts with compact MB-style labels or bullets while retaining precise internal bounds. Investigate the generic 251st-document resource-limit message and provide accurate, actionable collection-count feedback. Preserve accessibility, validation and security. Review instructions, labels, responsive layout, search, reader and management. Obtain student acceptance. |
| G — Final | Final verification and academic release planned | Complete regression and representative benchmarks, establish a stable Git release checkpoint, finish technical documentation and learning records, explain architecture, OOP, algorithms and complexity, and prepare presentation, demonstration, viva and skill exam. |

Accepted functionality remains the baseline. Academic release can be complete while the institutional product backlog remains open. If the confirmed schedule is insufficient, the student and supervisor decide scope and priorities.


Modern XLSX and legacy XLS spreadsheet ingestion are assigned to the post-SPL product track and excluded from the current academic final scope.

The next academic development priority is representative native Bangla PDF extraction fidelity, followed by bounded OCR and image/scanned-PDF ingestion. All six explicit search modes remain available for the academic final. Planned post-SPL Smart Search appears in the [product roadmap](POST_SPL_PRODUCT_ROADMAP.md).
