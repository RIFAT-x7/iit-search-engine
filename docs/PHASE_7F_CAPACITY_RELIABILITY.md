# Phase 7F document capacity and extraction reliability

The default managed mixed, restricted DOC and LAN administration profiles accept DOCX originals up to 5 MiB inclusive. TXT, PDF and restricted DOC retain their 1 MiB limit. The server declares its effective per-format limits in the local administration page and checks both declared and streamed sizes. The same store policy bounds review discovery, mutation and stored-file loading.

| Stage | Before | After |
| --- | --- | --- |
| Original bytes per file | TXT, PDF, DOCX, DOC 1 MiB | DOCX 5 MiB. TXT, PDF, DOC 1 MiB |
| DOCX expansion | 128 entries, 2 MiB/member, 8 MiB total | Same numeric bounds, CRC and size verification before handing bytes to POI |
| DOCX XML | Depth 64, attributes 64, qualified name 256 units, 200,000 events | Same |
| PDF / DOCX / DOC canonical extraction | 200,000 UTF-16 units, 50,000 token positions, PDF up to 50 pages | Same |
| Bijoy review | DOCX 512 groups, DOC 256 ranges, 256 KiB discovery JSON, 4 MiB preview, 16 KiB submitted selection form | Same |
| Sessions and transport | One pending review, five-minute expiry, request 15 s, response 30 s, browser action 45 s, four HTTP workers per listener | Same |
| DOC worker | 1 MiB staged input, 600,000 output bytes, 4,096 discovery bytes, 16,384 diagnostics bytes, two jobs, 15 s deadline and 3 s cleanup budget. JVM 16 MiB initial and 256 MiB max heap | Same |
| Mixed collection and persistence | 100 docs, 32 MiB originals, 2 million canonical units, 500,000 positions, 256 KiB Bijoy metadata | Same |
| Browser queue | 25 files, one active request | Same |

## Resource audit and design

The file picker holds browser File references and sends one original at a time. Java bounds the body and keeps a bounded byte array for validation, canonical extraction, staging and digest/metadata work. Publication still builds a replacement index generation. Existing immutable originals now share their internal byte array across generations. Previously, the store requested a defensive copy and the new indexed document cloned it again. This removes two whole-original allocations per unchanged file during rebuild. The store also verifies unchanged on-disk files through one reusable 8 KiB buffer, with byte-for-byte comparison and an EOF check. These savings follow from the removed allocations. They are not before/after heap measurements. Defensive copies remain when exposing originals and where ownership requires them. Reading, staging and indexing large collections still cost time and memory.

The closure build reproduced rejection of a highly compressible DOCX that passed archive and XML preflight. POI reopened the raw archive stream through its compression-ratio guard. The extractor now serves the exact bytes already inflated, counted, CRC-checked and XML-validated in preflight. POI performs no second archive inflation through that source. The ZIP envelope check, Commons Compress entry reconciliation, actual expansion ceilings, XML limits, relationship checks and active-content restrictions still apply. This changes no global Apache POI settings. Existing malformed archive, expansion and unsafe XML rejection tests still pass.

The UI distinguishes upload size, extracted-text bounds, candidate caps, parser errors and DOC worker timeout where the server can identify them. An unconfirmed mutation still requires reconciliation. Working-set peaks and performance under simultaneous workloads remain unmeasured. The 5 MiB DOCX ceiling is supported by bounded local tests within the existing 8 MiB expanded package budget. Uploading 10 or 20 MiB would need changes to the archive and collection budgets. The larger PDF and TXT trials exercised admission and do not establish parsing or indexing capacity.

Legacy DOC still uses explicit direct font properties, validated against the font table. Inherited styles can conflict with direct properties or carry unsupported layout/revision effects. There is no verified basis here for extending the current interpretation. Candidate bounds remain tied to excerpt, selection, wire and persisted metadata budgets. The retained conversion profile exercises a genuine file but cannot establish higher limits. The candidate-count HTTP boundary for a genuine DOC with more than 256 eligible groups stays open. The enlarged binary DOC test exercises the byte limit by extending its CFB Data stream and checking that WordDocument and the table stream survive unchanged. This is distinct from a large native legacy document and from exceeding the group ceiling.

## Disposable browser acceptance

From the repository root run:

    powershell.exe -NoProfile -File tests/StartIngestionQueueAcceptance.ps1 -CapacityFixtures

Unlock the printed localhost administration page using the temporary clipboard token. The launcher prints the disposable directory and writes fixtures under fixtures/capacity. No real collection is needed.

1. Check that the picker advertises 5 MiB for DOCX and 1 MiB for the other formats. Select capacity.docx and over-limit.docx together, optionally enabling Word review. Confirm one upload and one size rejection. Search for harborquill and compare the source and downloaded file with Get-FileHash.
2. Inspect compressible.docx. Confirm that its searchable preview opens and contains the expected text, then explicitly save or cancel. Use the retained queue fixtures to check mixed outcomes and cancellation.
3. Replace capacity.docx with replacement.docx and search for lanternwake. Verify the old term is absent. Stop the owned foreground process with Ctrl+C and confirm port 8080 is free.

Mapping provenance and distribution clearance, OCR, physical multi-device LAN acceptance and institutional deployment remain open.

## Measurements and automated checks

The host reported 16 logical CPUs, about 6.6 GiB of available physical memory and 204 GiB free on the workspace volume at preflight. The focused runs used Temurin 25.0.5.1+2, a 32 MiB initial and 512 MiB maximum parent heap, fresh disposable stores, and localhost HTTP. One observation per workload is shown. Times include the named HTTP operations after fixture generation. The DOCX fixture has bounded PNG parts and short text; it is not a proxy for 5 MiB of complex text runs.

