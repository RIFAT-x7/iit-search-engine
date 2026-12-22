# Phase 7D local Bijoy acceptance

This record preserves the staged history of local student-operated headed-browser acceptance. Use only locally authorized fixtures and a private local collection. Keep the verified worker installation and staging directory outside the collection and protect them and their parent directories from untrusted writes.

The affected-only gate passed in student-operated run `out/phase-7d-2c-b94711f1447c4f7caf8b7fafe9f82ab8/run-0b709934`: managed DOC reported six functional groups, exit 0 (12.05 s); restricted DOC reported eight process-level checks, exit 0 (3.02 s). Neither reported skips. The earlier failed cleanup evidence remains preserved. ProcMon recorded GoogleDriveFS.exe successfully setting ReadOnly on the test-owned staging directory; after the student exited Google Drive the affected suites passed. This evidence does not explain every historical Windows filesystem denial.

Keep Google Drive completely exited while compiling, testing, and operating the application in this synchronized workspace. For eventual deployment, use operator-controlled unsynchronized local storage. Do not alter filesystem safeguards or permissions to accommodate synchronization software.

## Phase 7D.2C prepared local launcher

The current-source classes for this checkpoint were compiled into `out/phase-7d-2c-b94711f1447c4f7caf8b7fafe9f82ab8/classes` with Temurin 25 and the verified runtime classpath in `target/runtime-classpath.txt`. The local launcher checks the Java and worker pins, creates a disposable collection and stage, generates a new token and copies it to the clipboard. From the repository root run:

```powershell
powershell.exe -NoProfile -File out/phase-7d-2c-b94711f1447c4f7caf8b7fafe9f82ab8/browser.ps1
```

Record the printed demo directory. Open `http://127.0.0.1:8080/health` and confirm `OK`, then open `http://127.0.0.1:8080/admin.html` on the host. Paste the token into the page and replace the clipboard contents. Search is at `http://127.0.0.1:8080/`. Stop the foreground server with Ctrl+C, confirm port 8080 is free, then restart the same collection with:

```powershell
powershell.exe -NoProfile -File out/phase-7d-2c-b94711f1447c4f7caf8b7fafe9f82ab8/browser.ps1 -Demo '<printed demo directory>'
```

The restart generates a fresh admin token. The launcher depends on the locally retained compiled classes, Maven runtime classpath and worker bundle. Recompile and repeat focused verification after changing source. Keep the demo directory private and retain it for restart evidence.

The restricted DOC mode requires an existing verified worker installation and an existing empty staging directory. Use the exact Java executable and pins in the verified worker's `worker-build.json`. Set the following environment variables in the same PowerShell session that starts the server. Replace the paths with the operator's existing verified installation and staging paths.

```powershell
$env:IIT_DOC_WORKER_INSTALL = '<absolute path to doc-worker directory>'
$env:IIT_DOC_WORKER_STAGING = '<absolute path to private staging directory>'
$env:IIT_DOC_WORKER_JAVA = 'C:/Program Files/Eclipse Adoptium/jdk-25.0.5.10002-hotspot/bin/java.exe'
$env:IIT_DOC_WORKER_JAVA_SIZE = '50296'
$env:IIT_DOC_WORKER_JAVA_SHA256 = 'd412ea875f8d8441db42c15dfacb52d95e76ceaee72d58f4ef81c7a9e5836707'
$env:IIT_DOC_WORKER_MANIFEST_SHA256 = '3615d766cf6c4103136a2d23593cad5eae0f6056b2301c0da96d1ecff47a6201'
```

Start from a fresh isolated demo directory with the built application classes, Maven runtime classpath, a `data` directory and the current `web` assets. Set `IIT_SEARCH_ADMIN_TOKEN` to a unique random URL-safe token of at least 32 characters. Start the server with `SearchServer --managed-bijoy-doc` using the approved Temurin Java and classpath. Open `http://127.0.0.1:8080/admin.html` on the host and unlock locally. Never paste the token into an address bar. Record the exact build and worker hashes with the results.

For this checkout, after compilation into `out/phase-7d-work-classes`, a disposable demo can be prepared as follows. The worker path points to the locally verified Phase 7C.18C bundle. The environment variables above still need to be set in this PowerShell session.

