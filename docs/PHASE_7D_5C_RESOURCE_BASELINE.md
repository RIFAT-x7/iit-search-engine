# Phase 7D.5C Execution A

Baseline production revision `201883d18b629f36b386502365281c3a0c764059`. This checkpoint covers the resource audit, synthetic corpus and profiling. The [integrated acceptance record](PHASE_7D_BIJOY_MANUAL_ACCEPTANCE.md) remains the source for the earlier student evidence.

## Current resource envelope

| Resource | Enforcement |
|---|---|
| Upload | `web/admin.js: validFile` checks 1 MiB. `AdminDocumentHandler.checkContentLength` checks the store limit, `BoundedBody` checks bytes read, and `BijoyAdminSession.discover` retains at most the lesser of 1 MiB and the configured store limit. `DocumentStore.inputLimit` applies both configured and format-specific limits to managed ingestion. DOC and DOCX both cap input at 1 MiB. |
| Request format | Upload is the raw DOC/DOCX body with its format MIME type and identity content encoding. There is no multipart parser or multipart spool. Review form reads at most 16,385 bytes and rejects more than 16,384. It splits ASCII fields, allows one 64-hex session field and an optional canonical flag on preview, and accepts at most 256 decimal IDs of up to three digits. `BijoyAdminSession.validate` requires ascending, unique, eligible IDs. |
| Transport | `SearchServer.start` sets 15 s request and 30 s response time limits and zero body drain. `Listener.open` uses four HTTP workers and a queue of 64 per listener. Browser operation timeout is 45 s, with abort and generation checks in `web/admin.js`. |
| DOCX archive and XML | `DocxTextExtractor.archiveMembers/inflate` check 128 entries, 2 MiB expanded per member and 8 MiB total, including ignored members. Guarded XML checks 200,000 aggregate events, depth 64, 64 attributes plus namespace declarations combined, and qualified names up to 256. `GuardedSource` also uses POI's ZIP threshold stream. These checks apply to ordinary and converted extraction. |
| Extracted text | `DocxTextExtractor.CanonicalText` checks 200,000 UTF-16 units, including separators. `extractPackage` checks 50,000 token positions, including stop words, after tokenization. `LegacyDocAdapter` checks 50,000 tokens and DOC text is capped at 200,000 units by `Frame` and worker admission. These checks apply to ordinary and converted Word ingestion. |
| Review candidates | `DocxBijoySelection.discover` caps at 256. `BijoyRequest` caps DOC ranges at 256. Session retains whole eligible strings within the upstream extraction limits. No independent character cap per full group was found. Discovery sends excerpts of up to 128 code points with a truncation flag and caps its UTF-8 JSON at 262,144 bytes. `AdminDocumentHandler.checkedPreviewBytes` caps both full canonical and per-group preview JSON at 4 MiB after serialization. |
| DOC worker | `Frame` caps input at 1 MiB, text payload at 600,000 bytes, discovery at 4,096 bytes, and stderr at 16,384 bytes. `BijoyRequest` also bounds range serialization. `DocWorkerSupervisor` uses at most two active jobs, a 15 s cooperative deadline, 3 s cleanup budget, and a pinned child JVM with 16 MiB initial and 256 MiB maximum heap. |
| Pending review | `BijoyAdminSession` serializes reservation, discovery, preview and commit through one slot. Reservation and published session each have a five-minute lifetime starting at their respective creation. Cancellation or expiry invalidates publication and reuse. Work already running can retain the slot until it unwinds. Commit consumes the session and the store checks replacement generation. |
| Store and index | Mixed collection caps in `DocumentStore.Preparation`: 100 documents, 32 MiB original bytes, 2 million extracted units and 500,000 token positions. `ManagedBijoyMetadata` caps the persisted representation at 256 KiB and 100 documents, with per-selection limits checked on decode. These aggregate constraints also affect ordinary managed Word ingestion. |

## Resource flow and risks

