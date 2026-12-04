# Manual 17 — Phase 6 multi-format ingestion and final viva

**IIT, University of Dhaka · SPL-1 · Integrated application `f5d1d71`**

Follow one document through admission, extraction, indexing, retrieval and
presentation. The final worked example uses the same fictional collection as
the [demonstration runbook](../docs/PHASE_6F_FINAL_ACCEPTANCE_RUNBOOK.md).
For earlier algorithm derivations, see [phrase retrieval](03-02-exact-phrase-search.md),
[Boolean retrieval](03-04-boolean-search.md), the [Top-K heap](03-06-optimized-top-k.md)
and the [Phase 5 lifecycle](04-phase5-live-document-management.md).

## System architecture

```mermaid
flowchart LR
    E[Edge search, reader and Document Manager]
    H[SearchServer on loopback]
    A[AdminDocumentHandler]
    S[DocumentStore]
    F[Visible originals and private staging]
    P[TXT decoding / PDFBox / POI]
    C[Candidate index and content]
    R[Published EngineState]
    E -->|HTTP queries and file bytes| H
    H --> A --> S
    S <-->|verify, stage, move, reopen| F
    S --> P --> C
    S -->|verify then publish| R
    C --> R
    H -->|lookup or search one generation| R
    H -->|JSON, canonical text or originals| E
```

There are two pipelines. A writer validates a file, prepares a complete
candidate and makes it visible only after checking disk state. A reader
captures the already published generation and uses its matching metadata,
postings and document content. Restart builds fresh state from visible disk
originals. The CLI and fixed browser corpora still load immediate TXT files.

| Source | Responsibility |
| --- | --- |
| [Document.java](../src/Document.java) | Small search-result identity with filename and a generation-local integer ID |
| [DocumentFormat.java](../src/DocumentFormat.java) | TXT, PDF and DOCX identities with original media types |
| [IndexedContent.java](../src/IndexedContent.java) | Immutable association of document, format, owned original bytes and canonical Java string |
| [SearchEngine.java](../src/SearchEngine.java) | Candidate builder, published generation and custom retrieval algorithms |
| [DocumentStore.java](../src/DocumentStore.java) | Admission, filesystem ownership checks, mutation, rollback, restart and reload |
| [SearchServer.java](../src/SearchServer.java) and [AdminDocumentHandler.java](../src/AdminDocumentHandler.java) | Fixed assets, validated HTTP requests, document responses and authenticated writes |

**Original bytes** are the payload saved or downloaded. **Canonical text** is
the format-specific string indexed and shown in previews. A PDF can contain
instructions to draw characters rather than a flat text file. A DOCX is a ZIP
package containing XML and other parts. Indexing those raw bytes would miss the
human-readable words. Reconstructing a download from extracted text would lose
layout, package data and byte identity.

`IndexedContent` clones the incoming array and returns clones from
`copyOriginalBytes()`. `hasOriginalBytes()` compares arrays exactly. Text is an
immutable Java `String`. `EngineState` owns an ordered document list, an index
built and then left unchanged by the builder, and a read-only filename map.
In the managed path a lookup uses the **exact filename**. When admitting a
new name, `DocumentStore.collides()` uses NFC normalization and a case-insensitive
comparison to prevent ambiguous names such as `Notes.PDF` and `notes.pdf`.
The exact admitted spelling stays visible. UTF-8 encodability, device names,
path characters and file types are also checked. IDs are assigned in sorted
filename order and can shift after insertion or deletion.

## Extraction and limits

### TXT

`DocumentStore.decodeText()` uses a strict UTF-8 decoder. Malformed input and
NUL are rejected in the managed store. Empty TXT, BOM and line-ending
characters can survive decoding. The tokenizer later treats nonword
characters as boundaries. The fixed-folder TXT loader also decodes strictly
and uses its own loader rules. The HTTP layer serves originals from the
generation instead of reading the live path.

### PDF

