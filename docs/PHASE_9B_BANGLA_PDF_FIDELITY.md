# Phase 9B representative native Bangla PDF fidelity

Phase 9B starts from accepted Phase 9A commit `28fc976f1628698148ffff9ee773f45eee8bb2ba`. The implementation restores the selected native Bangla phrase in two retained PDFs and keeps English retrieval in the bilingual control. The student reports all 23 tracked browser acceptance checks passed. Phase 9B is locally closed.

## Diagnosis and design

The four retained PDFs were evaluated from the authorized, ignored local corpus. The evaluator checks each SHA-256 against the earlier inventory before opening it. The files, embedded fonts and rendered pages stay outside Git. The first-line Bangla references were transcribed from the rendered PDF pages. The synthetic PDFs are generated from independent literal expectations using the existing PDFBox-bundled Liberation Sans font. Their Latin outlines are schematic stand-ins for deliberately assigned Unicode codes. The retained samples provide evidence from an actual producer and font configuration beyond those synthetic controls.

The two native samples use embedded Nirmala UI subsets. The Identity-H subset has a ToUnicode map. Several nonblank shaped glyphs map to U+0020 inside clusters. For example, in `সোনার`, character code 9 maps to a space but its outline is nonempty. The adjacent codes already supply `স` and `ো`. Ordinary code 5 also maps to U+0020 and has an empty outline. A second issue occurs when position sorting places an overhanging mark or the final consonant of a virama sequence on the wrong side of a neighbor. The legacy-bearing mixed sample shows this around the mapped `র্` and `ণ` in `গুরুত্বপূর্ণ`. The pure legacy file paints Bangla through SutonnyMJ and exposes encoded Latin-looking text, including a false keyword hit for `ivmvqwbK`. It includes Identity-H and WinAnsi subsets with different mapping availability.

We compared PDFBox position order, content-stream order, increased spacing tolerances and ignoring content-stream space glyphs. Stream order recovered mark order in some places but retained the spaces inside `স োনার` and `ব াংলা`. Wider tolerances left those mapped spaces and joined unrelated words in one sample. Globally ignoring explicit spaces left the selected corruption and risked losing real boundaries. PDFBox's position sort remains in place for page layout and mixed text. [Apache PDFBox extraction FAQ](https://pdfbox.apache.org/3.0/faq.html#text-extraction)

`PdfBanglaClusters` runs once, just before PDFBox sorts the positions it has already decoded. For horizontal glyphs at the same font size and baseline, it can group a mapped Bangla letter with adjoining dependent signs or a single consonant after virama. For the three-glyph case it drops a U+0020 only when the same embedded vector font has an explicit mapping, the space code resolves to a real nonempty outline, and the surrounding mapped base and dependent sign are geometrically adjacent. The synthetic real-space and separate-line cases verify that a blank glyph or a line break blocks the repair. The operation combines existing mapped code points and uses the original geometry. NFC stays in the tokenizer as before. The canonical reader, preview and search all consume the repaired extraction.

The repair compacts each existing page list in place in O(P) time for P collected positions, with a maximum of three positions per repair. It creates one replacement position per repaired cluster and caches at most 64 outline probes per document. Once the cache budget is spent, unfamiliar space codes retain PDFBox's output. The production extractor performs no additional parse, render or OCR pass. Existing 1 MiB input, 50-page, 200,000 UTF-16 unit and 50,000 token-position limits still apply. Page/group sorting and parsing retain the existing PDFBox profile.

## Extraction and retrieval evidence

CER is Levenshtein edit count over NFC code points divided by reference length. WER uses whitespace-separated words with punctuation kept. Both collapse whitespace and score the first nonblank line only. These measurements are specific to the transcribed lines and fixtures. The selected reversed-phrase control returned no hits for every admitted fixture in both builds. All admitted originals compared byte-for-byte equal to the fixture.

| Fixture | Baseline line CER / WER | Phase 9B line CER / WER | Retrieval or admission outcome |
| --- | --- | --- | --- |
| Synthetic English | 0/21, 0/3 | 0/21, 0/3 | Keyword `campus` and phrase `campus notice` hit in both. |
| Synthetic Bangla/English | 1/11, 2/2 | 0/11, 0/2 | `সোনার` and `সোনার বাংলা` changed from misses to hits. English `Harbor registry` hit in both. |
| Retained Unicode Bangla | 5/70, 10/12 | 0/70, 0/12 | `আমার` hit in both. `সোনার বাংলা` changed from miss to hit. |
| Retained Unicode Bangla + English | 5/70, 10/12 | 0/70, 0/12 | Same Bangla result. `Hello guys` hit in both. |
| Retained Unicode Bangla + Bijoy Bangla + English | 3/64, 3/6 | Rejected | Previously returned the selected English phrase but missed the Bangla keyword and phrase. Legacy corruption now prevents admission of the whole file. |
| Retained pure Bijoy | Unscored | Rejected | Previously admitted with zero Bangla letters and a false Latin keyword hit. |
| Synthetic legacy-font control | Unscored | Rejected | Previously admitted. |
| Synthetic image-only control | Rejected | Rejected | No meaningful machine-readable text. |

