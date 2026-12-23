# Phase 7G operational capacity and representative documents

This work starts from Phase 7F closure 307af6b3e5eb965445488e253c7072af2e56d6a3. The mixed document count increases from 100 to 250. A managed write still verifies originals, builds a complete candidate, stages and verifies the disk update, and publishes a complete generation. Mixed-collection rebuilds reuse immutable normalized token sequences for unchanged documents, including stop words. New and replaced documents tokenize fresh text. This preserves ranking, phrase and Boolean behavior and removes repeated token allocation from the mutation path. Retained token lists are bounded by the mixed collection position budget.

The managed Bijoy metadata count follows the mixed document count. Both the pending journal and settled state are serialized and checked before staging a write. A metadata size rejection now uses the existing collection-limit response. The 256 KiB byte limit still determines how many large selections fit. Compact selections can reach 250 entries. Tests exercise both the count and byte bounds. The on-disk record format is unchanged. Installations with more than 100 documents need a capacity-compatible version to reopen the collection.

| Limit | Phase 7F | Phase 7G |
| --- | ---: | ---: |
| Mixed managed documents | 100 | 250 |
| TXT, PDF, restricted DOC originals | 1 MiB each | 1 MiB each |
| DOCX originals | 5 MiB | 5 MiB |
| Mixed original bytes | 32 MiB | 32 MiB |
| Mixed canonical text and positions | 2,000,000 UTF-16 units and 500,000 tokens | Same |
| Bijoy candidates | DOCX 512, restricted DOC 256 | Same |
| Bijoy metadata | 100 entries, 256 KiB | 250 entries, 256 KiB |
| Browser queue and review lifetime | 25 entries, five minutes per review | Same |
| Worker input, output, heap and deadline | 1 MiB input, 600,000 UTF-8 output bytes, 16/256 MiB heap, 15 s deadline and 3 s cleanup budget | Same |
| HTTP request and response deadlines | 15 s and 30 s | Same |

## Operational measurements

The fresh Java runs used Temurin 25, a 32 MiB initial and 512 MiB maximum heap, and separate disposable collections. The 96-document comparison used identical deterministic bytes on both commits. The 250-document workload uses compact tokens to approach the 500,000-position ceiling while staying below the text ceiling. Its fuller variant has six exact 5 MiB DOCX originals. A combined retrieval sample runs keyword, Top-K, phrase and Boolean checks, including equality of Top-K filenames and scores. The seven replacement operations include the first write. Restart measurements close and reopen the store in the same JVM. The full regression separately covers process-based HTTP startup. Times are local observations, not service objectives.

| Workload | Original bytes | Initial open | Combined query p95 | Replace median | Delete / add median | Reload / reopen | Observed peak process working set |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Phase 7F, 96 docs | 1,372,994 | 1,332.05 ms | 0.62 ms | 177.72 ms | 112.67 / 143.53 ms | 123.17 / 106.34 ms | 240,750,592 bytes |
| Phase 7G, 96 docs | 1,372,994 | 925.87 ms | 0.59 ms | 156.33 ms | 95.40 / 124.50 ms | 154.99 / 140.22 ms | 187,326,464 bytes |
| Phase 7G, 250 compact docs | 963,086 | 1,000.37 ms | 1.31 ms | 243.14 ms | 128.94 / 145.72 ms | 255.45 / 227.71 ms | Not sampled |
| Phase 7G, 250 docs near the original-byte cap | 32,414,906 | 1,350.52 ms | 1.36 ms | 276.87 ms | 199.55 / 240.32 ms | 367.26 / 370.56 ms | 557,481,984 bytes |

At 96 documents, median replacement-thread allocation fell from 41,326,832 to 9,149,176 bytes, about 78%. Old-generation peak used bytes rose from 55,667,384 to 60,794,800 in those sessions. Wall-clock results varied across runs and do not establish a universal latency improvement. For the fuller 250-document run, G1 pool peaks were 132,120,576 Eden bytes, 356,079,616 old-generation bytes and 17,825,792 survivor bytes. These are separate pool maxima. The working-set figures were sampled from the OS high-water counter while the process was alive and include the JVM, corpus construction and harness. Full rebuild remains practical for the measured local workload. The data does not establish safe headroom to raise multiple ceilings or justify an incremental index rewrite. Evidence is retained under ignored out/phase-7g-measured-5dfb6a613c124c7aaec05911ae59d333.

## Retained corpus

All 11 source SHA-256 hashes matched the existing inventory before use. The disposable restricted store admitted four PDFs and seven Word files. The Word inputs preserved original bytes, native Bangla lookup, and explicit Bijoy conversion across reopen. The unconverted controls had zero eligible groups, the mixed DOC/DOCX each had one, and the pure legacy DOC/DOCX each had 19. Converted pure Word output had 1,570 UTF-16 units in both formats. These are selected checks against known terms and phrases, without independent full transcription.

The two native Bangla PDFs each yielded 105 Bangla letters and a hit for the known word amar. The known poem phrase failed in both, consistent with previously observed misplaced spaces. The mixed PDF returned the known English phrase but missed the selected Bengali term. The pure legacy PDF returned zero Bangla letters. Page resources include subsets of Nirmala UI and SutonnyMJ, with ToUnicode maps on some subsets and absent maps on others. Presence of a map did not establish correct logical ordering. The DOC and DOCX results support the existing conservative font-based review. No general PDF word reconstruction, PDF Bijoy conversion or DOC font inheritance change was justified by these observations.