[PdfTextExtractor.java](../src/PdfTextExtractor.java) checks the header, caps
input and counts pages. Its `PDFParser` subclass rejects encryption
before selection of a decryption handler, and the parsed document's
extraction permission is checked. It checks page content streams and uses a
`PDFTextStripper` subclass with position-based sorting and bounded canonical
output. Physical page boundaries, including contentless pages, are accounted
for. Blank or otherwise nonmeaningful extracted text is rejected. The profile
has a **1 MiB** input limit, **50 pages**, **200,000 UTF-16 units** and
**50,000 tokenizer positions**. Position-based sorting can change reading
order in multicolumn or unusual layouts. Image-only scans require OCR, which
is outside this application.

### DOCX

[DocxTextExtractor.java](../src/DocxTextExtractor.java) checks ZIP envelope
headers, names, sizes and the package view, then validates bounded inflated
members, content types, relationships and XML. The preflight disallows DTDs,
external XML entity resolution and unsupported package structures. External
relationships are checked against the admitted profile and extraction does
not follow external links. POI's `OPCPackage` and `XWPFDocument` expose the
admitted Word body. `BodyText` visits body paragraphs and tables, direct runs
and supported hyperlink text. Paragraph and row boundaries contribute
newlines, and cells contribute tabs. Directly hidden runs and field content
are excluded, and field region checks prevent unsupported cross-boundary
fields from being accidentally indexed. Header/footer parts may be validated
without becoming searchable. The extractor covers a controlled profile of
Word, with no page rendering, macro execution or comprehensive revision,
style or document-layout fidelity.

The DOCX limits are **1 MiB** input, **128 ZIP entries**, **2 MiB** per
inflated member, **8 MiB** inflated overall, XML depth **64**, **64**
attributes plus namespace declarations per element, name length **256**,
**200,000 XML events**, **200,000 UTF-16 output units**, and **50,000
tokenizer positions**. The mixed store separately caps the default original
size at **1 MiB per file** and the collection at **100 files**, **33,554,432
original bytes**, **2,000,000 canonical UTF-16 units**, and **500,000
tokenizer positions** including stop words. TXT is subject to the store caps,
while PDF and DOCX retain their extractor ceilings if a custom store allows
larger input.

[DocumentExtractionException.java](../src/DocumentExtractionException.java)
defines checked reasons. The extractor boundaries translate library
exceptions into sanitized outcomes. The HTTP handler maps these to small
controlled responses. Limits reduce resource exposure. General hostile-input
safety and hard caps on every parser allocation remain unproven.

### Legacy DOC

[LegacyDocAdapter.java](../src/LegacyDocAdapter.java) and
[DocWorkerSupervisor.java](../src/DocWorkerSupervisor.java) support a separate
experimental Java API. An explicitly configured deployment verifies the
bundle, JARs and Java executable, stages an owned copy and launches the
worker using a private temporary directory. POIFS and HWPF from Apache POI's
legacy stack read only an admitted profile, including checked CFB v3
allocation and a flat stream inventory. The demonstrated profile includes
ordinary text, certain tables and constrained field, story and revision
cases. Other producers, CFB variants, encryption and embedded storage limit
the portability of this experiment. See the [worker guide](../legacy-doc-worker/README.md)
and [child entry point](../legacy-doc-worker/src/main/java/edu/du/iit/spl1/docworker/LegacyDocChild.java).

The [DOCW v1 frame](../src/edu/du/iit/spl1/docworker/protocol/Frame.java)
has four magic bytes, a version byte, a status byte, a big-endian four-byte
payload length and exact UTF-8 payload on success. Failure frames carry no
payload. The parent checks length, UTF-8, status and process outcome and
bounds stdout and stderr. Ordinary limits include 1 MiB input, 200,000
UTF-16 output units, 600,000 UTF-8 bytes, 50,000 tokenizer positions,
two active jobs per supervisor and a 15-second deadline with three seconds
allowed for cleanup. The child JVM has a configured 256 MiB heap ceiling.
It remains a process under the user's operating-system permissions.
`DocumentFormat` has no DOC value, and the store and server do not call the
adapter. Normal startup needs no worker bundle and the Maven application
classpath excludes Scratchpad.

