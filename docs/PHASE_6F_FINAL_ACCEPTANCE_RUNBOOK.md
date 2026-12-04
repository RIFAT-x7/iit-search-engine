# Phase 6 final acceptance and demonstration

**IIT Search Engine · SPL-1 · Integrated application `f5d1d71f4964f171bbff0060b6a9772508edf422`**

Use the fictional Harbor Lantern collection in an isolated working directory.
The core demonstration is a proposed **3–5 minute** sequence after preparation.
A timed rehearsal has not been recorded. See the [Phase 6 learning manual](../learnings/05-phase6-multiformat-ingestion.md)
for source traces, algorithm explanations and viva preparation.

## Prepare a fresh demo from a checkout

Run from the repository root in Windows PowerShell. The
[Maven Wrapper](../.mvn/wrapper/maven-wrapper.properties) selects Maven 3.10.2.
The first build needs the Wrapper distribution, plugins and dependencies
cached or available from Maven Central. Add `-o` to `$mavenOptions` when
the selected cache is populated and an offline build is intended.

```powershell
$ErrorActionPreference = 'Stop'
$repo = (Get-Location).ProviderPath
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot'
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$javac = Join-Path $env:JAVA_HOME 'bin\javac.exe'
& $java -version
if ($LASTEXITCODE -ne 0) { throw 'Approved JDK is unavailable.' }

$cpFile = Join-Path $repo 'target\runtime-classpath.txt'
$cache = Join-Path $repo 'out\phase-6b0\maven-user'
$cacheSettings = Join-Path $cache 'settings.xml'
$mavenOptions = @('-B', '-ntp', '-C')
if ((Test-Path -LiteralPath $cacheSettings) -and
    (Test-Path -LiteralPath (Join-Path $cache 'repository'))) {
    $env:MAVEN_USER_HOME = $cache
    $mavenOptions += @('-s', $cacheSettings, "-Dmaven.repo.local=$cache\repository")
}
& .\mvnw.cmd @mavenOptions test-compile dependency:build-classpath '-DincludeScope=runtime' "-Dmdep.outputFile=$cpFile"
if ($LASTEXITCODE -ne 0) { throw 'Maven build failed.' }

$dependencies = (Get-Content -Raw -LiteralPath $cpFile).Trim()
$appCp = "$((Resolve-Path -LiteralPath (Join-Path $repo 'target\classes')).Path);$dependencies"
$testCp = "$((Resolve-Path -LiteralPath (Join-Path $repo 'target\test-classes')).Path);$appCp"
$demo = Join-Path $repo ('out\phase-6f-demo-' + [guid]::NewGuid().ToString('N'))
foreach ($folder in @($demo, "$demo\data", "$demo\fixtures", "$demo\downloads", "$demo\tmp")) {
    New-Item -ItemType Directory -Path $folder | Out-Null
}
Copy-Item -LiteralPath (Join-Path $repo 'web') -Destination $demo -Recurse
$demo
```

This gives the demo its own working directory, assets and data. Keep the
same `$demo` value when restarting. Use only fictional files in the demo.

### Recreate the fictional inputs

The acceptance workspace already has the seven originals. This generator
recreates them in any matching checkout. It uses the
[PDF fixture technique](../tests/PdfTextExtractorTests.java) with a fixed
document ID and the [DOCX fixture helper](../tests/DocxTextExtractorTests.java).
It writes into the new demo workspace.

