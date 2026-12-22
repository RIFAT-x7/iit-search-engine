# Phase 7D.5 usability follow-up and Phase 7D.6 upload queue

## Phase 7D.5 usability follow-up

The review checkbox comes before the upload action. Simple review explains that eligible groups start selected, font evidence cannot identify language on its own, and administrators should check the searchable preview before saving. Advanced review remains available for correcting the selection. Only the restricted mode advertises legacy DOC. The student previously reported 19 and 128 automatically selected groups, preservation of mixed Bangla and English, and wrapping of long unbroken text at the tested viewport. The original overflow issue was not reproduced.

The 413 response for candidate overflow carries `X-Bijoy-Candidate-Limit` with the actual group ceiling. The browser recognizes only the expected value for the selected format: 512 for DOCX and 256 for restricted DOC. Other 413 responses keep their resource-limit guidance. The current worker reports its candidate limit separately from extraction/output limits. A previously installed worker may still return a general extraction limit for that case. Build and pin the updated worker for restricted acceptance.

## Phase 7D.6 local upload queue

The picker accepts up to 25 files per selection, enough for a 20-file office batch with room for five more. A larger selection is rejected as a whole. Each file retains the existing 1 MiB limit. The browser holds File references and submits one at a time using the existing upload or Bijoy review operations. Each confirmed save publishes via the existing index and refreshes inventory before the next write. The per-file list reports outcomes and the summary counts completed entries. Choose a new selection to replace the displayed batch.

The checkbox applies to Word files only. A Word review pauses processing until a confirmed save or an explicit **Skip this file**. A selected conversion remains subject to the existing preview and confirmation workflow. The server checks for duplicates with the same filename rules for ordinary and reviewed additions, including case and Unicode equivalence. Confirmed collisions are skipped in a batch and cannot overwrite existing bytes. Correct rejected files and select them again to retry.

**Cancel remaining files** cancels waiting entries and lets a current request or review finish. Completed uploads remain in the inventory. Locking or leaving the page cancels the batch. Authorization loss, expired review, inability to verify release of a review, uncertain writes and inventory refresh failures stop further submissions. Before retrying an uncertain write, refresh the inventory and check the affected document, including its contents where necessary.

## Student-operated acceptance

Run from the repository root with Google Drive exited. Use the locally pinned Temurin JDK and verified dependency artifacts already retained for the restricted DOC worker.

```powershell
powershell.exe -NoProfile -File tests/StartIngestionQueueAcceptance.ps1
```

The launcher builds current source and the worker, creates a fresh ignored `out/phase-7d6-acceptance-*/` directory, prints the fixture paths and starts a foreground loopback server. Use `-PrepareOnly` to build fixtures without starting the server, or `-SmokeTest` to check startup and shutdown. Open `http://127.0.0.1:8080/admin.html` and paste the temporary clipboard token into the unlock field.

1. Select every file in `fixtures/batch-20`. Check the count, filenames and sizes. Remove a file, then reselect the full set and start. Verify the progress, final count, inventory, immediate search and an original download hash.
2. Select files from `fixtures/review`, including both Bijoy DOCX files and the TXT continuation file. Enable review and check Simple and Advanced. Verify one searchable preview and explicitly save, then skip another Word file and verify continuation. Repeat with the optional retained DOC fixtures when present.
3. After uploading the batch, select the files in `fixtures/rejected`. Enable review. Verify the prior filename is skipped, malformed PDF/file-size/unsupported-file errors are distinct, the DOCX candidate-limit message suggests splitting, and the valid recovery file uploads. The picker may require switching to all files to select the intentionally unsupported example.
4. Start a fresh batch and cancel the remaining files while an upload or review is current. Check which files were completed or cancelled. Verify replacement and deletion through the usual inventory actions. Stop with Ctrl+C and confirm port 8080 is released.

Model and HTTP results establish automated behavior. Native picker interaction, layout, keyboard operation and real browser timing remain student-operated acceptance. The [roadmap](../PLANNED_FEATURES.md) retains capacity, worker profiling, DOCX reliability, font inheritance, mapping provenance, OCR, physical LAN, deployment and presentation work.

## Automated evidence for this checkpoint