## Retrieval over the extracted text

[TextProcessor.java](../src/TextProcessor.java) lowercases with `Locale.ROOT`
and scans contiguous ASCII letters and digits. Punctuation and other
characters separate tokens. The ranked and Boolean paths use the searchable
frequency map. For keyword queries `process()` removes these twelve stop
words: `a an the and or is are of to in for with`. Boolean validation rejects
stop-word operands. [InvertedIndex.java](../src/InvertedIndex.java) stores
positions for the full sequence, including stop words, and only indexes
searchable frequencies for non-stop words when the candidate is built.
A position means a zero-based token number. UTF-16 display offsets used in
the browser are a separate representation.

### Worked mixed-format example

At startup or after the last of the three initial uploads, the original files
have these actual canonical strings. The TXT also has a final line feed.

| ID | Original | Canonical text |
| ---: | --- | --- |
| 1 | `lantern-notice.txt` | Harbor lantern meeting. Copperleaf lantern lantern. Café opens at dusk. |
| 2 | `pier-map.pdf` | Harbor lantern chart. Glasswake marks the pier. |
| 3 | `watch-notes.docx` | Lantern watch beside the harbor. Moonquill keeps notes. |

The first line becomes `harbor lantern meeting copperleaf lantern lantern caf opens at dusk`.
The accent terminates the ASCII token `caf`. The PDF sequence is `harbor lantern chart glasswake marks the pier`.
The DOCX sequence is `lantern watch beside the harbor moonquill keeps notes`.

| Term | Searchable frequencies | Positional postings |
| --- | --- | --- |
| `lantern` | 1 → 3, 2 → 1, 3 → 1 | 1 → [1, 4, 5], 2 → [1], 3 → [0] |
| `harbor` | 1 → 1, 2 → 1, 3 → 1 | 1 → [0], 2 → [0], 3 → [4] |
| `the` | Empty map | 2 → [5], 3 → [3] |
| `glasswake` | 2 → 1 | 2 → [3] |
| `moonquill` | 3 → 1 | 3 → [5] |

`SearchEngine.search()` adds `tf(t,d) × idf(t)` for each **distinct**
searchable query term in a document. `tf` is the raw count and
`idf(t) = ln((N + 1) / (df(t) + 1)) + 1`, where `N` is the number of
documents and `df` the size of the term's frequency posting. The
implementation in the scoring loop is:

```java
double idf = Math.log((documents.size() + 1.0)
        / (documentFrequency + 1.0)) + 1.0;
for (Map.Entry<Integer, Integer> posting : postings.entrySet()) {
    scores[posting.getKey()] += posting.getValue() * idf;
}
```

For `lantern`, `N = df = 3` gives IDF 1.0 and scores 3.0, 1.0, 1.0.
The engine scans documents in filename order and insertion-sorts positives
by descending score. Its strict comparison preserves filename order on ties.
For `lantern glasswake`, the PDF gets `1 + (ln(4/2) + 1) ≈ 2.6931`, while
the TXT stays first at 3.0 and the DOCX third at 1.0. Repeating a term in
the query leaves its contribution unchanged. There is no length
normalization or cosine calculation.

- **Phrase `harbor lantern`.** For a start at position `p`, the next term
  must be at `p + 1` in the same document. The TXT and PDF both satisfy
  0 → 1. The DOCX begins with `lantern` and has `harbor` at 4. It fails.
  `retainPhraseStarts()` applies each offset to the same set of surviving
  starts using two pointers. `the harbor` matches DOCX because `the` still
  occupies position 3. Matches are unique and returned in filename order.
- **Boolean `lantern AND glasswake OR lantern AND moonquill`.** Intersect
  `{1,2,3}∩{2}` to get `{2}`, intersect `{1,2,3}∩{3}` to get `{3}`,
  then union both groups. The use of complete AND groups gives AND
  precedence. Results are the PDF and DOCX in filename order. Operators
  are explicit. Parentheses, NOT, wildcard and phrase operands are outside
  the grammar.