These figures characterize selected extraction and retrieval cases. They leave other layouts, glyph mappings and producers unverified. A document using a recognized SutonnyMJ font for glyphs that decode as non-Bangla letters receives HTTP 400 and Unicode export guidance. This includes mixed PDFs containing such a run. The deliberate restriction prevents indexing the legacy run as Latin. An older managed directory that already contains such a PDF can fail startup on re-extraction. Use the managed recovery procedure below, keeping a complete backup before changing the collection. An attempted replacement through the running application leaves the current generation and original available on rejection.

Other fonts and defective maps can still produce plausible incorrect text. Absence of meaningful text can result from imagery, mapping problems or a genuinely empty page. Images on pages with recoverable native text can still be missing from the index. Script counts are descriptive and do not establish correctness. Complex columns, rotated or heavily displaced clusters, grouped shapes, absent mappings, and arbitrary legacy encodings remain outside this repair. Phase 9B does not reuse DOC or DOCX Bijoy conversion for PDF because PDF glyph order, subset encoding and reliable source-run provenance differ.

## Performance and reproduction

Measurements used 5 warm-ups and 20 sampled extractions per admitted file in each process. Times exclude managed indexing and use JVM wall-clock samples. Allocation is the median current-thread allocated bytes, including parse and extraction. It is not retained heap or peak RSS. Local timings vary with JVM warm-up and host load.

| Sample | Baseline p50 / p95 ms | Phase 9B p50 / p95 ms | Median bytes allocated before → after |
| --- | --- | --- | --- |
| Synthetic English | 2.640 / 3.227 | 2.230 / 2.923 | 250,840 → 252,584 |
| Synthetic mixed | 10.373 / 11.777 | 8.906 / 10.008 | 5,064,776 → 5,072,576 |
| Retained Unicode Bangla | 6.367 / 7.736 | 6.604 / 7.179 | 1,809,040 → 1,844,280 |
| Retained Unicode Bangla + English | 4.097 / 5.601 | 3.508 / 4.268 | 1,895,184 → 1,881,736 |

Compile the application and tests in an isolated checkout using `powershell.exe -NoProfile -File tests/RunFullRegression.ps1 -Offline`. With Google Drive exited, run the evaluator from that checkout using the authorized retained fixture directory. To reproduce the baseline, place application classes compiled from the accepted parent before the current test and application entries on the classpath. Use a fresh output path for each run.

```powershell
. .\tests\HttpRunnerSupport.ps1
$jdk = Get-IitTestJdkHome
$deps = (Get-Content target/runtime-classpath.txt -Raw).Trim()
$cp = "target/test-classes;target/classes;$deps"
$fixtureRoot = 'D:\iit_drive\IIT\spl1\iit-search-engine\out\phase-7c-real-acceptance\documents'
$evaluation = 'out/phase-9b-evaluation-' + [guid]::NewGuid().ToString('N')
& "$jdk/bin/java.exe" '-XX:-UsePerfData' '-Dstdout.encoding=UTF-8' -cp $cp PdfFidelityEvaluation $fixtureRoot $evaluation
```

The local before/after evidence is in ignored `out/phase9b-research`, including glyph positions, renders and extraction logs. The run included synthetic English, mixed, legacy and image-only cases and the four hash-verified retained PDFs. The original retained files can differ between machines and require authorized access.

## Automated verification

| Check | Result | Exit |
| --- | --- | ---: |
| Fresh compilation and focused PDF suites | 20 Phase 9B checks and 32 existing PDF extraction checks passed | 0 |
| Before and after corpus evaluations | Both completed | 0 each |
| Full offline regression with LAN configured | 1,154 passed, zero failures and three Windows symlink privilege skips in 78.70 s | 0 |
| Separate managed Bijoy DOCX and restricted binary DOC | Six groups and eight process-level checks passed | 0 each |
| Final disposable launcher syntax, preparation and resume preparation | Five PDF fixtures generated and the disposable workspace reopened | 0 |

The full run includes 55 administrative HTTP checks and 29 LAN checks. The new HTTP case exercises upload, canonical text, byte-for-byte download, failed legacy and image-only replacements, and deletion. Its browser-model suite verifies both rejection messages and continued upload queue processing. The run completed in an isolated copy and released port 8080. The launcher checklist printing was finalized afterward and verified separately with PowerShell parsing and preparation. The regression log is retained at `out/phase-9b-regression-1a9de550314f41c292cf64899b4e88dc/regression.log`.

## Student browser acceptance

Run from the repository root with Google Drive exited and an existing `target/runtime-classpath.txt`.

```powershell
powershell.exe -NoProfile -File tests/StartPdfFidelityAcceptance.ps1
```