```powershell
$repo = (Get-Location).Path
$demo = Join-Path $repo ('out/phase-7d-manual-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory "$demo/data", "$demo/stage" -Force | Out-Null
Copy-Item -LiteralPath "$repo/web" -Destination "$demo/web" -Recurse
$env:IIT_DOC_WORKER_INSTALL = (Resolve-Path "$repo/out/phase-7c-real-acceptance/phase-7c-18c/worker/doc-worker").Path
$env:IIT_DOC_WORKER_STAGING = (Resolve-Path "$demo/stage").Path
$env:IIT_SEARCH_ADMIN_TOKEN = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
$classpath = "$repo/out/phase-7d-work-classes;" + (Get-Content "$repo/target/runtime-classpath.txt" -Raw).Trim()
Set-Clipboard -Value $env:IIT_SEARCH_ADMIN_TOKEN
Push-Location $demo
try { & $env:IIT_DOC_WORKER_JAVA '-XX:-UsePerfData' -cp $classpath SearchServer --managed-bijoy-doc }
finally { Pop-Location }
```

Paste the token into the local administration page. Stop the foreground server with Ctrl+C after the checks and clear the test token and clipboard in that session.

For each of the seven retained Word documents, record original SHA-256, discovered group count, selected groups, preview result, upload result, search queries and downloaded SHA-256. Use the pure Bijoy fixtures for partial selection. Their mixed Unicode, Bijoy and English counterparts each have only one candidate group.

1. Upload native Unicode Bangla DOC and DOCX with no conversion. Check Bengali keyword and phrase retrieval, snippets, reader text and exact original downloads.
2. Upload the Unicode Bangla plus English DOCX. Check both languages and a mixed Boolean query.
3. Discover the pure Bijoy DOC and DOCX. Preview a proper subset of their groups, save, and inspect the unchanged groups. Repeat in a fresh collection with all groups selected. Check Bangla keyword and phrase retrieval.
4. Discover and convert the single candidate group in each mixed DOC and DOCX. Check that the native Bengali and English passages remain intact. Check mixed Boolean and Top-K retrieval, snippets, reader text and original downloads.
5. Exercise cancellation, expired or stale selection, unsupported conversion, failed replacement and restart. Verify the prior document remains visible after rejected operations and the stored selection survives restart.
6. Stop the server normally. Record actual results, versions, errors, limitations and any inaccessible check. Headed-browser and physical LAN acceptance are separate from automated model and same-host tests.

The retained seven-document test established that the pure Bijoy DOC and DOCX each discover 19 groups, while each mixed Word document discovers one. The Unicode controls discover zero. After full conversion, `সর্বোচ্চ` and the phrase `রাসায়নিক পরিবর্তন` each match both pure documents. `আবাসিক AND Students` and the phrase `Students must submit their applications before the deadline` each match both mixed documents. `সর্বোচ্চ` with Top-K set to 1 returns one result. Compare each downloaded file's SHA-256 with `out/phase-7c-real-acceptance/inventory.csv`. These expectations come from prior core acceptance and must be checked in the headed browser.

The worker deadline is cooperative. DOC support is an operator-enabled restricted profile, and the worker is not a complete operating-system sandbox. PDF Bengali extraction, complete linguistic transcription, inherited DOC font resolution, power-loss durability and earlier mapping provenance remain open.

## Student-reported browser acceptance checkpoint

The student reports headed-browser acceptance of all seven retained Word fixtures: Unicode Bangla DOC and DOCX, Unicode Bangla plus English DOCX, pure Bijoy DOC and DOCX, and mixed Unicode, Bijoy and English DOC and DOCX. Reported checks include explicit discovery, selection, preview and conversion; keyword, exact phrase, Boolean and applicable Top-K retrieval; readable snippets and reader output; and original-download SHA-256 equality for all seven fixtures. Batch 5 restart and shutdown reported 12 checks passed: the same collection retained all seven documents, converted text and retrieval, a fresh administrator token worked, and Ctrl+C released port 8080. The retained collection is `out/phase-7d-2c-b94711f1447c4f7caf8b7fafe9f82ab8/browser-8d92e686` (private, ignored evidence). These are student reports, distinct from automated process logs; individual query observations and hash values are not reproduced here.

Manual partial selection, cancellation, expiry, stale selection, unsupported conversion and failed replacement remain open unless separately evidenced. The four PDF fixtures have not undergone browser acceptance. Phase 7D.5A adds preview wrapping and bulk selection; assisted conversion remains future work. Excessive vertical scrolling remains for large candidate sets; legacy Bijoy ANSI query input is unsupported. Upload size, candidate count and review expiry limits require evaluation. Full regression and physical LAN acceptance remain pending. The cooperative deadline, trusted filesystem requirements, inherited DOC font resolution, two unsupported standalone visarga cases, linguistic transcription, power-loss durability, PDF limitations and unresolved mapping provenance remain applicable. This is restricted local acceptance, not distribution clearance.