- **Top 1 for `lantern`.** `searchTopK()` accumulates scores sparsely by
  document ID using the same terms and IDF. Its manually implemented
  `BoundedResultHeap` holds at most `k` candidates, with the worst retained
  result at the root. Higher score wins, followed by earlier filename
  on ties. Draining the heap and reversing gives the same ranking prefix.
  Here it returns only `lantern-notice.txt` with 3.0.

## Managed mutations and publication

`DocumentStore` constructors select TXT-only admission. `openMixed()`
selects TXT/PDF/DOCX. The selected extension chooses the decoder or parser,
and both the incoming content and the format-specific HTTP type are checked.
On replacement the **target** filename determines the stored format.
The web client also checks the selected local extension before sending a PUT.

```mermaid
sequenceDiagram
    participant W as Serialized writer
    participant D as Visible disk collection
    participant R as Published EngineState
    W->>R: Capture current generation
    W->>D: Verify exact names and bytes
    W->>W: Extract changed content and build complete candidate
    W->>D: Stage and atomically move changed original
    W->>D: Verify candidate names and bytes
    alt Verified
        W->>R: Publish candidate reference
    else Failure
        W->>D: Checked rollback and verify previous state
        Note over W,R: Previous generation stays published
    end
```

1. Acquire the serialized store mutation path and verify the current
   generation against the visible file set, original lengths and byte
   arrays. The lifetime lock coordinates cooperating stores. The code checks
   path and file identity and refuses unsafe links and entries.
2. Extract the new content for ADD or REPLACE, sort the candidate filenames
   and construct fresh positions and frequency postings. For unchanged
   files reuse their canonical strings after exact-byte verification.
   DELETE omits the selected name. Collection limits apply before publication.
3. Prepare `.iit-store/next` for new bytes. For REPLACE stage the old
   bytes as `previous`. For DELETE atomically move the target to `previous`.
   For ADD and REPLACE move `next` to the target. The move requests
   `ATOMIC_MOVE` and requires filesystem support.
4. Verify the visible set and exact bytes against the candidate. Only then
   does `engine.publish(candidate)` assign the new volatile state.
5. After a move or verification failure, rollback checks which bytes are
   present before removing or restoring the target. It avoids overwriting
   unexpected external content. Successful rollback verifies the previous
   view. If rollback or its verification fails, the store marks
   `recoveryRequired`. The prior generation stays published, and new managed
   operations require repair and successful backend `reload()` or a deliberate
   restart with valid visible originals.

Readers capture one reference per search or document lookup. Existing calls
can finish against the previous generation while a writer works. A search
response and a later preview, reader or download request may see two
different complete generations. Atomic filesystem movement and volatile
reference publication are separate events. A crash or lost HTTP response
can leave an unacknowledged disk change that a later startup will index.
Startup and `reload()` rebuild from visible originals. Private backup/staging
files are kept separate and are never replayed as a journal. Keep the
collection under the exclusive control of the running store.

## HTTP and browser workflow

[SearchServer.start()](../src/SearchServer.java) selects the default TXT
collection, `--phrase-demo`, `--showcase`, `--managed` or `--managed-mixed`
from startup arguments. The working directory supplies the relative `data/`
and `web/` paths. It binds `127.0.0.1:8080` and serves fixed assets. It injects
the actual mode into the HTML. Query strings and browser controls cannot
switch the loaded collection.

| Contract | Outcome |
| --- | --- |
| `GET /health` | Plain-text `OK` |
| `GET /search?q=lantern` | JSON `query` and ordered `results` with `filename` and numeric `score` |
| `GET /search?q=lantern&mode=keyword&k=1` | Same JSON shape using optimized keyword Top-K |
| `GET /search?q=harbor+lantern&mode=phrase` | JSON `query`, `mode` and filename-only matches. Boolean has the same shape. |
| `GET /document/text?name=watch-notes.docx` | UTF-8 canonical plain text from one generation, with `no-store` and `nosniff` |
| `GET /document/download?name=pier-map.pdf` | Attachment with exact indexed bytes, controlled filename and PDF type |
| `GET /document/view?name=lantern-notice.txt` | Original TXT bytes. PDF and DOCX at this route return 415. |
| `GET /admin/documents` | Authorized published inventory in a managed mode |
| `POST /admin/documents?name=pier-map.pdf` | Raw original, 201 and created status |
| `PUT /admin/documents?name=pier-map.pdf` | Raw replacement, 200 and replaced status |
| `DELETE /admin/documents?name=pier-map.pdf` | Empty body, 200 and deleted status |