The browser sends the File directly after reserving the review slot. Discovery reads an owned byte array and binds the candidates to the bytes and converter version. DOCX validation scans ZIP structure, inflates members into bounded arrays for package validation, and then lets POI read the guarded archive again. DOC discovery starts a restricted worker for candidate ranges and a second for ordinary extraction of the range text. The supervisor stages an owned snapshot, checks the worker protocol, supervises output and child exit, then removes the job directory. Cleanup failure can poison worker availability while owned residue is retained for reconciliation.

Simple requests canonical text with all eligible groups by default. Advanced renders eight group cards at a time while retaining all candidate excerpts and the selected IDs in browser memory. It previews selected groups on the page. Canonical preview is a full JSON body decoded into text and rendered via `textContent`. Reversible review restores the selection or switches to ordinary extraction and invalidates prior preview identity. Session, selection revision and request generation guard against stale responses. Preview does not publish the document.

A selected DOCX canonical preview runs two package extractions (rediscovery to validate binding and converted extraction). Per-group preview adds a third pass for reconstruction and equivalence. Commit re-extracts, validates disk contents against the visible generation, stages writes and builds a candidate index before publication. Existing canonical text avoids re-extracting unchanged documents, but each commit rebuilds indexing data for the whole collection. Sequence cost can therefore grow quadratically when building a collection one document at a time. The archive arrays, byte-array clones, full token lists, JSON string and UTF-8 array, browser JSON and full rendered text, and simultaneous index generations are allocation multipliers. No unbounded accepted workload or within-operation quadratic hotspot was demonstrated by this baseline. The post-serialization response cap cannot prevent the allocation it measures.

`DocumentStore` reconciles journal state, preserves the prior generation on failed preparation and keeps bounded transaction residue (`next`, `previous`) for later cleanup. The reader serves canonical text from the published index and the download route copies original bytes. Session cancellation clears session references, while the worker and store have separate cleanup paths.

## Reproduce locally

From the repository root with Google Drive exited and port 8080 free, use the existing runtime classpath file and Temurin JDK:

```powershell
powershell.exe -NoProfile -File tests/run-bijoy-capacity-baseline.ps1
```

For the optional valid ordinary DOC control, supply `-DocControl out/phase-6c2b/fixtures/ordinary-word.doc -WorkerInstall out/phase-7c-real-acceptance/phase-7c-18c/worker/doc-worker`. Both are locally retained research inputs. The runner supplies verified worker pins from the existing bundle metadata. Generated DOCX files and raw logs go in a fresh ignored `out/phase-7d-5c/run-*/` directory. There is no reliable large synthetic legacy DOC generator in scope. The control uses existing ordinary DOC, so it cannot characterize large or converted DOC.

The harness reuses the existing DOCX test ZIP and WordprocessingML builders. It checks generated candidate counts through the production extractor's normal font-selection callback, with conversion disabled for that observation. For over-cap inputs this is an independent extraction observation. Review still rejects those documents through its production admission path. The harness checks canonical preview against the published reader text, verifies original-byte equality, and removes each admitted document after its work. No private institutional inputs are needed.

## Baseline measurements

Windows NT 10.0.26300, AMD Ryzen 7 5700G, 16 logical CPUs, Temurin 25.0.5.1+2, parent JVM configured with 32 MiB initial and 512 MiB maximum heap. Each workload ran once as warm-up (rep 0), then three measured repetitions in one JVM per profile. Times below are the median end-to-end HTTP response times measured with `System.nanoTime` on localhost, with the server in the same JVM. Discovery excludes the reservation round trip. Commit includes extraction, persistence and index publication for a one-document collection. The separate DOCX verification extraction runs between discovery and preview outside the timed intervals. Results are ordered and share a warmed JVM, filesystem cache and GC state. They do not represent throughput, browser render latency, cold startup, populated collections or worst-case parsing.