```powershell
@'
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

final class Phase6DemoFixtures {
    private static byte[] pdf(String text) throws Exception {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream();
             var fontData = PDDocument.class.getResourceAsStream(
                     "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            document.setDocumentId(6L);
            var font = PDType0Font.load(document, fontData);
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(font, 12);
                stream.newLineAtOffset(48, 740);
                stream.showText(text);
                stream.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Files.writeString(root.resolve("lantern-notice.txt"),
                "Harbor lantern meeting. Copperleaf lantern lantern. Caf\u00e9 opens at dusk.\n",
                StandardCharsets.UTF_8);
        Files.write(root.resolve("pier-map.pdf"), pdf("Harbor lantern chart. Glasswake marks the pier."));
        Files.write(root.resolve("watch-notes.docx"), DocxTextExtractorTests.documentWithText(
                "Lantern watch beside the harbor. Moonquill keeps notes."));
        Files.writeString(root.resolve("revised-notice.txt"),
                "Harbor lantern meeting moved. Brasspetal posts the update.\n", StandardCharsets.UTF_8);
        Files.write(root.resolve("revised-map.pdf"), pdf("Harbor lantern chart revised. Silverwake marks the cove."));
        Files.write(root.resolve("revised-notes.docx"), DocxTextExtractorTests.documentWithText(
                "Lantern watch returns to the harbor. Starquill keeps notes."));
        Files.writeString(root.resolve("unlisted-format.xyz"),
                "Harmless fictional acceptance fixture.\n", StandardCharsets.UTF_8);
    }
}
'@ | Set-Content -Encoding ASCII -LiteralPath "$demo\Phase6DemoFixtures.java"

& $javac '-J-XX:-UsePerfData' -cp $testCp -d $demo "$demo\Phase6DemoFixtures.java"
if ($LASTEXITCODE -ne 0) { throw 'Fixture compilation failed.' }
& $java '-XX:-UsePerfData' -cp "$demo;$testCp" Phase6DemoFixtures "$demo\fixtures"
if ($LASTEXITCODE -ne 0) { throw 'Fixture generation failed.' }
Get-ChildItem -LiteralPath "$demo\fixtures" -File | Get-FileHash -Algorithm SHA256
```

| File | Bytes | Accepted SHA-256 |
| --- | ---: | --- |
| `lantern-notice.txt` | 73 | `b49b95f0355b627accf841fe6ba4447a6f075114b8fa749100d2dacec2d755cd` |
| `pier-map.pdf` | 7372 | `6ffa6afe4fb1ad97b381d0a60c3c5c5ee5ba0891535c05024a1e8dc8cbf9a389` |
| `watch-notes.docx` | 918 | `1daccd1b2232a3309aa62a49998ee2e8ec0b61b1cfbf3d8e42bffccc0dd72d84` |
| `revised-notice.txt` | 59 | `e6a4e137986e745c71156d57a79e0635ffd4c44000218957dcf3a6954a9b847c` |
| `revised-map.pdf` | 7621 | `87e589364b56bfe83c53289aed25185f713b96cc6c631b913a6a5f6f1b5d33bf` |
| `revised-notes.docx` | 920 | `c06a2984c582498723c9a171f00149218988e816a1b0dd4514f9c3b64d77a6d8` |
| `unlisted-format.xyz` | 39 | `d2ba3fb6889e4727f17a29adcff012747b5f227a23d0a837cbae0d5165ed5407` |

Verified canonical text matched the generator's input strings for the six
supported files, including the final LF in each TXT. The `.xyz` file is a
harmless unsupported input.

## Start and stop

Run this block in the same PowerShell console. Repeat it to restart with the
same collection. In a new console restore the exact `$demo`, `$java` and
`$appCp` values first.

```powershell
function Get-Phase6Listeners {
    [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
        Where-Object { $_.Port -eq 8080 }
}

if (Get-Phase6Listeners) { throw 'Port 8080 is occupied.' }
$bytes = New-Object byte[] 32
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
$env:IIT_SEARCH_ADMIN_TOKEN = [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
[Array]::Clear($bytes, 0, $bytes.Length)

Push-Location -LiteralPath $demo
try {
    Set-Clipboard -Value $env:IIT_SEARCH_ADMIN_TOKEN
    & $java '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo\tmp" -cp $appCp SearchServer --managed-mixed
} finally {
    if ((Get-Clipboard -Raw -ErrorAction SilentlyContinue) -ceq $env:IIT_SEARCH_ADMIN_TOKEN) {
        Set-Clipboard -Value 'Phase 6 demonstration'
    }
    Remove-Item Env:\IIT_SEARCH_ADMIN_TOKEN -ErrorAction SilentlyContinue
    Pop-Location
}
```

Open `http://127.0.0.1:8080/` in Edge after the server reports it is listening.
Open **Document Manager**, paste the disposable token in the password field,
and unlock. Use a trusted desktop with clipboard history and sync disabled.
Replace the clipboard text after pasting, for example with
`Set-Clipboard -Value 'Phase 6 demonstration'` in a second PowerShell console.
Keep the token out of logs, screenshots, repository files and commands.

Wait for writes to finish and lock the manager. Press **Ctrl+C** in the owning
console, then run:

```powershell
if (Get-Phase6Listeners) { throw 'Port 8080 still has a listener.' }
'Port 8080 is free.'
```

If the port remains occupied after a short wait, identify the listener by PID and
executable before taking action. Never terminate an unrelated process.

