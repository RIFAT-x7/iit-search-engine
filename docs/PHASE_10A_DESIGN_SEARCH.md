# Phase 10A.1 shared design and search

This batch starts from the locally accepted Phase 9E checkpoint `aa546ed373998b7893a75b1167056f4002cd9d33` on `feature/phase-10a-design-search`. It consolidates the shared design and search work. The manager, reader and account pages receive the shared shell. The later manager, account workflow and preview redesigns retain their own acceptance gates.

The interface uses navy, warm gold and light document surfaces, with a serif search heading and a system font stack for the English interface and Bangla content. Shared CSS tokens cover surfaces, type, spacing, controls, focus, motion and shadows. The server registers `/ui.js` explicitly. This file provides shared navigation, safe status and notification rendering and a confirmation dialog. The delete action uses the shared confirmation, while account, CSRF and mutation checks remain in the existing controllers. Animated entrances respect the browser's reduced-motion preference. This batch ships a light palette. Converting all manager and reader states to dark surfaces requires a coordinated contrast review.

Search retains all six native mode choices and their exact values, the Boolean builder and raw GET fallback, category and applicable Top-K controls, server ordering and bounded cancellation behavior. Results separate filename, format, matched passage and original download. Query, filenames and excerpt containers support natural direction and wrapping. Search and download still use the selected authorized collection. The reader still opens canonical text and offers the original through the existing download route.

## Launch a disposable HTTPS fixture

Use a Windows terminal with JDK 25 and Node available. Build the classes and runtime classpath with the offline regression script. Select a private IPv4 address actually assigned to the test machine. Use a trusted private network and keep the fixture browser and fixture credentials local.

```powershell
$env:IIT_LAN_TEST_ADDRESS = '192.168.0.107' # Replace with your private IPv4 address.
$nodeBin = Split-Path (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
$env:Path = (@($nodeBin) + @($env:Path -split ';' | Where-Object {
    $_ -and -not (Test-Path -LiteralPath (Join-Path $_ 'node.exe') -PathType Leaf)
})) -join ';'
powershell.exe -NoProfile -File tests/RunFullRegression.ps1 -Offline
$runtime = (Get-Content target/runtime-classpath.txt -Raw).Trim()
java --enable-native-access=ALL-UNNAMED -cp "target/classes;target/test-classes;$runtime" DesignSearchAcceptance
```

Wait for `Design fixture ready`. The launcher reports the temporary issuer, fixture password file and the HTTPS URL. Trust only that fixture issuer for the duration of the test using the existing provisioning procedure. Use the exact reported HTTPS origin and sign in as `fixture-admin`. Close the fixture browser and remove the temporary issuer from the trust store when finished. Press Enter in the launcher to close the owned server and remove the disposable installation. [Trusted HTTPS provisioning](PHASE_9E_AUTH_FOUNDATION.md)

## Rendered verification

Headed Microsoft Edge rendered the actual application against a separate, fictional loopback installation at 1920, 1440, 1280 and 390 CSS pixels. The document did not overflow horizontally at those widths. Captures include the search workspace, results with long filenames and Bangla highlights, the reader, Manager and its delete confirmation. Escape canceled the dialog and restored focus to the triggering button. All three fixture originals retained their SHA-256 hashes. The first inspection showed the query field too low on narrow screens, so the revised form places it before the mode choices in visual and keyboard order.

At native 200% browser zoom in a disposable profile, Edge reported a 738 CSS pixel viewport and a 730 CSS pixel document width. The keyboard screenshot captured the visible skip-link focus indicator. The browser evidence covers one Windows host and includes representative screenshots in the local verification output.

The disposable authenticated HTTPS server also started, but the Windows session blocked temporary issuer provisioning for Edge. The headed captures therefore cover the separate loopback fixture. The HTTPS automated suite uses a trusted Java client and covers authenticated routes, asset delivery and denial. Headed HTTPS sign-in, account screens and role-aware navigation still require the student walkthrough.

## Automated verification

The final offline run passed 1,829 checks in 140.62 seconds and exited 0. There were zero failures and three Windows symlink privilege skips. The run retained the 1,810-check baseline and included 31 LAN checks, 89 HTTPS transport checks, 256 HTTPS authorization checks, 115 search browser-model checks, 46 highlighting checks, 76 Manager browser-model checks, 25 authentication browser-model checks and nine shared UI checks.