1. Open `http://127.0.0.1:8080/admin.html`, unlock with the disposable token printed by the launcher, and upload `english.pdf` and `mixed.pdf` from its printed `fixtures` directory. Search at `http://127.0.0.1:8080/`. Basic Keyword `campus` returns `english.pdf`, with reader text `English campus notice`.
2. Basic Keyword `সোনার`, Exact Phrase `সোনার বাংলা`, and Advanced Search with `সোনার` and `Harbor` in one AND group each return `mixed.pdf`. Its reader has first line `সোনার বাংলা` and second line `Harbor registry`. Confirm the phrase preview and reader highlight the reconstructed source text together. Substring `নার` returns `mixed.pdf` and highlights `সোনার`.
3. If you have the retained native files in the authorized fixture directory above, upload `Unicode Bangla.pdf` and `Unicode Bangla + English.pdf`. Exact Phrase `সোনার বাংলা` also returns those filenames. The first line begins `আমার সোনার বাংলা আমি তোমায় ভালবাসি`. Exact Phrase `Hello guys` returns the bilingual retained PDF.
4. Try uploading `legacy-control.pdf` and `image-only.pdf` from the printed fixtures. Check Unicode export guidance for the former and searchable PDF guidance for the latter. Try replacing `mixed.pdf` with `legacy-control.pdf` and confirm the old phrase remains searchable.
5. Download `mixed.pdf` and compare SHA-256 with the original fixture before making a successful replacement. Replace it with `replacement.pdf`. Keyword `Replacement` returns `mixed.pdf`, and the Bangla phrase stops returning that filename. Stop using Ctrl+C and run the launcher again with `-ResumeDirectory '<printed disposable workspace>'`. Confirm the replacement persists, then delete it and confirm it disappears.
6. Exit using Ctrl+C and verify port 8080 has no listener.

```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath '<downloaded mixed.pdf>','<printed workspace>/fixtures/mixed.pdf'
[Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
    Where-Object Port -eq 8080
```

## Viva and next milestone

Explain the difference between a PDF character code, the glyph that paints it and the Unicode sequence used by retrieval. A glyph mapped to a space can contain ink. Preserving real spaces while joining an already mapped sign requires both mapping and geometry. Explain why sorting remains useful after grouping, and why bytes used for original download are separate from the canonical text used by indexing.

For bounded OCR, begin with page-level ground truth covering image-only, native-only, mixed text/image pages and damaged mappings. Keep native extraction as the first path. Use explicit page, pixel, time, memory and text budgets for an isolated OCR worker. Identify page coverage and distinguish recognized text from native text before publication. Verify how previews and download provenance represent partial coverage. OCR, image ingestion and physical LAN browser acceptance remain separate milestones.

## Student-reported acceptance and local closure

The student confirmed all 23 checks. Startup succeeded. Batch 1 passed 7/7 checks covering both synthetic uploads, English search and reader, Bangla keyword and exact phrase, mixed Advanced AND, substring highlighting, and reconstructed phrase preview and reader. Batch 2 passed 5/5 covering both retained native uploads, the three-document Bangla phrase result, both retained readers and highlights, and the bilingual English phrase `Hello guys`. Batch 3 passed 5/5 covering legacy and image-only guidance, rejected replacement, continued search of the original and a matching download SHA-256. Batch 4 passed 5/5 covering replacement, fresh and removed terms, persistence after restart, deletion and listener release after shutdown. These are student-reported results. Physical LAN browser acceptance remains pending.

## Backward compatibility and managed recovery

A disposable Phase 9A mixed store containing a previously admitted synthetic SutonnyMJ PDF, a TXT file and a Bijoy-reviewed DOCX with persistent conversion metadata was reopened with Phase 9B. Opening failed with `PDF_LEGACY_FONT`. A second attempt failed identically, demonstrating the store lock was released. SHA-256 comparisons of every file in the collection, including the original PDF, DOCX and bookkeeping, matched before and after the first failed open. No candidate index was published. The normal server's startup message is generic and does not identify the failing PDF. An operator must investigate with the prior version and inventory rather than rely on that message as a diagnosis.

The tested recovery used the accepted Phase 9A store to open the same disposable collection, delete the offending PDF through its managed API, and close it. Phase 9B then reopened it and found the other originals and the reviewed DOCX searchable with its conversion settings intact. This was a settled collection with no pending journal. It does not establish recovery of interrupted or externally modified stores.

For a settled affected collection, stop all servers and make a complete backup of the entire collection directory including `.iit-store`, plus a separate copy of each affected original. Verify the backup before proceeding. Run an isolated, trusted Phase 9A build at `28fc976f1628698148ffff9ee773f45eee8bb2ba` against a **copy** of that collection in the same collection mode and use its authenticated Document Manager to delete the affected PDF. Verify inventory and other documents, stop the old server, and open the recovered copy with Phase 9B. Upload an authorized Unicode export through the Document Manager if available. Validate search, downloads and retained Bijoy conversion settings before adopting the recovered copy. Keep the untouched backup. If the prior version cannot open the copy, metadata indicates a pending or invalid state, or the operator cannot identify the file safely, preserve the full backup and investigate rather than editing managed files or metadata.

The compatibility check used the retained Phase 9A compiled classes under `out/phase9b-research/baseline`, current classes under `out/phase9b-research/current`, and a disposable store under `out/phase9b-research/compat-2146684856`. The isolated probe exited 0 for seed, two rejected opens, old-version managed deletion, and current-version reopening. No application behavior changed during closure. A dedicated migration or quarantine workflow remains post-SPL work.