| Workload | Input bytes | Extracted units, original → canonical | Candidates observed / admitted | Discovery ms / bytes | Preview ms / bytes | Commit ms | Result |
|---|---:|---:|---:|---:|---:|---:|---|
| Pure, 19 | 934 | 246 → 246 | 19 / 19 | 8.24 / 1,066 | 15.07 / 722 | 191.97 | Accepted |
| Mixed, 128 | 1,427 | 4,914 → 4,914 | 128 / 128 | 11.84 / 6,544 | 21.07 / 8,960 | 199.70 | Accepted |
| Mixed, 255 | 1,833 | 9,867 → 9,867 | 255 / 255 | 11.67 / 13,021 | 22.21 / 17,850 | 169.53 | Accepted |
| Mixed, 256 | 1,836 | 9,906 → 9,906 | 256 / 256 | 9.59 / 13,072 | 15.76 / 17,920 | 157.98 | Accepted |
| Mixed, 257 | 1,839 | 9,945 | 257 / — | 9.73 / 79 | — | — | 422 at discovery |
| Mixed, 512 | 2,633 | 19,890 | 512 / — | 9.72 / 79 | — | — | 422 at discovery |
| Mixed, 1,024 | 4,275 | 39,883 | 1,024 / — | 14.21 / 79 | — | — | 422 at discovery |
| Mixed, 4,096 | 13,792 | 162,763 | 4,096 / — | 59.56 / 79 | — | — | 422 at discovery |
| Long paragraph, exact text cap | 123,013 | 200,000 → 200,000 | 0 / 0 | 14.19 / 127 | 12.99 / 200,080 | 119.34 | Accepted |
| Long paragraph, cap + 1 | 123,013 | — | — | 8.31 / 56 | — | — | 413 extraction text limit |
| Exact upload cap | 1,048,576 | 16 → 16 | 0 / 0 | 8.11 / 127 | 3.73 / 94 | 100.20 | Accepted |
| Upload cap + 1 | 1,048,577 | — | — | 1.24 / 53 | — | — | 413 at Content-Length check |
| Exact expanded member cap | 41,819 | 16 → 16 | 0 / 0 | 4.90 / 127 | 5.70 / 94 | 105.24 | Accepted |
| Expanded member cap + 1 | 41,819 | — | — | 2.18 / 56 | — | — | 413 archive limit |
| Highly compressible paragraph | 1,148 | — | — | 3.01 / 38 | — | — | 503, extractor reported DOCX_PARSER_FAILURE |
| Existing ordinary DOC | 29,184 | — → 80 | — / 0 | 761.87 / 126 | 368.54 / 196 | 475.90 | Accepted |

The candidate cap is reported as `DOCX_CONVERSION_FAILURE` and maps to a generic conversion error even though it occurs during discovery. The compressible paragraph failed at the parser path under current guards. The reported reason does not identify the underlying parser exception. File bytes alone poorly predict work. The 4,096-candidate document was under 14 KiB, whereas the almost 1 MiB upload control carried only 16 extracted units. DOC worker calls dominate the ordinary DOC control. Commit dominated successful DOCX request latencies, and group count alone did not predict commit latency.

The DOCX run observed G1 pool peaks of 85 MiB Eden, 140.27 MiB old generation and 12 MiB survivor. The DOC parent run observed 16 MiB Eden, 13.06 MiB old generation and 3 MiB survivor. These individual peaks are not simultaneous and include the HTTP client, fixture generation, independent extraction and verification. Worker heap usage, process RSS and per-workload peaks were not measured. Both JVM temporary directories and the worker staging directory were empty at shutdown, and the launcher checked port release. The managed store retained its lock/settings files and the expected bounded `previous` transaction file after deletion.

The final run compiled once and executed 60 DOCX trials and four DOC trials, including warm-ups, with native exit 0 for javac and both JVMs. Every admitted trial checked preview isolation, reader equivalence, byte equality and deletion. Every rejected trial checked status and absence of publication. The first setup attempt exposed the missing disposable `data` parent. An exploratory run then exposed the actual 422 candidate overflow and 503 compressible text paths, prompting distinct long-text and compressibility fixtures. Final logs are under ignored `out/phase-7d-5c/run-80330665f44847d397901e8edd58bb90/`. The Log4j API emitted a missing-provider warning during DOCX startup without changing the native result.

## Execution B recommendation