## Phase 7D.5A student-operated acceptance

The student reports all 15 checks passed: fresh collection with current web assets; 19 candidates initially unchecked; Select All 19/19; individual deselection 18/19; Clear All 0/19; expand and collapse; wrapping of legacy and Unicode text; desktop, tablet and mobile layout without horizontal page overflow; selection-change preview invalidation; a fresh preview restoring save availability; cancellation without collection mutation; confirmed full conversion; keyword, phrase and reader operation; original-download SHA-256 matching the source; and graceful shutdown with port release. These are student reports, distinct from the previously reported automated browser-model results (51 admin and 110 search checks). Excessive vertical scrolling for large candidate sets remains open.

## Phase 7D.5B.1 backend verification

Automated backend tests now support a document-wide canonical preview through authenticated `POST /admin/bijoy/preview` with `view=canonical`. The response contains a preview identity, `complete: true`, and canonical extracted text. Omitting that field preserves the per-group preview response for advanced review. Both use the current session, uploaded bytes, and submitted group selection. The canonical route uses the same production extraction used for indexing and preserves extracted order and unchanged content.

Extraction is limited to 200,000 UTF-16 code units. The handler checks the actual serialized UTF-8 JSON response against the existing 4 MiB limit and returns HTTP 413 if exceeded. At the extraction limit, worst-case JSON escaping fits within that cap. Responses are complete or rejected, never silently truncated. The server retains no preview cache or retrieval token. Expired, cancelled, consumed, and superseded sessions are rejected.

Focused automated results were preview equivalence 5, session lifecycle and DOC preview 24, administrative HTTP 17, restricted DOC HTTP 4, LAN HTTP 26, and admin browser model 51. All reported native exits were zero. These tests do not establish the 7D.5B headed-browser workflow. Frontend integration and student manual acceptance were completed in later Phase 7D.5B checkpoints recorded below.


## Phase 7D.5B.2 and 7D.5B.2a acceptance

The student reports all 13 Phase 7D.5B.2 Batch 1 checks passed and all 14 Phase 7D.5B.2a reversible-review checks passed. The latter covered automatic initial conversion, ordinary extraction, direct return to converted review, restoration of all eligible or the exact prior partial selection, fresh canonical previews, immediate save invalidation, rapid switching without obsolete preview restoration, zero-candidate behavior, cancellation without collection mutation, graceful shutdown and port release. These are student-reported headed-browser results.

Automated verification reported for the reversible-review implementation: Admin browser model 58 passed, 0 failed; search browser model 110 passed, 0 failed; JavaScript syntax checks, `git diff --check`, fresh Java compilation and launcher asset verification passed. All reported native exit codes were zero. These automated results are separate from student-operated acceptance.

Batch 1 Simple review, reversible conversion, integrated Advanced review Batch 2, and the remaining integrated acceptance batches are passed as recorded below. Mapping distribution clearance remains unresolved. Private fixtures and ignored evidence remain preserved.


## Phase 7D.5B integrated acceptance closure

The student reports all five integrated batches passed: Batch 1 Simple review 13/13; reversible conversion review 14/14; Batch 2 Advanced review 16/16; Batch 3 pure and mixed Bijoy 13/13; Batch 4 ordinary extraction and cancellation 12/12; and Batch 5 final integrated acceptance 10/10. Total: 78 student-reported manual checks. Two timing-sensitive scenarios were not manually exercised because operations completed too quickly: cancellation during discovery and cancellation during automatic canonical preview. They are not manual passes; cancellation paths have separate automated coverage.

All seven retained Word documents were uploaded successfully. Search, phrase, Boolean and Top-K retrieval passed, all seven readers worked, and all seven original downloads matched their source SHA-256 hashes. Graceful shutdown and port 8080 release passed.

Automated evidence is separate: Phase 7D.5B.1 reports 127 focused checks passed with all reported native exit codes zero. Latest frontend verification reports Admin browser model 58/58, Search browser model 110/110, JavaScript syntax checks, fresh Java compilation, launcher asset verification and `git diff --check` passed; all reported native exits were zero. These do not convert the two timing-sensitive scenarios into manual acceptance.

