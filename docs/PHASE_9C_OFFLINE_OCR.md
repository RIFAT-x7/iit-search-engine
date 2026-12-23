# Phase 9C bounded offline OCR

Phase 9C adds optional PNG, JPG/JPEG and scanned-PDF ingestion in the mixed managed collection modes. Tesseract recognizes printed English and Bangla together. The application keeps original uploads byte-for-byte and sends recognized text to the same keyword, phrase, Boolean and classical retrieval index as native text. The student reports all 36 tracked manual browser acceptance checks passed. Current-build physical LAN browser acceptance remains pending.

## Windows setup

Use a trusted Windows Tesseract 5 distribution from the official installation guide. Review the distributor's release files and expected signatures or SHA-256 values before use. Use the official English and Bengali models from a pinned tessdata_fast release, or the corresponding trusted distribution packages. The evaluated Ubuntu models were packaged from upstream version 4.1.0 and used with Tesseract 5.5.0. Tesseract and tessdata_fast are Apache-2.0 licensed. Keep the executable, DLLs, model data and license notices together outside the repository's tracked files. Any future distribution must account for the actual engine build, its linked third-party libraries and the models. [Tesseract installation guide](https://tesseract-ocr.github.io/tessdoc/Installation.html) · [Official tessdata_fast repository](https://github.com/tesseract-ocr/tessdata_fast)

After staging the verified engine and both models in a user-owned directory, set the paths for the current PowerShell session. Adjust the paths to the actual installation.

```powershell
$env:IIT_OCR_EXECUTABLE = 'C:\Users\almar\Tools\Tesseract-OCR\tesseract.exe'
$env:IIT_OCR_TESSDATA = 'C:\Users\almar\Tools\Tesseract-OCR\tessdata'
& $env:IIT_OCR_EXECUTABLE --version
& $env:IIT_OCR_EXECUTABLE --tessdata-dir $env:IIT_OCR_TESSDATA --list-langs
powershell.exe -NoProfile -File tests/StartOcrAcceptance.ps1 -PrepareOnly -Evaluate
```

On the development machine, a hash-verified UB Mannheim 5.4.0 release is extracted to `C:\Users\almar\Tools\Tesseract-5.4.0-phase9c`. The existing English and Bengali models remain under the ignored workspace. Set the paths below in each new PowerShell session.

```powershell
$env:IIT_OCR_EXECUTABLE = 'C:\Users\almar\Tools\Tesseract-5.4.0-phase9c\tesseract.exe'
$env:IIT_OCR_TESSDATA = 'D:\iit_drive\IIT\spl1\iit-search-engine\out\phase9c-dev\ubuntu-ocr\usr\share\tesseract-ocr\5\tessdata'
```

The release archive SHA-256 was `c885fff6998e0608ba4bb8ab51436e1c6775c2bafc2559a19b423e18678b60c9`, checked against a separate published record. The installer was unpacked rather than executed. Native Windows Tesseract reported version `v5.4.0.20240606`, listed both models and completed the six printed fixtures with zero measured CER/WER and all expected phrase hits. The acceptance evaluator exited 0. The probe accepts both the Windows `tesseract v5.` and Linux `tesseract 5.` version formats. This version-probe correction was followed by 41 focused Java checks, exit 0. The earlier 1,198-pass full regression predates that correction.

The app checks absolute paths, direct regular executable and model entries, and model size (1 byte through 32 MiB each). When configured, startup verifies Tesseract 5 and initializes both models on a blank probe. Recognition uses `eng+ben`, LSTM (`--oem 1`), automatic page segmentation without orientation detection (`--psm 3`), and one OpenMP thread per invocation. The application needs neither a global PATH change nor an Internet connection during recognition. An invalid explicit configuration fails with setup guidance. To run a native collection without OCR, clear both environment variables before starting.

## Routing, provenance and restart

The isolated JVM owns rasterization, image decoding, PDFBox text extraction and the Tesseract child. Native PDF extraction retains the Phase 9B mapping and cluster logic. It discovers page image operators during extraction, including operators in traversed forms. A page with at least two native Unicode letters keeps its native text, regardless of any same-page images. A page with a drawn image and fewer than two native letters is eligible for OCR. Recognized text replaces that page's extracted fragments, which avoids duplicate page numbers or near-duplicate text. Blank and unclassified pages retain their positions. Vector-only outlines and annotations are outside the scan detector. The criterion is a routing heuristic. It cannot verify spelling, region coverage, image usefulness, or whether a text layer is accurate.

If any eligible page exceeds a bound, cannot be rendered, times out, or yields no letters or digits, the extraction fails as a whole. No partial index is published. Malformed, encrypted and recognized legacy SutonnyMJ PDFs stay subject to native validation. The legacy rejection is raised before OCR begins. Legacy Bijoy Classic PDF recovery remains post-SPL.

OCR-containing PDFs insert form-feed page breaks into canonical text. The positional index treats these as gaps and the browser respects them for phrase highlights. Existing native-only PDF phrase behavior is preserved. The canonical text endpoint supplies `X-Extraction-Source: native|ocr|mixed`. Readers label recognized text and warn about recognition errors. An image-bearing region on a page accepted as native may be absent from the index. A fully searchable PDF is therefore a stronger claim than successful admission.

Managed admission, replacement and deletion still use the existing candidate preparation and publication paths. A failed OCR replacement leaves the prior bytes and index intact. OCR text is regenerated on restart using the configured engine and models, so retain the same versions for reproducible results. If a collection contains an image or separately scanned page that needs OCR and dependencies are missing, startup fails before publishing the collection or listening. This also applies to an older mixed PDF that Phase 9B admitted with only its native pages searchable. Restore the working configuration or configure OCR before reopening. Keep a verified complete collection backup, including `.iit-store`. Repair a copy through managed operations after a successful reopen. The application does not silently omit a file or edit metadata on failure.

## Limits and containment

| Resource | Phase 9C policy |
| --- | --- |
| Original PNG/JPEG or PDF | 1 MiB per input. The existing 250-document, 32 MiB mixed-original and canonical collection budgets still apply. |
| PDF pages | 50 physical pages, of which up to 3 may be routed to OCR. |
| Raster and embedded image dimensions | Each dimension 1–3,500 pixels and at most 6,000,000 pixels per image. Raster dimensions are checked before rendering and standalone dimensions before decoding. |
| Rendered PDF pixels | At most 12,000,000 per document at 200 DPI. Up to 18,000,000 cumulative embedded source pixels drawn on the rendered pages, counting masks and repeats. |
| Time | 5 seconds for each recognition subprocess and 23 seconds for the whole worker. Termination and disposal can add cleanup time. |
| Concurrency | One OCR extraction worker per server, with one recognizer active inside it. Managed mutations are serialized by the store. |
| Pipes | 100,000 stdout bytes per recognizer, 16,384 stderr bytes per process, and 800,128 response bytes for the Java worker. Pipes drain concurrently and reject overflow. |
| Canonical text | 200,000 UTF-16 units and 50,000 tokens per document. Worker output is validated before admission. |
| Temporary storage | One private job directory with the capped input and one grayscale PNG (at most six million pixels plus encoder overhead). ImageIO disk caching is disabled in the worker. Files are removed when the owned operation ends. |
| Java heap | Worker JVM `-Xmx192m`. CPU, Java heap, output and raster limits provide separate controls. |

These controls leave native-process RSS and arbitrary native library allocations without a hard operating-system cap. The worker is a separate process, not an OS sandbox. Use trusted binaries and models, operate under a low-privilege account, and retain existing localhost administration and read-only LAN boundaries. An abrupt OS or JVM failure can leave a temporary directory. Routine cancellation and worker shutdown terminate the owned process and its observed descendants and clean application-owned files. The renderer avoids decoding raster pages on the main JVM. Existing native extraction remains available without OCR when it can admit the complete collection.

## Student-reported acceptance results

The student confirmed 36/36 tracked checks passed in disposable workspace `out/phase-9c-acceptance-a1c06b22b0d640cb8501063e7cf329d7`. These are student-reported results, not independently observed timestamps or hash values.

- Initialization (1/1): Native Windows OCR configuration and disposable server startup verified.
- Image OCR (8/8): English PNG, Bangla JPEG and bilingual PNG uploaded; English and Bangla exact phrases each returned both expected images; English and Bangla readers showed OCR labels and highlights; bilingual reader showed both phrase highlights.
- PDF OCR (9/9): English scanned, Bangla scanned and mixed native/scanned PDFs uploaded; both scanned PDFs retrieved with OCR readers; mixed provenance, page order and highlighting verified; cross-page exact phrase rejected; native control uploaded; native Bangla retrieval and highlighting preserved.
- Safety and integrity (11/11): Original image and PDF formats/MIME types verified; English PNG and Bangla scanned PDF SHA-256 matches; blank, over-limit and invalid images and legacy PDF rejected; collection unchanged after rejections; invalid replacement rejected; original English image remained searchable and its SHA-256 preserved.
- Lifecycle (7/7): Image replacement succeeded; replacement text and reader updated; collection reopened; replacement and search persisted after restart; replacement SHA-256 matched the bilingual fixture after restart; deletion and index removal verified; server shutdown and port release verified.

The language data above resides in ignored development output and must be preserved or reproducibly provisioned for future use.

## Student browser acceptance

Keep Google Drive exited. Run from the repository root with the configured Windows engine and `target/runtime-classpath.txt`.

```powershell
powershell.exe -NoProfile -File tests/StartOcrAcceptance.ps1
```

The launcher prints the disposable directory, fixture paths and a local administrator token. It generates fictional printed notices using installed Noto Sans Bengali or Nirmala UI. The original PNGs, JPEGs and PDFs stay in its ignored fixture directory. No fonts or private documents are shipped. Open `http://127.0.0.1:8080/admin.html` to upload and `http://127.0.0.1:8080/` to search.

1. Upload `english.png`, `bangla.jpg` and `bilingual.png`. Search Exact Phrase for `Campus library notice` and `বাংলা পাঠাগারের বিজ্ঞপ্তি`. The English and bilingual images should appear for the first, and the Bangla and bilingual images for the second. Check the reader's OCR label and highlights.
2. Upload `english-scan.pdf`, `bangla-scan.pdf` and `mixed-pages.pdf`. The first two should match their language phrase. The mixed file should have native `Campus` first, then the recognized Bangla page. Its reader should say Native and OCR text. Verify that `Campus বাংলা` has no exact phrase match across those pages.
3. Upload `native-control.pdf` and search `সোনার বাংলা`. Verify the reader text and phase-9B phrase highlights. Check that the recognized originals download with the correct MIME type. Compare one image and one PDF with the fixture using `Get-FileHash -Algorithm SHA256`.
4. Upload `blank.png`, `over-limit.png`, `invalid.png` and `legacy-control.pdf`. Expect no recognizable text, OCR resource limit, invalid image, and Unicode export guidance respectively. Attempt to replace `english.png` with `invalid.png` and confirm the previous result and original remain available.
5. Replace `english.png` with `bilingual.png` using the replacement feature. Stop using Ctrl+C. Rerun with `-ResumeDirectory '<printed disposable workspace>'`. Check the replacement, Bangla phrase and original hash, then delete one fixture and confirm the result disappears. Stop using Ctrl+C.
6. Verify port release with `[Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() | Where-Object Port -eq 8080`, which should return no rows.

## Evaluation method

`OcrEvaluation` generates six synthetic printed-text cases and native, blank, malformed, limit and legacy controls. Its ground-truth file contains the exact independent strings. The evaluator uses NFC and collapses Unicode whitespace, with case and punctuation retained. CER uses code-point edit distance and WER uses whitespace-delimited word edit distance. Counts are divided by the corresponding ground-truth length. Timings include worker startup and pipes. The evaluator reports the expected phrase hit for each fixture and separately checks native extraction and blank-image rejection. The corpus tests printed text under controlled conditions. It does not estimate accuracy for scanned archives, handwriting, complex layouts, skewed camera images or legacy font PDFs.

## Final verification and recovery

The current corrected application and test snapshot completed the offline runner in 84.88 seconds, exit 0: 1,169 checks passed, zero failed, three Windows symlink privilege skips, and the LAN suite skipped because its address was not configured. Before and after hashes of the selected application, test, web and build inputs matched. A separate focused LAN run using an assigned private address passed 30 checks, exit 0, and released its listeners, for 1,199 combined passing checks. This is automated HTTP verification, not physical browser acceptance. Evidence is under ignored `out/phase-9c-closure-final`.

An isolated Windows recovery review used an OCR image store and an older mixed-PDF store created with the actual Phase 9B parent source. Phase 9B admitted the mixed PDF with its native phrase searchable but its separate scanned-page phrase absent. Phase 9C server startup without OCR failed with setup guidance before listening; invalid explicit executable and model paths also failed with respective guidance. For each failure, the original and every existing bookkeeping file retained the same SHA-256. In these two fixtures, the only bookkeeping file was the empty `.iit-store/lock`; this does not independently test a collection with Bijoy selection metadata. No listener was left on port 8080. A subsequent working-engine reopen acquired the lock and recovered both native and Bangla scanned-page phrase retrieval; its files remained unchanged. A separate native-only mixed store reopened and searched successfully with OCR unset. The earlier image-store recovery likewise restored its phrase and original hash. The owned test processes exited; a process check found no remaining probe JVM or Tesseract process. The failure cases establish no incomplete index was served, while atomic in-memory publication follows the existing candidate rebuild design and automated checks.

For an older collection, retain a verified backup of all originals and `.iit-store`, configure a working engine and both language models, then reopen and verify representative retrieval. Do not delete documents or metadata to bypass failed startup. Page-routing heuristics, recognition quality and same-page image coverage still apply. This is a tested academic recovery procedure for the represented fixture, not a general institutional migration guarantee. Recovery evidence and the disposable probe source are under ignored `out/phase-9c-closure-final`.


## Verification evidence

The local real-engine run used WSL Ubuntu 26.04, Tesseract 5.5.0 and the `eng` and `ben` data from Ubuntu packages `1:4.1.0-2build1`. Packages were fetched over HTTPS, checked against the Ubuntu APT index SHA-256 values, and unpacked under ignored `out/phase9c-dev/ubuntu-ocr`. No system installation was used. The extracted model SHA-256 values are `7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2` (English) and `31163084c279aaebd376216f0c3d5c17ad4b5fee8db49dae79c20000b5de5964` (Bengali).

| Printed fixture | CER | WER | Expected phrase | Worker elapsed |
| --- | ---: | ---: | --- | ---: |
| English PNG | 0/53 | 0/9 | Hit | 654 ms |
| Bangla JPEG | 0/56 | 0/8 | Hit | 699 ms |
| Bilingual PNG | 0/110 | 0/17 | Hit | 751 ms |
| English scanned PDF | 0/53 | 0/9 | Hit | 2,222 ms |
| Bangla scanned PDF | 0/56 | 0/8 | Hit | 2,172 ms |
| Mixed native/scanned PDF | 0/63 | 0/9 | Hit | 2,437 ms |

These are single end-to-end extraction observations per fixture through the production worker. A separate direct Tesseract invocation on the bilingual PNG took 0.27 s with 41,320 KiB peak native RSS reported by GNU time. A single native control took 1,539 ms in the evaluator JVM and 1,979 ms through the worker, including PDFBox initialization and WSL-mounted filesystem access. The sample includes startup costs and does not establish steady-state overhead. The worker's Java heap limit is configured. Peak Java heap and separate rendering time were not measured.

An earlier Windows offline regression, before the version-probe correction, completed in 85.80 seconds with **1,198 passed, zero failures, three known Windows symlink privilege skips, exit 0**. This includes 40 OCR orchestration checks, 56 admin HTTP checks, 30 configured LAN HTTP checks, 74 admin browser-model checks and 45 highlighting checks. OCR orchestration and Windows HTTP/browser-model tests use deterministic recognition doubles where required. All 174 app, test, fixture and build inputs matched the successful snapshot. An earlier run hit the existing 32 MiB test fixture because the new OCR HTTP test ran afterward in the same collection. Running the OCR case before the capacity case corrected the test setup and the complete rerun passed.

Separate managed Bijoy DOCX and restricted binary DOC checks passed, six groups and eight checks respectively, with exit 0. Windows acceptance fixture preparation and resume preparation exited 0 and reported the missing Windows engine configuration. Those earlier preparation checks predate the subsequently verified Windows configuration and student-reported acceptance.

The separate real Tesseract managed HTTP check started the WSL server in a disposable mixed store. It verified a bilingual image and a mixed PDF through authenticated upload, canonical provenance, matching original download hashes, a failed replacement, restart, phrase retrieval, deletion and shutdown. Its owned OCR job directories were gone after shutdown and the check exited 0. Local evidence is in ignored `out/phase9c-dev/real-managed-verified.log`, `out/phase9c-dev/real-ocr-verified.log`, and `out/phase-9c-regression-e07fd7ef071e462d9b832c1f447973c7/regression-final.log`. The evaluator and launcher provide the repository reproduction paths.