Use a single complete canonical response. Keep 4 MiB per preview, a 256 KiB discovery budget, one session, five minutes, current transport and browser timeouts, the 50,000 token limit, and all DOC worker limits. Avoid a longer idle lifetime unless manual timing evidence shows five minutes impedes review. Keep the current 1 MiB upload, ZIP expansion/XML limits and 200,000 extracted units for the first backend change. Relaxing all limits together would obscure the dominant costs and remove bounds the baseline actually exercised.

Stage a DOCX-only ceiling of 512 candidates only after focused verification. Retain ordered repeated IDs and the 16 KiB form cap, which comfortably fits 512 three-digit IDs plus session and view. Reduce discovery excerpts to 64 code points for that profile to keep worst-case escaped metadata below 256 KiB, retaining full groups internally and eight cards per page. Check the serialized byte budget and release a reservation if discovery cannot publish its response. Align HTTP and session validation, selection binding and persisted metadata validation together. Add explicit resource error classification for the candidate cap. Verify aggregate metadata size at 100 documents and use compact persisted IDs only if necessary to fit the existing budget.

The 10 MiB upload proposal would touch transport, storage, per-format admission and memory copies. Current measurements do not justify it. Likewise, 4,096 repeated IDs require about 44 KiB and four digits, and 4,096 excerpts would need shorter bounded metadata or paging plus a different persisted representation. DOC would also require a worker protocol and deployment change. One million units can require approximately 6 MB of escaped JSON plus overhead, which cannot be guaranteed to fit a 4 MiB complete response. An eventual 400,000-unit DOCX target could fit within the response cap for canonical text alone, but needs allocation, token-count, ZIP, commit and mixed-collection evidence first. Group preview must independently satisfy its byte cap because it contains both original and converted text.

Profile extraction allocation and redundant passes before changing execution semantics. A DOCX-only internal parse result can carry immutable bounded candidate metadata and text pieces, if a measured improvement warrants it. Keep binding to the exact bytes, encoding and converter version, validate ordered selection and replacement generation, and preserve commit equivalence by using the same canonical extraction semantics. Start with eliminating independently redundant copies or traversals only where ownership, parser validation and fail-closed behavior remain provable. Defer shared preview caches, continuation and browser layout changes. If later pagination becomes necessary, bind each page token to session, selection, response version and expiry, and split only on valid Unicode boundaries.

Execution B acceptance should cover 255/256/257 and 511/512/513, exact form and discovery ceilings, Unicode supplementary characters, worst-case escaping, 49,999/50,000/50,001 tokens, unchanged upload and ZIP failures, cancellation and expiry under load, and stale or consumed selections. Verify preview-to-index text equality, restart compatibility of old and new metadata, original byte equality and no publication on rejection. Measure near-cap CPU and heap with empty and representative populated collections, exercise bounded parallel reads and assert resource cleanup. Include the existing restricted DOC control and verify unchanged DOC limits. Preserve mapping provenance and distribution restrictions.

## Execution B implementation

DOCX discovery accepts up to 512 eligible groups, numbered 0 through 511. The HTTP parser bounds the shared form at 512 entries and three decimal digits per ID. Session validation then enforces format-specific counts, ascending order, uniqueness and the actual discovered ID range. An all-selected canonical form occupies 5,097 ASCII bytes. Discovery above 512 returns HTTP 413 with a candidate-specific error. Other extraction bounds can reject input earlier. Legacy DOC still accepts at most 256 ranges through the existing worker protocol and session validator.

Discovery exposes at most 64 code points per excerpt, including supplementary characters as whole code points. Full candidate strings remain available to the authoritative conversion. The handler encodes discovery once, enforces 256 KiB against the actual UTF-8 body and releases the associated reservation or session if the response fails. Canonical preview remains complete with a 4 MiB JSON cap and uses the existing conversion and extraction path. The administration and request identity rules remain in effect.

The existing metadata format stores counts and DOCX IDs as unsigned shorts. Its reader already uses the DOCX-specific bound, while the DOC range reader uses the worker bound. Existing metadata opens under the expanded reader and newly saved selections survive reload, restart and managed replacement. Older binaries with a 256-group cap cannot read selections containing higher IDs. The 256 KiB metadata budget remains in place. The current browser already uses ordered IDs, a global selection set and eight cards per page. Its production assets required no changes.

