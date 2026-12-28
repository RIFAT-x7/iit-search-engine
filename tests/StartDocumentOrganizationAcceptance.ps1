param([string] $ResumeDirectory, [switch] $PrepareOnly)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'HttpRunnerSupport.ps1')
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).ProviderPath
if (Get-Process GoogleDriveFS,GoogleDrive -ErrorAction SilentlyContinue) {
    throw 'Exit Google Drive before preparing or starting the server.'
}
$outDir = Join-Path $repo 'out'
New-Item -ItemType Directory -Path $outDir -Force | Out-Null
if ((Get-Item -LiteralPath $outDir).Attributes -band [IO.FileAttributes]::ReparsePoint) {
    throw 'The repository output directory must be local.'
}
$jdk = Get-IitTestJdkHome
$deps = Resolve-HttpTestClassPath $repo (Get-Content -LiteralPath "$repo/target/runtime-classpath.txt" -Raw).Trim()
if ($ResumeDirectory) {
    $demo = (Resolve-Path -LiteralPath $ResumeDirectory).ProviderPath
    if ((Split-Path -Parent $demo) -ne $outDir -or
        (Split-Path -Leaf $demo) -notmatch '^phase-9d-acceptance-[0-9a-f]{32}$' -or
        !(Test-Path -LiteralPath "$demo/.phase-9d-disposable" -PathType Leaf)) {
        throw 'ResumeDirectory must be a disposable Phase 9D directory created by this launcher.'
    }
    foreach ($path in @($demo, "$demo/data", "$demo/data/managed-mixed", "$demo/tmp")) {
        if ((Get-Item -LiteralPath $path).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw 'The disposable collection and temporary directories must be local.'
        }
    }
} else {
    $demo = Join-Path $outDir ('phase-9d-acceptance-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path "$demo/data/managed-mixed","$demo/tmp","$demo/fixtures" | Out-Null
    Copy-Item -LiteralPath "$repo/web" -Destination "$demo/web" -Recurse
    $sources = @(Get-ChildItem -LiteralPath "$repo/src" -Filter '*.java' -Recurse -File | ForEach-Object FullName)
    foreach ($file in 'PdfTextExtractorTests','PdfFidelityTests','OcrTests','OcrEvaluation') {
        $sources += "$repo/tests/$file.java"
    }
    & "$jdk/bin/javac.exe" '-J-XX:-UsePerfData' -encoding UTF-8 -cp $deps -d "$demo/classes" @sources
    if ($LASTEXITCODE) { throw "Compilation failed (exit $LASTEXITCODE)." }
    Get-ChildItem -LiteralPath "$PSScriptRoot/fixtures/document-organization" -Filter '*.txt' -File |
        Copy-Item -Destination "$demo/fixtures"
    Get-ChildItem -LiteralPath "$demo/fixtures" -Filter '0*.txt' -File |
        Copy-Item -Destination "$demo/data/managed-mixed"
    & "$jdk/bin/java.exe" '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp "$demo/classes;$deps" OcrEvaluation fixtures "$demo/fixtures/ocr"
    if ($LASTEXITCODE) { throw "Fixture generation failed (exit $LASTEXITCODE)." }
    New-Item -ItemType File -Path "$demo/.phase-9d-disposable" | Out-Null
}

Write-Host "Disposable workspace: $demo"
Write-Host "Managed originals: $demo/data/managed-mixed"
Write-Host "Checklist: $repo/docs/PHASE_9D_DOCUMENT_ORGANIZATION.md"
Write-Host 'Assign 01-harbor.txt to Notices and 02-reading.txt to Library. Leave 03-notice.txt Uncategorized.'
Write-Host 'Keyword harbor with Top 1 gives 01-harbor.txt globally and 02-reading.txt in Library.'
Write-Host 'Library queries: Keyword harbor; Phrase harbor lantern; Boolean harbor AND lantern; Fuzzy harbr; Prefix har; Substring arb.'
Write-Host 'Each should return 02-reading.txt only before rename. Rename it to 02-library.txt and repeat.'
Write-Host "Replacement: $demo/fixtures/replacement.txt"
Write-Host "Optional native PDF: $demo/fixtures/ocr/native-control.pdf"
Write-Host "Optional bilingual OCR image: $demo/fixtures/ocr/bilingual.png (configure Phase 9C OCR before upload)"
Write-Host "Original 02-reading.txt SHA-256: $((Get-FileHash -LiteralPath "$demo/fixtures/02-reading.txt").Hash)"
Write-Host "Resume using -ResumeDirectory '$demo'."
if ($PrepareOnly) { return }

Assert-FreePort
$previousToken = $env:IIT_SEARCH_ADMIN_TOKEN
$env:IIT_SEARCH_ADMIN_TOKEN = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
Write-Host "Disposable administrator token: $env:IIT_SEARCH_ADMIN_TOKEN"
Write-Host 'Administration http://127.0.0.1:8080/admin.html. Search http://127.0.0.1:8080/. Stop using Ctrl+C.'
Push-Location -LiteralPath $demo
try {
    & "$jdk/bin/java.exe" '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp "$demo/classes;$deps" SearchServer --managed-mixed
    if ($LASTEXITCODE) { throw "Server exited with code $LASTEXITCODE." }
} finally {
    Pop-Location
    $env:IIT_SEARCH_ADMIN_TOKEN = $previousToken
    Assert-FreePort
    Write-Host 'Port 8080 is free.'
}
