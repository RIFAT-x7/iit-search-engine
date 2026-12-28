# SPL-1 scope decision register

Rifat Al Maruf, BSSE1705, Institute of Information Technology, University of Dhaka. Registered 2026-12-28 from the student's completed questionnaire supplied with the Phase 9D authorization. The rationale column records the implementation rationale. It does not attribute extra wording to the student.

| ID | Questionnaire | Selected option verbatim | Rationale and implications |
| --- | --- | --- | --- |
| SPL1-R01 | How should documents be organized? | B. Flat categories (Recommended) | A single level makes collection navigation and reassignment easy to demonstrate. |
| SPL1-R02 | Who defines the categories? | B. Administrator-managed categories (Recommended) | A collection owner maintains the shared list and resolves duplicate names. |
| **SPL1-R03** | Can a document belong to multiple categories? | **C. Categories plus multiple tags** | The customized choice preserves a primary grouping and allows several descriptive labels. |
| SPL1-R04 | Should users be able to filter search results by category? | B. All categories or one selected category (Recommended) | One selectable category provides an explicit query constraint across the six modes. |
| SPL1-R05 | How should existing documents be handled? | A. Assign uncategorized by default (Recommended) | Existing collections remain searchable without individual edits or re-upload. |
| SPL1-R06 | What level of authentication should SPL-1 include? | B. Administrator and reader accounts (Recommended) | Phase 9E must establish both identities before the final release. |
| SPL1-R07 | Who should create reader accounts? | A. Administrator creates and manages accounts (Recommended) | The collection owner controls account provisioning and lifecycle. |
| SPL1-R08 | What permissions should the roles have? | A. Administrator and read-only reader (Recommended) | Phase 9E must enforce reader restrictions in the server. |
| SPL1-R09 | Should documents have different access permissions? | B. Reader-visible and administrator-only documents (Recommended) | Phase 9E must enforce visibility across every document disclosure path. |
| **SPL1-R10** | How should administrators access the system? | **B. Administrator access from the LAN** | The customized choice requires verified authentication, role checks and HTTPS before LAN administration is enabled. |
| SPL1-R11 | Should LAN readers have to log in? | A. Yes, reader authentication required (Recommended) | Phase 9E must require an authenticated reader session to access the LAN collection. |
| SPL1-R12 | What document metadata should we introduce? | A. Filename, category and visibility (Recommended) | Phase 9D covers filename and category. Phase 9E implements visibility and its enforcement. Tags are covered by R03. |
| SPL1-R13 | Should administrators be able to rename documents? | A. Yes, with safe managed rename (Recommended) | Rename must preserve originals, extracted content and applicable settings across restart. |
| SPL1-R14 | Should we introduce a document dashboard? | B. Simple statistics and category summary (Recommended) | Show server-derived counts and sizes from the published collection. |
| SPL1-R15 | What happens to the six search modes? | A. Retain all six separately for SPL (Recommended) | Each algorithm stays selectable and keeps its accepted ranking and query rules. |
| SPL1-R16 | How extensive should the UI polishing be? | B. Cohesive professional interface (Recommended) | Phase 9D adds functional controls using the current style. Phase 10A consolidates presentation. |
| SPL1-R17 | Should the entire interface support Bangla? | A. English interface with bilingual search (Recommended) | Preserve Unicode indexing and retrieval for English, Bangla and mixed-language text. |
| SPL1-R18 | Should original documents have embedded previews? | B. Add PDF/image original preview where feasible (Recommended) | Phase 10A assesses supported formats and integrates preview with the verified access policy. |
| SPL1-R19 | How should we handle LAN security? | B. Authenticated LAN with properly configured HTTPS (Recommended) | Phase 9E implements the security boundary. Phase 10B verifies it on physical LAN devices. |
| SPL1-R20 | Should we increase upload and OCR capacity now? | A. Retain accepted resource limits (Recommended) | Keep existing format, collection, extraction and worker bounds. |
| SPL1-R21 | What should be demonstrated during the final? | B. Complete end-to-end academic workflow (Recommended) | Show representative workflows in the primary demonstration and keep additional evidence ready. |
| SPL1-R22 | How should we deliver the final application? | B. Reproducible launcher and setup documentation (Recommended) | Phase 10C must verify the packaged release and its setup instructions on the supported environment. |

## Working interpretations

- Each document has one primary flat category and zero or more optional tags. Multiple primary categories remain a post-SPL enhancement.
- Tags are editable organization metadata. Automatic tagging, tag ranking and advanced tag-based retrieval are deferred.
- Visibility belongs to the final metadata model. Its configuration and operational enforcement are introduced together in Phase 9E.
- Phase 9E introduces LAN administrator access through verified authenticated HTTPS and role authorization. Existing listener restrictions apply through Phase 9D.
- These are the current academic requirements. Institutional feedback and new requirements can inform a later release through a recorded scope decision. The [academic roadmap](SPL1_FINAL_ROADMAP.md), [post-SPL roadmap](POST_SPL_PRODUCT_ROADMAP.md) and [scope change log](SPL1_SCOPE_CHANGELOG.md) track those distinct commitments.