The 1 MiB upload, 200,000 UTF-16 units, 50,000 token positions, 128 ZIP entries, 2 MiB per expanded member, 8 MiB expanded total, 16 KiB form, existing XML limits, one pending review, five-minute lifetime and 45-second browser timeout remain in force. Legacy worker input, payload, staging, heap and deadline limits are unchanged from the audit above.

## Execution B measurements

Same machine, JDK and method as Execution A. These are medians of three trials after one warm-up per workload. The populated case starts with 12 ordinary synthetic mixed DOCX documents (about 59,000 extracted units total) and runs last in the same JVM. Its timings are descriptive because workload order, JIT, GC and filesystem cache were not controlled between fresh and populated cases.

| Workload | Input bytes | Extracted units | Observed / admitted groups | Discovery ms / bytes | Canonical ms / bytes | Commit ms |
|---|---:|---:|---:|---:|---:|---:|
| 256 | 1,836 | 9,906 | 256 / 256 | 8.02 / 13,072 | 13.88 / 17,920 | 160.15 |
| 257 | 1,839 | 9,945 | 257 / 257 | 10.91 / 13,123 | 18.97 / 17,990 | 190.18 |
| 511 | 2,629 | 19,851 | 511 / 511 | 12.20 / 26,077 | 25.39 / 35,770 | 183.99 |
| 512 | 2,633 | 19,890 | 512 / 512 | 14.95 / 26,128 | 30.08 / 35,840 | 232.25 |
| 512, with 12 existing documents | 2,633 | 19,890 | 512 / 512 | 11.64 / 26,128 | 20.89 / 35,840 | 166.07 |
| 513, rejected | 2,636 | 19,929 | 513 / — | 14.48 / 56 | — | — |
| 1,024, rejected | 4,275 | 39,883 | 1,024 / — | 14.88 / 56 | — | — |
| 4,096, rejected | 13,792 | 162,763 | 4,096 / — | 56.13 / 56 | — | — |
| Ordinary DOC control | 29,184 | 80 canonical | — / 0 | 690.58 / 126 | 334.80 / 196 | 414.75 |

The 256-group baseline measured 9.59 ms discovery, 15.76 ms preview and 157.98 ms commit. Its response sizes match the new run because its excerpts fit both clipping limits. Execution A rejected the 257- and 512-group workloads. Execution B admitted 255, 256, 257, 511 and 512 and rejected 513, 1,024 and 4,096 with HTTP 413. It also retained the exact upload, text and expanded-member boundary outcomes. The highly compressible paragraph still returns HTTP 503 with `DOCX_PARSER_FAILURE`. Its underlying cause remains open.

The benchmark ran 72 DOCX trials including the populated case and four DOC control trials. Successful requests verified the reader equals the canonical preview, original bytes match, and deletion removes the original. Both JVM temp directories and the DOC worker stage were empty after shutdown, and port 8080 was released. The parent JVM's DOCX run recorded individual G1 peaks of 68 MiB Eden, 106 MiB old generation and 10 MiB survivor. Those are separate pool peaks for the whole harness process, which includes client and fixture verification. Browser latency, worker heap and peak process RSS were not measured.

Fresh compilation, 96 DOCX extraction checks, 20 Bijoy session checks, six managed DOCX test groups, 17 existing Bijoy HTTP checks plus expanded selection and discovery serialization checks, 54 administrative HTTP checks and 26 LAN HTTP checks passed. The expanded metadata journal occupied 192,060 bytes with 100 full DOCX selections and a pending replacement. The synthetic worst-case serialized discovery shape was 216,080 bytes; the serializer rejected a synthetic oversized response. The DOC protocol round-tripped 256 ranges and rejected 257. Browser models passed 59 admin and 110 search checks, and JavaScript syntax checks passed. Final native exit codes for these runs were zero. The initial Bijoy HTTP extension exposed a test-owned review left open by the preceding existing check. The test now cancels that review before continuing. The administrative HTTP class was rerun in an owned disposable workspace after its fixture guard rejected the initial direct launch.