The full offline regression completed in 80.28 seconds with native exit 0. The 32 suite summaries counted 1,052 passes and tokenizer parity added 14, for 1,066 passes, zero failures and three Windows symlink privilege skips. The total includes 26 same-host LAN HTTP checks. The runner reported port 8080 free after shutdown and the regression temporary directory was empty. The first invocation exited 1 in setup because the executor supplied two Node paths. The completed run used one Node path and the existing LAN test address. The ignored run log is `out/phase-7d6-queue-regression-6518063358224c47b0e74f811bd3b81b.log`.

| Focused check | Passed | Failed | Skipped | Seconds | Native exit |
| --- | ---: | ---: | ---: | ---: | ---: |
| Admin browser model | 69 | 0 | 0 | 0.34 | 0 |
| Search browser model | 110 | 0 | 0 | 0.42 | 0 |
| Mixed Bijoy HTTP | 22 checks and 2 compound groups | 0 | 0 | 10.76 | 0 |
| Restricted DOC HTTP | 4 | 0 | 0 | 11.01 | 0 |
| Bijoy session, including genuine DOC | 24 | 0 | 0 | 15.70 | 0 |
| Managed DOCX | 6 groups | 0 | 0 | 14.03 | 0 |
| Managed restricted DOC | 6 groups | 0 | 0 | 23.44 | 0 |
| DOC worker font, protocol and candidate cap | 9 groups | 0 | 0 | 0.20 | 0 |
| Acceptance launcher build, fixture generation and smoke | 3 smoke checks | 0 | 0 | 38.79 | 0 |

Fresh application/test compilation took 10.94 seconds and the focused worker build took 9.23 seconds. Both exited 0, as did JavaScript syntax and Git whitespace checks. The restricted HTTP suite took a second invocation with the genuine pure DOC fixture because its existing preview test requires multiple groups and the mixed DOC fixture has one. Candidate overflow was exercised over HTTP for DOCX and at the actual worker candidate boundary for synthetic DOC runs. A genuine over-limit binary DOC was unavailable. The ordinary restricted DOC HTTP suite separately verified the pinned updated worker and original-file integrity.

The smoke-prepared fixture set is under `out/phase-7d6-acceptance-491c2505c7934898972d7d2251d3837d/fixtures/`. It contains 20 supported batch files, five review scenarios and six rejection/recovery scenarios. The launcher creates a fresh disposable collection each time. Student-operated acceptance is recorded below.

## Student-operated acceptance and final retest

The student reports successful pure and mixed Bijoy review including 128 automatically selected groups, and no reproduced overflow in long unbroken legacy and Unicode previews. The student reports a successful 20-file batch, review confirmation and skipping with continuation and re-upload, duplicate protection, invalid PDF and oversized-file rejection, DOCX candidate-limit feedback and subsequent upload, and cancellation of pending work while completed uploads and the current review were preserved. Immediate search, reader highlighting, original Bijoy DOC SHA-256 equality, replacement and deletion also passed. Additional documents added during acceptance explain inventory count changes. These are student-reported results.

A final UI correction replaces the lingering loading banner after the last reviewed file is skipped with the queue outcome, and uses plural upload and empty-selection wording. To retest, run the disposable launcher tests/StartIngestionQueueAcceptance.ps1, open the local address and unlock with the temporary clipboard token. Select fixtures/review/after-review.txt and fixtures/review/pure-bijoy.docx, enable Bijoy review, start upload, and skip the final Word review. Confirm the banner reports the uploaded and skipped counts with no spinner. Click Upload documents again with no selected files and check the plural message. Stop the foreground server with Ctrl+C. The student reports all four final retest checks passed: one uploaded and one skipped, completion without the stale spinner, plural upload wording, and plural empty-selection validation.

Final UI stabilization verification: admin browser model 70 passed, search browser model 110 passed, both zero failures and native exit 0 (0.35 s and 0.54 s). Fresh full offline regression exited 0 in 73.22 s with 1,067 passes, zero failures and three Windows symlink privilege skips, including 26 LAN HTTP checks. The runner compiled fresh classes and released port 8080. JavaScript syntax and git diff --check passed. The student subsequently reported the four final browser retest checks passed.\n
## Local milestone closure

Phase 7D.5 usability and Phase 7D.6 sequential upload are closed for local project acceptance. The automated regression and the student-operated browser checks above are separate evidence. Institutional deployment remains pending the capacity, reliability, provenance, OCR and physical LAN tasks in the roadmap. Phase 7E query encoding controls remain withdrawn and their recovery branch remains preserved.
