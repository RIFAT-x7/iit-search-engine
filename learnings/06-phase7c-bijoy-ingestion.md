# Phase 7C — Bijoy document ingestion

## Encodings and conversion

Unicode assigns Bengali characters their own code points. Legacy Bijoy documents often store Latin or other glyph codes whose visual interpretation depends on a font such as SutonnyMJ. Extracting those codes as Unicode text leaves search indexing the wrong characters. A font name alone does not prove that every run is legacy text, so conversion requires an explicit selection tied to the document.

`SutonnyMjTable` contains the attributed glyph correspondences. `SutonnyMjConverter.convert` substitutes and orders selected legacy text, reports unsupported input, and leaves unselected text intact. Bengali reph represents a preceding ra and virama, while ya-phalaa is a subjoined ya. Pre-base vowel signs and split vowels require logical Unicode ordering even when legacy glyphs occur in visual order. Conjuncts join consonants with virama. Ordering and validation matter because blindly replacing each character can yield invalid or misleading text. Two standalone visarga vectors remain unsupported. The mapping identifier is `sutonny-2000-banglakit-3`.

## Selection and extraction

`DocxBijoySelection` discovers eligible run groups and binds selections to document bytes and layout. `DocxTextExtractor` applies explicitly selected conversion before assembling canonical text. It also handles supported ZIP metadata while enforcing archive and extraction checks. Selection and extraction do not establish linguistic accuracy for every document or font.

Binary DOC admission is an internal restricted option. `LegacyDocAdapter` delegates parsing to an isolated worker rather than loading the binary parser into the main application. `DocWorkerBundle` verifies the configured Java executable, manifest, worker and dependency hashes. `DocWorkerSupervisor` stages a private snapshot, launches the worker, reads bounded protocol output, and owns termination and cleanup. The worker protocol and `BijoyRequest` bind discovery and conversion to the input and version `bijoy-3`.

The request deadline covers verification, staging, launch and result acceptance cooperatively. Native filesystem and process operations can block beyond it. Staging and managed storage require operator-controlled directories and ancestors. Windows tests exercised genuine symbolic links and NTFS junctions. Path-based checks do not remove every concurrent replacement race.

## Persistence and recovery

`DocumentStore.addBijoyDocx`, `addBijoyDoc`, and their replacement operations store original bytes separately from canonical extracted text. Search and document access use the published canonical representation, while original downloads retain the input bytes. `ManagedBijoyMetadata` encodes versioned IBT1 selections and pending changes. The store writes pending settings before moving an original, settles settings before publishing the new index, and uses fingerprints to resolve an interrupted transaction on reopen. Failed replacement uses rollback and reports recovery failures. This protects tested process interruptions, while physical power-loss durability remains unproved. Incompatible versions and stale bindings fail closed.

## Evidence and presentation questions

The seven-document acceptance used independent write and read JVMs, original-byte comparisons, canonical text comparisons, explicit selections, reload and search checks. Separate prior snippet checks are documented in the feasibility report. These observations cover the supplied documents. Full independent linguistic transcription remains open. Inherited DOC font resolution, PDF Bengali extraction, and Phase 7B and 7D browser and physical LAN acceptance also remain open.

The table derives from pinned BanglaKit material, which identifies an avro.py dictionary as an upstream source. The immediate MIT notices are in `docs/BIJOY_DIGITS_ATTRIBUTION.md`. Earlier mapping provenance and distribution decisions remain with the owner. See `docs/PHASE_7C_BIJOY_FEASIBILITY.md` for exact evidence and limitations.

For an exam, trace how a selection binds to bytes, how canonical text reaches search and reader access, and how IBT1 recovery distinguishes a before-state from an after-state. Explain why a cooperative timeout and a successful junction test have narrower guarantees than a hard filesystem deadline or complete race immunity.

## Worked trace from a DOCX to a search result

1. A caller provides the original DOCX bytes to `DocxBijoySelection.discover`. Discovery identifies groups of eligible font-aware runs and returns a binding derived from the document and discovery structure.
2. The caller chooses group indices. The selection records that binding and converter version. The discovery result is a candidate list, not a language classifier. A mixed document can contain native Bengali, English and legacy glyphs in separate runs.
3. `DocumentStore.addBijoyDocx` verifies the selected groups during extraction. `DocxBijoySelection.extract` checks the binding, version and group structure. A stale or incompatible selection fails instead of being applied to another document.
4. `DocxTextExtractor` extracts visible content and applies conversion only to selected groups. `SutonnyMjConverter` performs substitutions and reordering. Unsupported sequences are reported, allowing the operation to fail rather than silently treating an uncertain spelling as confirmed text.
5. The store retains the source bytes and builds its candidate search state from canonical text. After publication, search and reader paths see the same indexed representation. The source file remains the original DOCX.