A separate read-only HWPF font observation aligned the three retained DOC files with their raw character runs. Every run whose effective font name identified Sutonny in the pure and mixed DOC files also had one direct ASCII and one direct non-Far-East font operation (140 and 14 runs respectively). The native control had no effective Sutonny runs. This corpus provided no inherited-only Sutonny control. It does not settle how Word resolves inheritance or justify adding a heuristic. The probe exited 0 in 0.80 seconds.

The largest retained native binary DOC in this corpus was 31,232 bytes. Worker conversion took 427.52 ms on that sample and returned 19 groups. Worker G1 peak-used bytes by pool were 7,340,032 Eden, 3,387,848 old generation and 1,048,576 survivor. Heap used at the end was 3,940,008 bytes and heap committed was 18,874,368, under the unchanged 256 MiB maximum. These are JVM counters, with no worker OS working-set sample. Staging was empty after the run. Genuine large native DOC profiling and candidate-count HTTP rejection for a binary DOC with more than 256 eligible groups need suitable authorized inputs. The Phase 7F oversized binary DOC rejection tested the byte ceiling.

## Disposable student acceptance

From the repository root run:

    powershell.exe -NoProfile -File tests/StartIngestionQueueAcceptance.ps1 -OperationalFixtures

The launcher prepares a disposable restricted store with 249 synthetic documents plus separate upload fixtures. Unlock the printed loopback URL with the temporary clipboard token.

1. Confirm 249 listed documents. Search for harbor registry via keyword, phrase and Advanced Search.
2. Select capacity.docx and replacement.docx from fixtures/capacity in that order. Confirm the first file reaches 250 documents, then verify the second is rejected with a collection-limit result. Verify the first file is searchable and compare its original download SHA-256.
3. Replace capacity.docx with replacement.docx and search for lanternwake. Verify a rejected over-limit replacement leaves that term searchable. Delete the uploaded document and confirm the inventory returns to 249. Stop the foreground server with Ctrl+C and verify port 8080 is free.
4. If using the retained Word files, verify the pure and mixed review flow separately. Native PDF defects remain known limitations for the next extraction or OCR evaluation.

Genuine large native DOC and candidate-limit fixtures, broader PDF fidelity, larger byte ceilings, OCR, institutional permissions and operating procedures, current-build physical LAN and mapping clearance remain open.

## Automated verification

| Check | Passed | Failed | Skipped | Seconds | Exit |
| --- | ---: | ---: | ---: | ---: | ---: |
| Full offline regression | 1,069 | 0 | 3 Windows symlink privilege | 71.10 | 0 |
| Matched Phase 7F / 7G workload, 96 documents | 131 each | 0 | 0 | 7.13 / 6.78 | 0 / 0 |
| Operational workload, 250 compact / near byte cap | 131 each | 0 | 0 | 5.28 / 16.83 | 0 / 0 |
| Mixed managed documents | 16 | 0 | 1 Windows symlink privilege | 12.28 | 0 |
| Managed Bijoy documents and metadata | 6 groups | 0 | 0 | 13.60 | 0 |
| Retained corpus | 29 | 0 | 0 | 15.73 | 0 |
| Existing capacity HTTP | 25 | 0 | 0 | 10.27 | 0 |

The full run includes 26 LAN HTTP checks, 54 administrative HTTP checks and 72 browser-model administration checks. Fresh compilation, JavaScript syntax and Git diff checks passed. Full log: out/phase-7g-regression-1e7ccdc166064b9ab0e4ee8b874bc173.log. Earlier exploratory runs correctly hit the canonical text cap when overly dense fixtures exceeded it. The final corpus check uses the documented poem keyword for the native controls and the documented accommodation keyword for the mixed conversion pair.

The operational acceptance launcher generated 249 documents and the capacity fixtures, passed three startup and asset smoke checks, and released port 8080. Its native exit was 0 in 40.44 seconds. Its ignored workspace is out/phase-7d6-acceptance-45e5f5e2ad16456f9cda147af7c249dc. Student-operated browser acceptance is recorded below.

## Student-operated acceptance and local closure

The student reports that the disposable collection began with 249 documents. capacity.docx was uploaded as the 250th, and compressible.docx was rejected as the attempted 251st while inventory stayed at 250. The generic resource-limit message did not identify the collection-count limit. The student found capacity.docx immediately using harborquill and confirmed the downloaded original SHA-256 matched the source.

The student reports replacement at full capacity succeeded. The new lanternwake text was searchable and harborquill no longer returned that document. An oversized replacement was rejected while the successful replacement stayed searchable. Deletion reduced inventory to 249 and removed the deleted content from search. These are student-reported browser observations, separate from the automated results above.

Phase 7G is closed for local acceptance. The student reports stopping the acceptance server. Final UI/UX polishing should investigate actionable collection-count feedback and present upload limits compactly while preserving exact internal limits, accessibility, validation and security. Institutional deployment remains pending.