| Workload | Original bytes | Canonical UTF-16 units | Observed result and elapsed |
| --- | ---: | ---: | --- |
| DOCX review discovery, preview and commit | 5,242,880 | 17 | Accepted in 632.58 ms. Download SHA-256 and immediate retrieval matched |
| DOCX replacement | 5,242,880 | 11 | Accepted in 250.81 ms. Download and restart preserved the new bytes and text |
| DOCX one-byte-over streamed replacement | 5,242,881 | -- | HTTP 413. Earlier bytes and retrieval preserved |
| TXT / PDF at 5 MiB | 5,242,880 each | -- | HTTP 413 in 3.50 / 4.69 ms |
| TXT / PDF / DOCX at 10 MiB | 10,485,760 each | -- | HTTP 413 in 6.17 / 8.27 / 10.93 ms |
| TXT / PDF / DOCX at 20 MiB | 20,971,520 each | -- | HTTP 413 in 9.14 / 8.10 / 9.44 ms |
| Enlarged binary DOC | 1,083,904 | -- | HTTP 413 in 118.33 ms |
| Retained genuine Bijoy DOC, ordinary ingestion and reader | 31,232 | 1,377 | HTTP success in 549.25 ms. Download SHA-256 matched |
| Retained genuine Bijoy DOC, selected conversion | 31,232 | 1,570 | 19 ranges, 448.67 ms including worker startup and staging. Worker exit 0 |

In the mixed HTTP harness, G1 reported peak used bytes of 96,468,992 in Eden, 313,779,456 in old generation and 13,255,312 in survivor space, including test fixture construction, client buffering and rejections. The separate DOC harness reported 16,777,216, 14,395,752 and 3,145,728 bytes respectively. Peaks are separate pool maxima and cannot be summed into a simultaneous peak or extrapolated to production load. A test-only entry point sampled the real worker after conversion. It measured 3,853,424 heap bytes used, 18,874,368 committed and a 268,435,456-byte maximum. This is an end-of-conversion observation, not peak heap or RSS. No heap or deadline increases were needed. Two earlier diagnostic invocations exercised the DOC requests but exited 1 because JVM logging did not provide the expected heap line. The instrumented run succeeded.

| Focused suite | Passed | Failed | Skipped | Seconds | Native exit |
| --- | ---: | ---: | ---: | ---: | ---: |
| Parent checkpoint DOCX extractor, before the change | 96 | 0 | 0 | 10.35 | 0 |
| Updated DOCX extractor | 96 | 0 | 0 | 10.30 | 0 |
| Mixed managed documents | 16 | 0 | 1 Windows symlink privilege | 12.25 | 0 |
| Capacity HTTP, mixed mode | 25 | 0 | 0 | 10.41 | 0 |
| Capacity HTTP and worker observation, restricted DOC | 12 | 0 | 0 | 10.29 | 0 |
| Bijoy administration HTTP | 22 checks plus 2 compound groups | 0 | 0 | 10.56 | 0 |
| Bijoy review session | 20 | 0 | 0 | 12.43 | 0 |
| Admin browser model | 72 | 0 | 0 | 0.34 | 0 |

The independent DOC adapter suite passed 36 checks with zero failures and one explicitly skipped Unicode classpath/private-temp probe, in 26.25 seconds. Both the Java suite and its runner exited 0. It exercised worker deadlines, cancellation, cleanup and eight retained fixtures twice. A separate byte-capacity probe padded the genuine DOC Data stream to 1,015,296 original bytes. The same 19 ranges yielded 1,570 units in 572.10 ms with 5,858,344 worker heap bytes used at the end of conversion, 18,874,368 committed and native worker exit 0. The probe exited 0 in 9.54 seconds with an empty staging directory. The larger file did not contain more text or more candidate groups.

Fresh focused compilation passed with exit 0 in 11.47 seconds on the final focused run. JavaScript syntax checks and Git whitespace checks passed. Browser-model results do not constitute student browser acceptance.

The completed full offline regression exited 0 in 75.08 seconds with 1,069 passes, zero failures and three Windows symlink privilege skips. This includes all 26 LAN HTTP checks. The earlier invocation stopped with native exit 1 in 72.11 seconds after two exact-HTML assertions expected only the mode substitution. The final run also requires the correct per-format upload limit metadata and retains the byte-for-byte asset check. Its log is in out/phase-7f-regression-886ef5d2df1d4304ba2fa2b6f901129d.log.

The capacity acceptance launcher smoke passed 3 checks in 37.97 seconds, native exit 0. It built the worker and current app, prepared the four capacity fixtures, started the disposable restricted-mode server, checked the page and asset, then closed the listener. Prepared files are under out/phase-7d6-acceptance-060a9306d2c842b39fb3ba0a077914b1/fixtures/capacity.

## Student-operated acceptance and local closure

The student reports successful upload of the exact 5,242,880-byte DOCX, rejection of the 5,242,881-byte file with the format-specific message, and a batch summary of one upload and one failure. The highly compressible DOCX was reviewed, extracted and saved. The downloaded capacity.docx SHA-256 matched its original. Replacement succeeded and the new term lanternwake was immediately searchable with correct snippet highlighting. The student reports stopping the acceptance server. These observations are student-reported browser acceptance, separate from the automated results above.

Phase 7F is closed for local acceptance. Institutional deployment remains pending. The student found the upload-limit paragraph excessively verbose. A dedicated final UI/UX polishing milestone after core development will review a more compact presentation.
