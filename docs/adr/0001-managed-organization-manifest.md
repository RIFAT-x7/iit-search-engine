# ADR 0001 · Versioned organization metadata

Accepted for Phase 9D, 2026-12-28.

## Context and options

The managed store holds visible originals beside private Bijoy settings. Filenames identify current originals. The numeric IDs are rebuilt in filename order for each index generation. Extending the Bijoy format would bind general organization metadata to a format-specific conversion feature. Per-original sidecars would add more files and collision classes and complicate atomic category changes. A database would add a second source of truth and a new dependency.

## Decision and consequences

Use a separate `.iit-store/organization` manifest. It holds a bounded, immutable map of category IDs to labels and sparse filename-to-category/tag entries. Use a fixed `uncategorized` ID and generated UUIDs for editable categories. Absence of a manifest or a document entry gives the default. The reader validates the header, version, counts, labels and references. See the Phase 9D record for recovery of a malformed file or a collection changed outside the store.

These defaults describe the legacy format. For protected collections, version 4 adds explicit reader grants, a protection marker and fail-closed startup. An absent grant is administrator-only. [Document visibility](0008-document-visibility-and-retrieval.md)

The collection lock serializes writers. Replacing a forced staging file atomically commits metadata-only changes. Attach the new metadata to the same immutable generation as the existing index. Reuse the index, its normalized vocabulary, originals and extracted text. Readers capture one generation per request. Independently issued requests can observe different generations.

Organization edits leave the originals and existing Bijoy settings intact. Older executables may reject the new private entries. Keep a full backup from before organization edits when retaining the option to revert.

## Phase 9D.1 initialization and recovery

The original version 1 design treated every missing manifest as legacy. The closure review reproduced a silent fallback to default categories and empty tags after manifest loss. A versioned initialization marker provides independent evidence that the collection expects a manifest. Version 2 manifests require the marker, so loss of either file individually fails closed. The payload layout and relocation protocol are unchanged.

Writing a marker before any valid manifest could leave a recoverable interruption looking like manifest loss. Publishing the requested data before the marker could allow acknowledged metadata to disappear without evidence. The selected ordering publishes an empty version 1 manifest first, then the marker, and finally the requested state or journal. A valid existing version 1 manifest is adopted only after validation, preserving any existing assignments and resolving its journal through the normal recovery path. Staging files serve as temporary writes and are never replayed.

Losing both files while the store is offline leaves no local evidence of initialization. The protection also cannot retroactively establish that a missing version 1 acceptance-build manifest once existed. A verified full backup remains the recovery source.

## Phase 9D.2 content integrity

Version 3 requires SHA-256 verification against the separately persisted initialization record. Older manifests acquire a digest only after successful validation. The store forces a proposed manifest to staging, then atomically publishes a record containing both digests. The atomic manifest replacement consumes the staging file. Its presence selects the old digest, and its absence selects the new digest. The next write settles the record before changing staging. This also applies to publication and settlement of relocation journals.

The stored digest detects mismatches in the exact binary bytes. The files share one storage failure domain and coordinated modification of both can defeat the check. A verified full collection backup remains the recovery source.
