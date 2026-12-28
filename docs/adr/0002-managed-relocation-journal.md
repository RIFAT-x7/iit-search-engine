# ADR 0002 · Journaled managed filename relocation

Accepted for Phase 9D, 2026-12-28.

## Context and options

Rename can change the visible original, reader identity, index and two metadata files. Re-uploading under a new name would re-extract content and require separate deletion. Permanent aliases or a new persistent document ID would enlarge the change and complicate migration. Independent moves alone could leave one manifest referencing a missing filename after interruption.

## Decision and consequences

Prepare the candidate index in sorted filename order and reuse the original's indexed content. Before moving the original atomically, persist a journal with its exact old and new names and original SHA-256. For an organized deletion the destination is the private `previous` staging file. Validate disk originals and both metadata files before publishing the candidate. Roll back detected I/O failures before publication. Preserve the journal and require recovery if rollback fails.

Settle the journal before the next mutation or on reopen. Recovery requires exactly one matching source or destination. Update applicable Bijoy settings first and then settle organization metadata, so a second recovery after a partial settlement can repeat the check. The folder remains private to the cooperating store and requires atomic move support. This mechanism follows the existing interruption model and carries no system-wide power-loss durability guarantee.

The old link returns 404 once the new generation is visible. A collision under the existing case-insensitive, NFC filename comparison is rejected, including a case-only rename. Same-format extensions are accepted, including JPG and JPEG. Rename builds a full index generation but reuses the canonical text and retained mixed-collection tokens.