| `SearchServer` argument | Working-directory collection | Browser access |
| --- | --- | --- |
| None | Immediate TXT in `data/` | Read/search |
| `--phrase-demo` | TXT in `data/phrase_samples/` | Read/search |
| `--showcase` | TXT in `data/showcase/` | Read/search |
| `--managed` | `data/managed/`, UTF-8 TXT | Public read/search and bearer-protected writes |
| `--managed-mixed` | `data/managed-mixed/`, TXT/PDF/DOCX | Public read/search and bearer-protected writes |

The fixed modes use the checkout's fictional data. Server startup chooses the
collection. [General launch instructions](../README.md#build-run-and-test)

## Proposed 3–5 minute demonstration

| Target time | Action |
| --- | --- |
| 0:00–0:50 | Show the mixed mode label. Unlock Document Manager, then use the Windows picker to upload `lantern-notice.txt`, `pier-map.pdf` and `watch-notes.docx`. Show the format labels. |
| 0:50–1:40 | Search `lantern`, show the three highlighted previews, then switch to Top 1. If time permits, show the `harbor lantern` phrase. |
| 1:40–2:30 | Open the PDF and DOCX extracted-text readers. Download the PDF original and compare its hash with the fixture. Show the TXT raw-text link if requested. |
| 2:30–3:20 | Replace `pier-map.pdf` with `revised-map.pdf`. Search `silverwake` and `glasswake`. The managed filename stays the same. |
| 3:20–4:20 | Explain PDFBox and POI extraction, then the custom frequency/positional indexes, TF-IDF, phrase alignment, Boolean sets and Top-K heap. Finish by locking administration. |

For the upload-to-search example, search `glasswake` immediately after the
PDF upload. It should return `pier-map.pdf`. The server sends success after
publishing the verified generation. The PDF and DOCX readers say
**PDF · Extracted text** and **DOCX · Extracted text**. TXT offers
**View Raw Text**. All three offer **Download Original**.

| Mode and query | Expected result |
| --- | --- |
| Keyword `lantern`, All results | `lantern-notice.txt`, `pier-map.pdf`, `watch-notes.docx` in order |
| Exact Phrase `harbor lantern` | `lantern-notice.txt`, `pier-map.pdf` |
| Advanced Search `lantern AND glasswake OR lantern AND moonquill` | `pier-map.pdf`, `watch-notes.docx` |
| Keyword `lantern`, Top 1 | `lantern-notice.txt` |
| Keyword `silverwake` after replacement | `pier-map.pdf` |
| Keyword `glasswake` after replacement | Zero |
| Keyword `moonquill` after DOCX deletion | Zero |
| Keyword `silverwake` after restart | `pier-map.pdf` with revised canonical text |

In Advanced Search put `lantern` and `glasswake` in the first AND group.
Select **Add OR Group**, then put `lantern` and `moonquill` in the second group.

### Optional extended checks

- Download all three originals before replacement or deletion. If Edge
  downloads elsewhere, copy the actual newly downloaded files from its
  Downloads view into the demo `downloads` directory under the exact names.
  Compare in a second PowerShell window after setting `$demo` to the same path:

  ```powershell
  foreach ($name in @('lantern-notice.txt', 'pier-map.pdf', 'watch-notes.docx')) {
      $expected = (Get-FileHash -Algorithm SHA256 -LiteralPath "$demo\fixtures\$name").Hash
      $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath "$demo\downloads\$name").Hash
      if ($actual -cne $expected) { throw "Original hash mismatch for $name" }
      "PASS $name $actual"
  }
  ```

- Try replacing the PDF with `revised-notes.docx` and uploading
  `unlisted-format.xyz`. If the picker lets you select the file, browser
  validation should reject submission. Record where each attempt was
  blocked. Then delete `watch-notes.docx` and verify inventory and search.
- Stop and verify port release. Restart in the same workspace with a fresh
  token. Confirm `silverwake` and the original TXT remain searchable. Explain
  that startup rebuilds from retained originals. Public search after restart
  works without unlocking. Stop again and verify port release.
- Show `DocumentStore.change()` and `SearchEngine.searchTopK()`. Explain
  exact-byte checks, canonical text reuse, generation publication and the
  difference between heap retention and a full insertion sort.

### Troubleshooting

| Symptom | Check |
| --- | --- |
| Port already in use | Identify the listener and leave unrelated processes alone. |
| Startup fails | Check the JDK, Maven classpath, working-directory assets, token and visible collection files. |
| Unlock fails | Use the current server's token at exactly `127.0.0.1:8080`. |
| Search shows stale results | Run the query again after a confirmed write. For an uncertain mutation, refresh the inventory and check affected content before acknowledging or retrying. |
| Original hash differs | Check the actual fresh download and whether the PDF had already been replaced. Compare against the corresponding fixture. |
| File is rejected | Check the extension, size, UTF-8 validity for TXT, text layer and restrictions for PDF, or the supported package profile for DOCX. |

## Acceptance evidence

| Execution | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| Fresh Phase 6F full offline application regression | 975 | 0 | 3 |
| Retained Phase 6E headless Microsoft Edge smoke | 7 | 0 | 0 |
| Historical Phase 6C.3 isolated legacy DOC adapter | 24 | 0 | 0 |
| Student-operated Phase 6F headed Microsoft Edge | 17 | 0 | 0 |

The fresh command was `powershell.exe -NoProfile -File tests/RunFullRegression.ps1 -Offline`
in an owned checkout at the integrated checkpoint. It exited **0** after
**62.73 seconds**, with 971 suite-reported passes and four managed-startup
passes. Windows skipped symlink checks in `IndexedDocumentTests`,
`ManagedDocumentTests` and `MixedManagedDocumentTests` because symlink
creation privilege was unavailable. The run emitted a Log4j missing-provider
diagnostic. The environment was Eclipse Temurin **25.0.5.1+2 LTS**, Maven Wrapper
**3.3.4**, Maven **3.10.2**, Windows PowerShell **5.1.26100.9818** and Node.js
**24.13.0**. All 17 runtime JAR sizes and SHA-256 hashes matched the approved
inventory. The historical headless and DOC results are retained executions.
No suites were repeated for the documentation edits.

### Student-operated acceptance

The student explicitly confirmed all 17 checks in headed Edge. The handoff
describes screenshots of the unlocked mixed-format manager, the three originals
and format labels, the correctly ordered `lantern` results and highlighted
canonical previews across TXT, PDF and DOCX. The remaining checks are
student-reported observations. Exact session time and Edge version were unrecorded.

| # | Check | Student result |
| ---: | --- | --- |
| 01 | Mixed-mode Midnight Scholar search page | PASS |
| 02 | Document Manager unlock | PASS |
| 03 | TXT, PDF and DOCX uploads via native Windows picker | PASS |
| 04 | Inventory names and supported-format labels | PASS |
| 05 | Keyword, phrase, Boolean and Top 1 expected results | PASS |
| 06 | Canonical previews and matching-token highlights in all formats | PASS |
| 07 | PDF and DOCX reader labels and text | PASS |
| 08 | TXT raw-text access and three original downloads | PASS |
| 09 | SHA-256 matches for all three original downloads | PASS |
| 10 | PDF replacement from a different local basename | PASS |
| 11 | `silverwake` found and `glasswake` gone after replacement | PASS |
| 12 | Cross-format replacement and unsupported upload rejected | PASS |
| 13 | DOCX deletion reflected in inventory and search | PASS |
| 14 | Lock made administrative controls unavailable | PASS |
| 15 | Foreground stop and restart in the same workspace | PASS |
| 16 | Existing documents and `silverwake` search persisted | PASS |
| 17 | Final shutdown and port release | PASS |

Read-only corroboration matched the seven fixture hashes and sizes and all
three download SHA-256 values. The retained collection contained the original
TXT and `pier-map.pdf` with the exact `revised-map.pdf` bytes. The DOCX was
absent. Port 8080 was free at review time. These retained facts corroborate
the student's report independently of the browser session.

## Limits to state during the demonstration

- Normal ingestion covers UTF-8 TXT, supported machine-readable PDF and
  supported DOCX. Extraction can change layout and reading order. OCR and
  Bangla-aware or full Unicode-aware retrieval are outside scope.
- The restricted legacy DOC adapter is an isolated experiment. Its JVM is
  not an OS sandbox. Parser limits do not establish comprehensive safety for
  hostile documents.
- Managed writes rebuild the complete index. Atomic file moves and in-memory
  publication are separate, so the system has no crash-atomic transaction.
  Separate HTTP requests can see different complete generations.
- The application is a localhost academic prototype. Production deployment
  would need TLS, access controls, authorized inputs and operational testing.
