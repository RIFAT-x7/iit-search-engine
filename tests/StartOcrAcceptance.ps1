param([string] $ResumeDirectory, [switch] $PrepareOnly, [switch] $Evaluate)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'HttpRunnerSupport.ps1')
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).ProviderPath
if (Get-Process GoogleDriveFS,GoogleDrive -ErrorAction SilentlyContinue) {
    throw 'Exit Google Drive before preparing or starting the server.'
}
$jdk = Get-IitTestJdkHome
$deps = (Get-Content -LiteralPath "$repo/target/runtime-classpath.txt" -Raw).Trim()
$deps = Resolve-HttpTestClassPath $repo $deps
if ($ResumeDirectory) {
    $demo = (Resolve-Path -LiteralPath $ResumeDirectory).ProviderPath
    if ((Split-Path -Parent $demo) -ne (Join-Path $repo 'out') -or
        (Split-Path -Leaf $demo) -notmatch '^phase-9c-acceptance-[0-9a-f]{32}$' -or
        !(Test-Path -LiteralPath "$demo/.phase-9c-disposable" -PathType Leaf) -or
        ((Get-Item -LiteralPath $demo).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'ResumeDirectory must be a disposable Phase 9C workspace created by this launcher.'
    }
} else {
    $demo = Join-Path $repo ('out/phase-9c-acceptance-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path "$demo/data","$demo/tmp" | Out-Null
    Copy-Item -LiteralPath "$repo/web" -Destination "$demo/web" -Recurse
    $sources = @(Get-ChildItem -LiteralPath "$repo/src" -Filter '*.java' -Recurse -File | ForEach-Object FullName)
    foreach ($file in 'PdfTextExtractorTests','PdfFidelityTests','OcrTests','OcrEvaluation') {
        $sources += "$repo/tests/$file.java"
    }
    & "$jdk/bin/javac.exe" '-J-XX:-UsePerfData' -encoding UTF-8 -cp $deps -d "$demo/classes" @sources
    if ($LASTEXITCODE) { throw "Compilation failed (exit $LASTEXITCODE)." }
    & "$jdk/bin/java.exe" '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp "$demo/classes;$deps" OcrEvaluation fixtures "$demo/fixtures"
    if ($LASTEXITCODE) { throw "Fixture generation failed (exit $LASTEXITCODE)." }
    New-Item -ItemType File -Path "$demo/.phase-9c-disposable" | Out-Null
}

Write-Host "Disposable workspace: $demo"
Write-Host "Fixtures and ground truth: $demo/fixtures"
Write-Host "Checklist: $repo/docs/PHASE_9C_OFFLINE_OCR.md"
& "$jdk/bin/java.exe" '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp "$demo/classes;$deps" OcrService
$probe = $LASTEXITCODE
if ($Evaluate) {
    & "$jdk/bin/java.exe" '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp "$demo/classes;$deps" OcrEvaluation evaluate "$demo/fixtures"
    if ($LASTEXITCODE) { throw "Real OCR evaluation did not complete (exit $LASTEXITCODE)." }
}
if ($PrepareOnly) {
    if ($probe) { Write-Warning 'Fixtures are ready. Configure OCR before starting acceptance.' }
    return
}
if ($probe) { throw "OCR dependency validation failed (exit $probe). See the Phase 9C setup guide." }
Write-Host 'Upload English, Bangla and bilingual images, then the scanned and mixed PDFs. Check phrases, reader labels and download hashes.'
Write-Host 'Check invalid, oversize, blank and legacy rejection. Replace, stop using Ctrl+C, resume, verify, delete and shut down.'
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