The DOC path follows the same explicit-selection principle with a different trust boundary. `LegacyDocAdapter.discoverBijoy` asks the worker for byte-bound ranges. `extractBijoy` sends selected ranges back to the worker. The worker validates its protocol arguments and selection rather than trusting a stale range from the caller. The internal restricted store entry points are `DocumentStore.addBijoyDoc` and `replaceBijoyDoc`.

## Unicode ordering examples

Reph is logically Bengali ra followed by virama before the consonant it modifies. Its visual position in a legacy encoding can occur elsewhere. The converter uses an internal marker during substitution and resolves it in the appropriate logical location. A pre-base vowel sign can appear before a consonant in the legacy string even though Unicode stores the consonant first. Some vowel signs contain visual halves that must be composed after the legacy order is resolved. Ya-phalaa uses a virama and ya, including specific accepted initial-vowel cases. Conjuncts combine consonants with virama. The source's `movePreBaseVowels`, `resolveReph` and `validMarks` routines show the exact supported operations. The resulting text reflects the chosen mapping, and independent transcription is needed to establish whether the original author intended the same spelling.

## DOCX archive and worker boundaries

DOCX is a ZIP package with XML parts and relationships. `DocxTextExtractor` validates the archive before parsing, enforces size and entry restrictions, and rejects unsafe or malformed structures. Compatibility for supported ZIP extra fields does not remove those checks. Extraction must also respect document structure, including paragraph boundaries, hidden content and fields. `DocxTextExtractorTests` exercises archive checks and extraction behavior.

The DOC worker receives a staged copy rather than direct access to the caller's array. The input limit is 1,048,576 bytes. `Frame` limits decoded text to 200,000 UTF-16 units, payload to 600,000 bytes and stderr to 16,384 bytes. The supervisor permits at most two active requests, clears JVM option environment variables, creates a per-job temporary directory, and checks the worker's pinned installation. It drains stdout and stderr with bounded capture. `Frame.read` checks the protocol version, status and payload before accepting a result. A failed worker, invalid output, timeout or cleanup failure prevents a successful extraction.

Isolation is a process and resource boundary, not a general operating-system sandbox. The request deadline uses monotonic checks between operations. Native filesystem I/O and process creation can overrun it. A process that starts late is retained for termination and cleanup. A concurrent shutdown waits for owned work or reports failure. Staging must be protected from untrusted writes because path identity and no-follow checks cannot close every race on Windows.

## Transaction walkthrough

For a managed replacement, `DocumentStore.change` constructs a candidate state, records pending metadata with before and after fingerprints, and performs the atomic file move. After the original has moved, it settles settings and publishes the candidate index. A failure attempts rollback. If rollback cannot be confirmed, the store reports the failure and requires recovery before further mutation.

On reopen, `DocumentStore.rebuild` reads IBT1 state. `pendingFingerprint` compares the visible original with the recorded before and after values. A matching before-state retains the old selection, while an after-state settles the new selection. An unexpected fingerprint fails closed. A same-byte update is resolved using the recorded selection rules. This is evidence for the tested interruption cases. Filesystem flush behavior during sudden power loss needs separate acceptance.

`ManagedBijoyMetadata` records format-specific selections and versions. Rejecting an incompatible version prevents old persisted offsets or group IDs from being reinterpreted under new mapping rules. The original document can be rediscovered and explicitly selected under the current version.

## Validation and viva practice

The final offline regression reported 1018 suite passes plus four separately printed startup checks. Individual suites use different counting units. The real symbolic-link tests exercised external and dangling TXT links, managed collection roots and linked PDF originals. A separate real NTFS junction probe covered staging and managed-store paths. An eligible test token was required to create symbolic links. The application itself has no administrator requirement.

The seven-document write/read test checked actual supplied Word documents in separate JVMs, including source bytes, canonical text, persistence and retrieval. Earlier snippet evidence used a separate process. Neither set proves correctness for every Bijoy spelling, every DOC font inheritance case, every Windows storage provider or Bengali PDF extraction. The project owner still needs to decide whether the available upstream provenance and notice delivery support the intended distributions.

Questions for practice

1. What information would be lost if the application saved only converted text and discarded original bytes?
2. How do a document binding and a mapping version prevent a previously valid selection from being applied to changed input?
3. Why can a timed-out request take longer than its deadline to return on Windows?
4. What should happen if the visible original matches neither fingerprint in a pending IBT1 record?
5. Which observations distinguish fixture parity, real-document acceptance and complete linguistic accuracy?