Names resolve through indexed content or store validation, without arbitrary
path traversal. TXT uses `text/plain; charset=utf-8`, PDF `application/pdf`
and DOCX `application/vnd.openxmlformats-officedocument.wordprocessingml.document`
for original downloads. Canonical text uses UTF-8 plain text for every format.
Writes use raw, identity-encoded bodies with the matching type. `BoundedBody`
and store reads cap actual bytes, even when `Content-Length` is unavailable.
Reading the request stream into a bounded byte array lets the store validate,
extract and verify the full original.

The admin handler requires loopback, the fixed `Host` and the same origin
when `Origin` is supplied. It compares SHA-256 digests of the configured and
presented bearer token. The token stays in the browser page's memory and
is cleared on lock or page departure. Locking the manager does not rotate
the server credential. Public search, previews and downloads are accessible
on loopback. Error responses classify invalid input (400), unauthorized
requests (401/403), missing entries (404), duplicates (409), limits (413),
wrong media types (415) and unavailable parser/storage operations (503).
Unexpected runtime errors produce a controlled 500. Request/response
timeouts and bounded server workers also limit stalled requests.

[app.js](../web/app.js) renders JSON in server order, fetches canonical
text for previews and uses request cancellation and generation checks for
stale UI work. [highlight.js](../web/highlight.js) checks source offsets
against normalized matches and builds literal text nodes and `mark` elements.
Keyword hits are searchable terms, phrase hits are contiguous normalized
sequences, and Boolean highlighting uses the matching groups. This code
does not replace server retrieval or change ranking. The
[reader](../web/reader.js) uses the canonical endpoint, displays a
format-specific label, offers original download and gives TXT a raw link.
[document-ui.js](../web/document-ui.js) centralizes controlled type and mode
labels. [admin.js](../web/admin.js) reads a real selected `File`, confirms
replacement/deletion and checks the response before updating UI. If a
response is lost or the storage outcome is uncertain, the UI blocks further
mutations pending an inventory refresh and a human content check. A
filename alone cannot confirm replacement.

### Five execution traces to explain at the desk

| Action | Trace and expected observation |
| --- | --- |
| Upload a PDF | Select `pier-map.pdf` in Edge → authorized POST with PDF type → size/format validation → PDFBox canonical text → prepare and verify candidate → publish → 201. The result becomes searchable immediately. |
| Search across formats | Keyword `lantern` → `search()` reads one generation and accumulates 3.0/1.0/1.0 → result JSON → browser requests three canonical previews and highlights the matches. |
| Read a DOCX | Open `watch-notes.docx` → `/reader.html` requests canonical text → display **DOCX · Extracted text** and highlight `lantern` when opened from that query. The original attachment is a separate request. |
| Replace a PDF | Select `revised-map.pdf` for `pier-map.pdf` → PUT targets `pier-map.pdf` → stage and verify bytes → publish the new generation → `silverwake` appears and `glasswake` yields no results. |
| Restart | Ctrl+C closes the owned server and store. Start in the same working directory. `openMixed()` reads visible originals, including the revised PDF, and creates fresh postings. `silverwake` is searchable again. |

## Complexity of the actual code

Let `N` be document count, `B` original bytes in a generation, `C` canonical
UTF-16 units and `T` total tokenizer positions. Let `Q` be query length in
characters, `S` the sum of the frequency posting lengths for the query terms
(count repeated Boolean operands each time), `M` positive-score candidates,
`h = min(k, M)`, and `D` maximum filename length. For phrase retrieval let
`L` be phrase length in tokens, `P` the total positional occurrences copied
over the phrase terms, and `P₀` occurrences of the first term.
Hash-map and set operations below use expected constant-time lookup, and
filesystem call latency is additional.