Phase 7D.5B integrated manual acceptance is complete. Later Phase 7D.5C acceptance and Phase 7D.6 local closure are recorded below. Phase 7E query conversion was later tested and withdrawn as recorded in `PLANNED_FEATURES.md`. Remaining work includes Phase 7F Bangla PDF extraction and acceptance of the four retained PDF fixtures; LAN integration and physical acceptance; OCR and institutional deployment; and mapping provenance and distribution clearance. The worker deadline remains cooperative, the worker is not a complete operating-system sandbox, and legacy Bijoy ANSI query input and complete independent linguistic transcription remain unsupported or unresolved. Private fixtures and ignored evidence remain preserved.


## Phase 7D.5C student acceptance and 7D.6 gate

The student reports 20 consolidated Phase 7D.5C checks passed, including review and ingestion of a 512-group DOCX, 64 Advanced pages, cross-page and bulk selection, reversible conversion, canonical preview, search and reader, rejection of 513 groups without collection mutation, and graceful shutdown and port release. The browser showed a generic discovery failure for the rejected document. HTTP 413 is established by automated evidence, not independently by the screenshot. The student confirmed that the original groups-512.docx download SHA-256 matched after correcting the verification path. Earlier hash commands failed due to the working directory and protected test-directory traversal; they did not establish a content mismatch.

Phase 7D.5B contributed 78 student-reported passes and Phase 7D.5C contributed 20, for 98 total. The two earlier in-flight cancellation scenarios remain unexercised manually. Seven genuine Word documents and seven matching original SHA-256 comparisons were reported in Phase 7D.5B. These student reports remain distinct from automated checks.

Phase 7D.6 scoped local engineering closure is complete following the offline regression recorded below. Institutional deployment readiness remains pending.


## Phase 7D.6 offline regression and local closure

The established command `powershell.exe -NoProfile -File tests/RunFullRegression.ps1 -Offline` completed with native exit 0 in 77.09 seconds using a process-local PATH with one Node executable and LAN test address 192.168.0.107. Its 32 suite summaries total 1,042 passes, plus 14 tokenizer parity passes, for 1,056 reported passes, zero failures and three skips. The skips were Windows symlink creation checks lacking the required privilege. LAN HTTP ran and passed 26 checks. The runner reported managed processes exited and port 8080 free; the regression temporary directory was empty after the run. Google Drive was absent from the checked process list. Results are automated evidence and remain separate from the 98 student-reported checks.

An earlier run stopped after fresh compilation and Java suites because `RunHttpIntegrationTests.ps1` expected an obsolete startup usage string that omitted `--managed-bijoy-doc`. The server exited 1 and printed the correct current usage. The test now checks both the current usage and LAN usage. The complete runner was then rerun successfully. The established runner does not include every separate Bijoy-specific focused suite; the Phase 7D.5C focused results above remain distinct. Logs are retained under ignored `out/phase-7d-6-regression-resumed.log` and `out/phase-7d-6-regression-corrected.log`.

This is scoped local engineering closure. Institutional deployment requires the provisional Phase 9B capacity, reliability and usability work in `PLANNED_FEATURES.md`, including mapping provenance and distribution clearance. Phase 7E query conversion was later tested and withdrawn as recorded in `PLANNED_FEATURES.md`. Phase 7F Bangla PDF work, OCR and physical LAN acceptance remain future work.


## Phase 7E query decision

The student reports all 18 physical acceptance checks passed for the implemented legacy query conversion controls. Phase 7E.2A/2B and 7E.3A previously reported 193 and 219 automated passes respectively, with zero failures. The student subsequently chose the simpler Unicode search interface. The tested query implementation is preserved on local branch `archive/phase-7e-query-accepted`, commit `71b78a45886f73e72d2406ac336d135cdfa9a6ca`. Phase 7D code was restored at `9479cae6a591219ea87442f2809179bbffb5684f`, with 204 focused passes and six managed Bijoy document groups reported. The student also reports successful visual checks with Avro Unicode, Bijoy Unicode and English.

Document ingestion still converts explicitly selected legacy Bijoy into canonical Unicode and preserves original bytes. Search uses Unicode Bangla and English without encoding selectors. Direct legacy query conversion is archived and inactive. The restored full offline runner exited 0 in 79.63 seconds with 1,056 reported passes, zero failures and three Windows symlink privilege skips. Port 8080 was released and the regression temporary directory was empty. See `PLANNED_FEATURES.md` for the production-readiness backlog and scope of local closure.
