# Post-SPL institutional product roadmap

This track follows the SPL-1 academic final. The student intends a usable IIT or hall office product. Actual institutional deployment is not approved. The [master inventory](../PLANNED_FEATURES.md) retains historical commitments. The [academic roadmap](SPL1_FINAL_ROADMAP.md) has priority until the final. [Known limitations](KNOWN_LIMITATIONS.md) records current evidence.

| Priority | Work and status | Acceptance, dependencies and rationale |
| --- | --- | --- |
| High | Larger per-format and collection capacities, deferred; thousands of documents and realistic concurrent users | Measure ingest, replacement, deletion, search, restart and recovery on authorized workloads. Measure peak server and worker heap and process memory. Raise bounds only when justified. |
| High | Genuine incremental indexing and persistent index structures, evaluation planned | Compare correctness, atomic publication, restart, recovery, storage and performance before adopting a design. |
| High | Native large DOC, inherited fonts and producer compatibility, partly implemented | Use authorized documents and reviewed transcriptions. Verify HTTP rejection with a genuine binary DOC with more than 256 eligible groups. The prior oversized DOC rejection tested bytes. |
| High | Broader PDF extraction and OCR quality, planned | Build on the Phase 9B native repairs and bounded Phase 9C printed-text OCR. Evaluate more producers, complex layouts, mapping failures, scanned PDFs and images in English, Bangla and mixed languages against representative ground truth, failure paths and resource bounds. Rights and corpus availability are dependencies. |
| High | Institutional accounts, roles, permissions, audit logs and security, planned | Build on the academic SQLite and Argon2id account foundation. Agree institutional identity, visibility and authorization policies, including disclosure through search, snippets, originals and direct endpoints. Verify isolation, auditability and recovery. |
| High | TLS, approved hosting and network boundaries, planned | Obtain stakeholder approval and complete target-environment security and physical multi-device acceptance. |
| High | Installation, backup, restore, upgrades, monitoring and recovery, planned | Demonstrate installation, recovery, restore and upgrade with representative data. |
| High | Mapping provenance, dependency licenses and distribution clearance, unresolved | Resolve source provenance, notices and distribution rights before publication or distribution. |
| Medium | Modern XLSX and legacy XLS spreadsheet ingestion and search, planned after SPL | Evaluate worksheet-aware and row/cell-aware extraction, result context and previews, original-byte downloads, English and Unicode Bangla, and evaluated Bijoy support. Bound parsing, prohibit macro and formula execution, and enforce document authorization. Excluded from the current academic final. |
| Medium | Advanced metadata, multiple primary categories, tag facets, bulk management, version history and improved duplicate detection, planned | Evaluate the Phase 9D one-category and optional-tag model with stakeholders. Preserve originals and permissions and test migration and recovery. |
| Medium | Full Bangla UI localization and advanced analytics, deferred | Evaluate terminology, accessibility and organization-wide reporting with intended users. Establish the disclosure rules for reports and dashboards. |
| Medium | Autocomplete, spelling suggestions, wildcard search and optional semantic retrieval, proposed | Confirm need and scope. Evaluate quality, performance and resource budgets. These are not confirmed original supervisor requirements. |
| Medium | Office-user feedback, usability studies and accessibility refinement, planned | Obtain authorized representative feedback and verify agreed acceptance criteria. |
| Final | Authorized institutional pilot deployment, not approved | Requires stakeholder approval, document rights, security and operating readiness, and target-network acceptance. Record pilot evidence separately from academic release. |

The student and stakeholders must settle real-document rights, hosting, identities, roles and pilot scope. Product work remains open after an academic release.

## Planned post-SPL Smart Search

The proposed primary interface has Smart Search, Exact Phrase Search and Advanced Search. Smart Search would selectively coordinate Basic Keyword, Fuzzy, Prefix and Substring retrieval, with optional additional search options preserving individual controls. Retain the independently testable underlying algorithms. Evaluate ranking fusion, exact-match priority, multi-term semantics, deduplication, false positives, workload budgets, Top-K, highlighting consistency and English/Bangla relevance using representative institutional queries before selecting a coordination policy. Combining all results does not establish improved retrieval quality. This feature is planned after SPL and is outside the academic final. All six explicit modes remain in the academic final.

## Legacy PDF recovery after SPL

Plan native legacy Bijoy PDF encoding and glyph recovery, dedicated legacy-font PDF OCR workflows, representative mixed Unicode/Bijoy/English PDF recovery, broader legacy fonts and PDF producers, and safe migration or recovery of older managed collections where required. Evaluate institutional extraction and OCR quality against representative ground truth, document rights, security and resource bounds. General academic OCR may incidentally recognize legacy-looking pages. Dedicated legacy PDF compatibility is deferred from SPL-1.

## OCR engineering after SPL

Evaluate larger image and scanned-PDF capacities, higher OCR-page limits and large-document processing; adaptive rendering resolution; and same-page region-level OCR. Measure peak Java heap and separately profile rendering and recognition. Develop hard native OCR memory containment, representative real-world Bangla accuracy evaluation, durable dependency provisioning and distribution, and safe institutional migration and recovery. These are planned investigations, not current capabilities.