## Student acceptance

Keep Google Drive exited and use a free port 8080. The retained disposable launcher compiles current Java, copies current web assets, verifies worker pins and starts a private collection:

```powershell
powershell.exe -NoProfile -File out/phase-7d-5b2-browser.ps1
```

The launcher's `-PrepareOnly` run exited zero. The generated classes were present and every copied top-level web file matched its working-tree source by SHA-256.

Open `http://127.0.0.1:8080/admin.html` and unlock with the copied temporary token. Fixtures are under `out/phase-7d-5c/run-8ba0fcdaa20841c58e158822d5a78e9c/docx/fixtures/`. Use `groups-512.docx` to check automatic selection, complete Simple preview, 64 Advanced pages, global bulk selection and validation of the last group. Select a partial set that includes group 512 (display label for ID 511), switch to ordinary review and back, verify the selection and fresh preview, then save explicitly. Verify reader text and compare original-download SHA-256 with the fixture. Use `groups-513.docx` to check the capacity error and then retry with `groups-257.docx` to check availability after rejection. Cancel an active review and check the inventory. Stop with Ctrl+C and verify port release.

The automated evidence and fixtures remain under ignored output. Later student acceptance and the full offline regression are recorded below. Large converted DOC workloads and mapping distribution clearance remain pending.


## Phase 7D.5C student acceptance and 7D.6 gate

The student reports 20 consolidated Phase 7D.5C checks passed, including review and ingestion of a 512-group DOCX, 64 Advanced pages, cross-page and bulk selection, reversible conversion, canonical preview, search and reader, rejection of 513 groups without collection mutation, and graceful shutdown and port release. The browser showed a generic discovery failure for the rejected document. HTTP 413 is established by automated evidence, not independently by the screenshot. The student confirmed that the original groups-512.docx download SHA-256 matched after correcting the verification path. Earlier hash commands failed due to the working directory and protected test-directory traversal; they did not establish a content mismatch.

Phase 7D.5B contributed 78 student-reported passes and Phase 7D.5C contributed 20, for 98 total. The two earlier in-flight cancellation scenarios remain unexercised manually. Seven genuine Word documents and seven matching original SHA-256 comparisons were reported in Phase 7D.5B. These student reports remain distinct from automated checks.

Phase 7D.6 scoped local engineering closure is complete following the offline regression recorded below. Institutional deployment readiness remains pending.


## Phase 7D.6 offline regression and local closure

The established command `powershell.exe -NoProfile -File tests/RunFullRegression.ps1 -Offline` completed with native exit 0 in 77.09 seconds using a process-local PATH with one Node executable and LAN test address 192.168.0.107. Its 32 suite summaries total 1,042 passes, plus 14 tokenizer parity passes, for 1,056 reported passes, zero failures and three skips. The skips were Windows symlink creation checks lacking the required privilege. LAN HTTP ran and passed 26 checks. The runner reported managed processes exited and port 8080 free; the regression temporary directory was empty after the run. Google Drive was absent from the checked process list. Results are automated evidence and remain separate from the 98 student-reported checks.

An earlier run stopped after fresh compilation and Java suites because `RunHttpIntegrationTests.ps1` expected an obsolete startup usage string that omitted `--managed-bijoy-doc`. The server exited 1 and printed the correct current usage. The test now checks both the current usage and LAN usage. The complete runner was then rerun successfully. The established runner does not include every separate Bijoy-specific focused suite; the Phase 7D.5C focused results above remain distinct. Logs are retained under ignored `out/phase-7d-6-regression-resumed.log` and `out/phase-7d-6-regression-corrected.log`.

This is scoped local engineering closure. Institutional deployment requires the provisional Phase 9B capacity, reliability and usability work in `PLANNED_FEATURES.md`, including mapping provenance and distribution clearance. Phase 7E query support, 7F Bangla PDF work, OCR and physical LAN acceptance remain future work.
