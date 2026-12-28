# SPL-1 implementation status

Use **Not Started**, **In Progress**, **Completed**, **Blocked** and **Deferred**. Automated verification, student acceptance and final-build acceptance are tracked separately.

| Component | Requirements | Implementation | Automated verification | Student/final-build acceptance |
| --- | --- | --- | --- | --- |
| Phase 9D managed categories, tags and compatibility | R01–R03, R05, R12 | Completed | Phase 9D and Phase 9D.1 evidence in verification record | Completed for the student-operated Phase 9D build |
| Phase 9D filtering, rename and dashboard | R04, R12–R14 | Completed | Completed for Phase 9D | Completed for the student-operated Phase 9D build |
| Six explicit modes, English UI with bilingual search, retained capacity | R15, R17, R20 | Completed | Completed through Phase 9D | Not Started for final build |
| Phase 9E accounts, reader provisioning, roles, visibility, authenticated HTTPS LAN | R06–R12, R19 | Completed for local acceptance through Phase 9E.6. | Completed locally. 1,810 offline regression passes with three Windows symlink privilege skips. [Security acceptance](PHASE_9E_SECURITY_ACCEPTANCE.md) | Physical and final-build acceptance pending in Phase 10B. |
| Phase 10A polished interface and feasible original previews | R16, R18 | In Progress. Phase 10A.1 implements the shared shell and search experience. | See the [Phase 10A.1 record](PHASE_10A_DESIGN_SEARCH.md). | Student visual acceptance pending. |
| Phase 10B physical LAN and full authorization acceptance | R10–R11, R19, R21 | Not Started | Not Started | Not Started |
| Phase 10C reproducible delivery and release | R22 | Not Started | Not Started | Not Started |
| Demonstration, backup inventory and technical explanation | R21 | In Progress | Not Started for final build | Not Started |
| Post-SPL extensions | Product roadmap | Deferred | Deferred | Deferred |

Historical student-reported Phase 9C acceptance covered 36 of 36 checks. The student reported 48 of 48 Phase 9D browser checks before the storage recovery remediations. Phase 9D.1 passed 35 focused storage checks and 1,239 regression checks. Phase 9D.2 passed 43 focused storage checks and 1,247 regression checks. Phase 9D is locally completed. Final integrated acceptance remains separate.

Phase 10A retains the detailed interaction requirements in the [academic roadmap](SPL1_FINAL_ROADMAP.md), including visible feedback, confirmations, searchable document selection, statistics visualizations, motion and accessible responsive sections.

[Phase 9D verification](PHASE_9D_DOCUMENT_ORGANIZATION.md) · [Phase 9E foundation](PHASE_9E_AUTH_FOUNDATION.md) · [Traceability](SPL1_TRACEABILITY_MATRIX.md)
