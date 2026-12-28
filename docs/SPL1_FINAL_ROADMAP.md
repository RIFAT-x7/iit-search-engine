# SPL-1 academic final roadmap

This track has priority until the academic final is completed. Semester theory examinations are expected to begin January 3, 2027. The SPL final is expected in late January, but its exact date is unconfirmed. These are planning assumptions, not verified institutional deadlines. Reserve 7–10 feature-free days for preparation when the confirmed schedule permits.

[Master inventory and history](../PLANNED_FEATURES.md) | [Post-SPL roadmap](POST_SPL_PRODUCT_ROADMAP.md) | [Known limitations](KNOWN_LIMITATIONS.md)

The historical midterm feedback is student-reported. The student separately reports that basic fuzzy retrieval was a supervisor requirement and partial/substring retrieval was planned. The completed student questionnaire establishes the current academic baseline. Subsequent phases require their own implementation authorization. [Scope decisions](SPL1_SCOPE_DECISIONS.md)

| Order and priority | Feature and status | Acceptance and dependencies |
| --- | --- | --- |
| A — Immediate | Phase 7G locally closed after student-reported browser acceptance and automated verification | The student reports the 249-to-250 workflow, rejection at 251, search, original hash, replacement, failed replacement and deletion passed. See the [Phase 7G record](PHASE_7G_OPERATIONAL_CAPACITY.md). |
| B — Core | Phase 9A bounded fuzzy, prefix and substring retrieval locally closed. Fuzzy is a student-reported supervisor requirement. | Java algorithms cover English and Unicode Bangla, bounded expansion, ranking, snippets and Top-K. Automated tests and synthetic evaluation are recorded. The student reports all 15 browser acceptance checks passed. [Phase 9A guide](PHASE_9A_CLASSICAL_RETRIEVAL.md) |
| C — Core | Phase 9B representative native Bangla PDF fidelity locally closed | Student reports all 23 browser checks passed. Selected Unicode Bangla and mixed-language PDF cases are evaluated. Legacy-font and incomplete mapping limits remain. [Phase 9B record](PHASE_9B_BANGLA_PDF_FIDELITY.md) |
| C — Core | Phase 9C bounded OCR and image/scanned-PDF ingestion locally closed, student acceptance reported passed | Optional offline Tesseract supports printed English/Bangla on eligible pages, with original-byte downloads and bounded extraction. [Phase 9C record](PHASE_9C_OFFLINE_OCR.md) |
| Phase 9D | Document organization and persistent metadata, locally completed | Flat categories, tags, filtered retrieval, rename and dashboard are implemented. The student reported 48 of 48 checks on the pre-remediation build. Phase 9D.1 and 9D.2 address manifest recovery and content integrity. |
| Phase 9E | Accounts, authorization and verified HTTPS LAN administration, locally accepted | Administrator-created readers, sessions, role and per-document visibility checks, authenticated readers and HTTPS LAN administration. Exact route checks and security remediation passed locally. [Security acceptance](PHASE_9E_SECURITY_ACCEPTANCE.md) |
| Phase 10A | Consolidated professional UI/UX and feasible PDF/image original preview | Review responsive layout, accessibility and instructions. Use compact MB-style upload labels and accurate collection-limit feedback while preserving internal bounds. Integrate preview with authorization. |
| Phase 10B | Integrated physical LAN and security acceptance | Use authorized documents and bilingual queries across real devices. Record trust, sign-in, role separation, downloads and shutdown. Historical Phase 8A three-device acceptance remains student-reported. |
| Phase 10C | Final regression, reproducible delivery and academic release | Verify the packaged launcher and setup, freeze the tested academic release and reconcile all acceptance records. |
| Final assessment | Presentation, viva and skill examination | Rehearse the primary workflow, prepare supporting demonstrations and explain architecture, OOP, algorithms, complexity and evidence. |

Phase 9E is locally accepted through Phase 9E.6. The audit verified account, session, route, visibility and retrieval boundaries and added regressions for recovery, history reauthorization and login challenge capacity. Phase 10B retains physical multi-device certificate, role, browser history and revocation checks. Phase 10C retains final-build acceptance and release. [Phase 9E record](PHASE_9E_AUTH_FOUNDATION.md) · [Security acceptance](PHASE_9E_SECURITY_ACCEPTANCE.md)

Phase 10A refines the approved professional interface with these specific interactions:

- Partition administration into clear feature sections.
- Keep validation and error feedback visible while scrolling or provide suitable inline or toast feedback.
- Confirm destructive and sensitive operations.
- Add polished hover states, transitions and tasteful animations.
- Make long document selectors searchable or filterable.
- Present existing statistics with attractive cards, charts and category, format and extraction visualizations.
- Maintain cohesive design, responsive behavior and accessibility.

Accepted functionality remains the baseline. Academic release can be complete while the institutional product backlog remains open. If the confirmed schedule is insufficient, the student and supervisor decide scope and priorities.


Modern XLSX and legacy XLS spreadsheet ingestion are assigned to the post-SPL product track and excluded from the current academic final scope.

Phase 9C local closure includes final regression and the scoped dependency recovery review. Dedicated legacy Bijoy PDF recovery is deferred until after SPL-1. All six explicit search modes remain available for the academic final. See the [implementation tracker](SPL1_IMPLEMENTATION_TRACKER.md), [demonstration plan](SPL1_FINAL_DEMONSTRATION.md) and [product roadmap](POST_SPL_PRODUCT_ROADMAP.md).