The search model now expects the visible “Matched passage” label, and the Manager model checks the shared Search navigation link where the previous markup offered a separate back link. All application assets and collection inputs matched before and after the run. The only snapshot difference was the new mixed Bangla highlighting test, which was added before the browser suites ran and appears as a pass in the full log. The three headed fixture originals also matched. The verification listeners, test processes, disposable installations and dedicated browser profiles were cleaned up.

## Student browser acceptance

| Check | Expected result |
| --- | --- |
| Layout at 1920, 1440, 1280 and about 390 CSS pixels, then 200% browser zoom | Header, mode labels and controls remain legible. Long names and passages wrap without horizontal page scrolling. |
| Keyboard, reduced motion and dialogs | Skip link reaches the main content. Tab and arrow keys reach controls and mode options. Focus stays visible. Escape cancels the delete confirmation and restores focus. Reduced-motion preference suppresses decorative movement. |
| Search modes | Try `data` in Keyword, `data science` in Exact Phrase, `data AND science` in Advanced, `librari` in Fuzzy, `libr` in Prefix, and `brar` in Substring. Check each mode and the applicable Top-K setting. Try an empty result and a search with `বাংলা`. |
| Results and reader | Open a long filename and a Bangla result. Check readable highlights, original download and a return to Search. |
| Session and navigation | Check sign-in, current-page indication and administrator links. If testing a disposable reader account, verify the Manager link stays hidden and direct Manager access remains denied. Sign out and use browser Back to confirm protected pages reauthorize. |

Student visual acceptance is pending. Physical multi-device LAN acceptance remains in Phase 10B.

## Account management and fixture cleanup correction

Student HTTPS acceptance exposed HTTP 415 when creating a reader: the browser supplied `application/x-www-form-urlencoded;charset=UTF-8` for a URLSearchParams body, while the account form parser accepts the media type without parameters or with a space before the charset parameter. Account mutations now explicitly send `application/x-www-form-urlencoded`, matching the existing login request and retaining server validation, session authorization, Origin and CSRF checks. The browser model constructs a Request and checks its effective content type for create, reset, enable, disable and role operations. The previous browser model returned success without checking the header, while the HTTPS tests supplied an explicit accepted content type.

Windows test fixture cleanup encountered read-only temporary directories. A disposable probe reproduced Java deletion failure for a read-only directory and succeeded after clearing that attribute; the source of the attribute was not established. A test-only helper closes the walk before deleting and clears DOS read-only attributes within owned fixture trees without following symbolic links. Cleanup errors remain failures. The authentication suite includes a read-only fixture cleanup check; production account and key protection is unchanged.

The local corrective run rebuilt successfully and passed 133 authentication, 89 HTTPS transport and 256 HTTPS authorization checks. It later stopped at the existing Google Drive gate. A separate authentication browser model passed 30 checks. A previously student-reported phrase-demo document HTTP transport error did not reproduce in three targeted local runs, each passing 70 checks; its cause remains unconfirmed. Subsequently the student reported a full offline regression completion with exit code 0 and port 8080 free. The student did not provide a final aggregate count; the three known Windows symlink privilege skips were reported in the preceding manual run.

The student reported that the six search modes, document reading, highlighting and original downloads passed in the earlier HTTPS fixture. Reader account creation and the reader workflow still require manual acceptance against a fresh fixture with this correction. Physical multi-device acceptance remains pending.

## Closeout verification

On 2026-12-29 a fresh offline regression rebuilt the project and exited 0 in 132.96 seconds. The complete local log is `out/phase10a-closeout-regression-20261229.log` (SHA-256 `a252a97411a4812871bc6e67513d413d966e0a98e737f139400d4a9a18e93513`). It reports 133 authentication foundation, 89 HTTPS transport, 256 HTTPS authorization and 30 authentication browser checks. The phrase-demo document suite passed 70/70, including the unsupported-method assertion. Three symlink checks were skipped because Windows denied symlink creation. No aggregate count is asserted for this run.

The earlier student-reported 69/70 phrase-demo failure was a request transport exception, with its underlying cause not captured. The subsequent student-reported full run exited 0; three targeted local runs and this fresh full run each passed that phrase-demo suite. This does not establish the earlier exception's cause. The student reported passing all six search modes, document reading, highlighting and original downloads in the earlier fixture. The reader account and reader workflow remain pending manual acceptance following the account form correction.

The earlier disposable installation and its identified current-user issuer trust entry were absent at verification. Ports 8080 and 4264 were free, matching test server processes were absent, and the regression temporary directory was empty. The 42-file collection snapshot matched the prior SHA-256 inventory. Physical multi-device LAN acceptance remains pending.