| Operation | Time and space reasoning |
| --- | --- |
| Tokenize and build index | Expected `O(C + T)` for scanning and inserting positions/frequencies, plus byte ownership `O(B)`, sorting up to `O(N log N · D)` and external parser cost. A vocabulary entry and each distinct term/document pair are bounded by `T`. |
| Posting retrieval | `getPostings()` retrieves a read-only map view in expected `O(1)`. Iterating it costs its length. `getPositionalPostings()` copies the term's per-document map and lists, linear in its occurrences. |
| Full keyword ranking | Expected `O(Q + S + N + M²)` upper bound from postings, dense score scan and insertion sort. It uses `O(N + M + Q)` auxiliary space, including scores and query terms. |
| Optimized Top-K | Expected `O(Q + S + (M + h) log(h + 1) · D)`, with `O(Q + M + h)` auxiliary space. The worst-case comparison term includes filename tie checks. The heap limits retained results, while sparse scores can still cover all matching candidates. |
| Phrase | Upper bound `O(Q + P + N·L + L·P₀)`. Each candidate document checks successive offsets, may rescan surviving starts, and merges sorted aligned positions. The result needs `O(N)` in the worst case. Copied postings and working starts use `O(P + L + P₀)` plus query storage. |
| Boolean | Expected `O(Q + S + N)`. Each operand copies IDs, intersections walk the current left group, and unions add completed groups. Intermediate group sizes are bounded by their input postings. A final document scan preserves order. Sets and results use `O(N)` plus query storage. |
| Managed rebuild | Directory validation does pairwise collision checks in `visibleNames()`, up to `O(N²·D)` per scan. Exact-byte checks are linear in originals read. A write does a bounded number of these scans and rebuilds all postings, giving an upper bound `O(N²·D + N log N·D + B + C + T)` with old/new sizes combined, plus extraction for new content. Restart/reload parse every original. |
| Stored and resident space | Visible disk originals use `O(B)` with additional per-write staging/backup. A generation uses `O(B + C + T + N·D)`. During a rebuild both generations, temporary token/byte buffers and parser state can be live. Concurrent readers can retain older generations until their calls finish. |

These expressions describe project-owned work. PDFBox layout and stream
processing, POI's package/XML parsing and JDK/OS I/O have their own costs;
compression ratios, PDF operators and document structure affect those
costs. The project validates bounded inputs and output units without
claiming the parsers are constant-time or have a universally fixed
memory footprint. Browser traffic also grows with per-result canonical
text fetches. A Java Top-K improvement alone does not measure page latency.

## Limits and design alternatives

Ordinary admission is UTF-8 TXT, supported machine-readable PDF and supported
DOCX. Legacy DOC remains an isolated experiment. OCR, Bangla-aware retrieval,
institutional deployment, per-user authorization and comprehensive hostile
document safety are outside the accepted scope. Canonical text preserves
selected content, with layout and ordering differences possible. The DOC
child is not an OS sandbox. Full rebuilds trade write cost for simple, coherent
generations. A persisted or incremental index, a Unicode-aware tokenizer
or a durable transaction protocol would require new design and verification.
Current atomic moves and publication permit consistent per-request reads,
with inter-request generation differences and no crash-atomic guarantee.

## Viva questions and answers

