param([string] $ResumeDirectory, [switch] $PrepareOnly)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'HttpRunnerSupport.ps1')
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).ProviderPath
if (Get-Process GoogleDriveFS,GoogleDrive -ErrorAction SilentlyContinue) {
    throw 'Exit Google Drive before compiling or starting the acceptance server.'
}
$jdk = Get-IitTestJdkHome
$runtime = (Get-Content -LiteralPath "$repo/target/runtime-classpath.txt" -Raw).Trim()
$dependencies = Resolve-HttpTestClassPath $repo $runtime

if ($ResumeDirectory) {
    $demo = (Resolve-Path -LiteralPath $ResumeDirectory).ProviderPath
    if ((Split-Path -Parent $demo) -ne (Join-Path $repo 'out') -or
        (Split-Path -Leaf $demo) -notmatch '^phase-9b-acceptance-[0-9a-f]{32}$' -or
        !(Test-Path -LiteralPath "$demo/.phase-9b-disposable" -PathType Leaf) -or
        ((Get-Item -LiteralPath $demo).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'ResumeDirectory must be an existing disposable Phase 9B directory from this launcher.'
    }
} else {
    $demo = Join-Path $repo ('out/phase-9b-acceptance-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path "$demo/data","$demo/tmp" | Out-Null
    Copy-Item -LiteralPath "$repo/web" -Destination "$demo/web" -Recurse
    $sources = @(Get-ChildItem -LiteralPath "$repo/src" -Filter '*.java' -Recurse -File | ForEach-Object FullName)
    $sources += "$repo/tests/PdfTextExtractorTests.java", "$repo/tests/PdfFidelityTests.java"
    & "$jdk/bin/javac.exe" '-J-XX:-UsePerfData' -encoding UTF-8 -cp $dependencies -d "$demo/classes" @sources
    if ($LASTEXITCODE -ne 0) { throw "Compilation failed (exit $LASTEXITCODE)." }
    & "$jdk/bin/java.exe" '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp "$demo/classes;$dependencies" PdfFidelityTests fixtures "$demo/fixtures"
    if ($LASTEXITCODE -ne 0) { throw "Fixture generation failed (exit $LASTEXITCODE)." }
    New-Item -ItemType File -Path "$demo/.phase-9b-disposable" | Out-Null
}

Write-Host "Disposable workspace: $demo"
Write-Host "Upload fixtures: $demo/fixtures"
$guide = "$repo/docs/PHASE_9B_BANGLA_PDF_FIDELITY.md"
Write-Host "UTF-8 acceptance guide: $guide"
$insideChecklist = $false
foreach ($line in Get-Content -LiteralPath $guide -Encoding UTF8) {
    if ($line -eq '## Student browser acceptance') {
        $insideChecklist = $true
    } elseif ($insideChecklist -and $line.StartsWith('## ')) {
        break
    } elseif ($insideChecklist -and $line -match '^[1-6]\. ') {
        Write-Host $line
    }
}
if ($PrepareOnly) { return }
Assert-FreePort
$previousToken = $env:IIT_SEARCH_ADMIN_TOKEN
$env:IIT_SEARCH_ADMIN_TOKEN = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
Write-Host "Disposable administrator token: $env:IIT_SEARCH_ADMIN_TOKEN"
Write-Host 'Open http://127.0.0.1:8080/admin.html to upload or replace. Search at http://127.0.0.1:8080/. Stop with Ctrl+C.'
Push-Location -LiteralPath $demo
try {
    & "$jdk/bin/java.exe" '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp "$demo/classes;$dependencies" SearchServer --managed-mixed
    if ($LASTEXITCODE -ne 0) { throw "Server exited with code $LASTEXITCODE." }
} finally {
    Pop-Location
    $env:IIT_SEARCH_ADMIN_TOKEN = $previousToken
    Assert-FreePort
    Write-Host 'Port 8080 is free.'
}