1. **Why is this more than file search?** It computes frequencies and positions once, then retrieves and ranks documents through an index across multiple formats.
2. **Which algorithms did you implement?** ASCII tokenization, inverted and positional postings, raw-TF smoothed-IDF ranking, insertion sort, phrase alignment, Boolean sets, and the bounded binary heap.
3. **Why use PDFBox?** It interprets PDF streams, fonts and positioned characters. Our Java code controls the admitted profile and what becomes searchable.
4. **Why use Apache POI?** Its package and XWPF model expose Word body structure. Our code applies its admission and canonical-text rules and owns the IR algorithms.
5. **How does one query cover three formats?** Each format produces a canonical string and every candidate adds its tokens to the same postings.
6. **Why retain original bytes?** A download must preserve the actual PDF, DOCX or TXT, including information omitted from extracted text.
7. **Why clone a byte array?** The caller could otherwise mutate the published generation's original bytes through a shared array reference.
8. **How is the filename chosen for replacement?** The target already in inventory determines the stored name and admission format. The local replacement may have a different basename.
9. **Why check normalized collisions?** Case and canonical Unicode equivalence can produce ambiguous filesystem names. The admitted exact spelling still controls lookup.
10. **What is term frequency?** The number of occurrences of a searchable term in one document. The scorer uses the raw count.
11. **Why smooth IDF?** Adding one to corpus size and document frequency keeps the ratio well-defined. Adding one after the logarithm gives a term in every document weight 1.
12. **How are score ties resolved?** The full ranking preserves the original filename order. Top-K explicitly compares filenames for equal scores.
13. **Why keep stop-word positions?** Positions must reflect contiguous normalized text. Removing `the` from the phrase index changes what counts as adjacent.
14. **Can separate adjacent pairs create a false phrase match?** The engine keeps the same surviving starting position across offsets, so the entire sequence must line up.
15. **How is AND precedence implemented?** Each group is intersected before it is added to the OR union.
16. **Why does the browser use groups?** The interface builds the same explicit AND/OR expression the backend validates. It requires no nested grammar.
17. **Why use a bounded heap?** After sparse scoring, the weakest retained result is cheap to inspect or replace. The engine avoids sorting all matches for a small `k`.
18. **Does Top-K avoid scoring all candidates?** It still visits the relevant postings. Its optimization affects score storage, result retention and sorting.
19. **How does an upload become searchable immediately?** The store prepares and verifies a candidate, then publishes its reference before the HTTP success response.
20. **Why rebuild the complete index?** It recomputes IDs, postings and corpus statistics together. This simplifies atomic publication and rollback at the project scale.
21. **What if replacement fails?** Before the move nothing has been published. A failed move or verification triggers checked rollback. Rollback failure requires recovery and retains the prior published index.
22. **What if a success response is lost?** Disk and runtime state may already contain the change. Inspect inventory and affected content before any retry.
23. **Is restart persistence a stored index?** The disk originals persist. Startup reparses and rebuilds the index.
24. **Can two HTTP requests observe different versions?** Yes. Each operation captures a complete generation independently.
25. **Are disk state and index publication crash-atomic?** They occur separately. An interrupted write can leave visible bytes that will be indexed on restart.
26. **How are uploads bounded?** The server checks content metadata and actual stream length, then the extractor and collection enforce their own limits.
27. **What if an uploaded PDF is scanned?** It needs an existing meaningful text layer to be admitted. The project does not perform OCR.
28. **Why is legacy DOC disabled?** The CFB/HWPF profile is restricted and broader compatibility and security work remain outside ordinary admission.
29. **Does the DOC child fully sandbox parsing?** It supervises a separate JVM with resource controls under the user's account. It has no OS sandbox.
30. **Can the project search Bangla documents?** Supported inputs may retain Bangla in the canonical text or original. The ASCII token rules do not provide Bangla-word retrieval.
31. **What protects the Document Manager?** Loopback, exact host/origin checks, bearer authentication and a token held in memory by the page. Public reads have different access rules.
32. **Why control MIME on the server?** It provides predictable text and attachment behavior and checks that writes match the target format.
33. **Why verify highlights against the source?** To point to actual displayed characters even when matching uses normalized tokens. Highlights never affect ranking.
34. **What does acceptance prove?** The fresh offline suite covers controlled application cases. Historical headless Edge and DOC tests add separate evidence. The student checked the actual headed workflow, including restart.
35. **Is it suitable for institutional deployment?** Its accepted scope is a localhost academic prototype. Real deployment would require authorization, access controls, infrastructure, operational testing and stronger handling of untrusted inputs.
