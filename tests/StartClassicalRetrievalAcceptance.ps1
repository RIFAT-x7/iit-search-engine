param([switch] $SmokeTest, [string] $TestClassPath)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'HttpRunnerSupport.ps1')
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).ProviderPath
if (Get-Process GoogleDriveFS,GoogleDrive -ErrorAction SilentlyContinue) {
    throw 'Exit Google Drive before compiling or testing.'
}
if ($TestClassPath -and -not $SmokeTest) { throw 'TestClassPath requires SmokeTest.' }
Assert-FreePort
$jdk = Get-IitTestJdkHome
$demo = Join-Path $repo ('out/phase-9a-acceptance-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$demo/data","$demo/tmp" | Out-Null
Copy-Item -Path "$repo/tests/fixtures/classical-retrieval/collection/*.txt" -Destination "$demo/data"
Copy-Item -LiteralPath "$repo/web" -Destination "$demo/web" -Recurse
$budgetTerms = (0..64 | ForEach-Object { "budget$_" }) -join ' '
Set-Content -LiteralPath "$demo/data/07-budget.txt" -Value $budgetTerms -Encoding Ascii

if ($TestClassPath) {
    $classpath = Resolve-HttpTestClassPath $repo $TestClassPath
} else {
    $runtime = (Get-Content -LiteralPath "$repo/target/runtime-classpath.txt" -Raw).Trim()
    $dependencies = Resolve-HttpTestClassPath $repo $runtime
    $sources = @(Get-ChildItem -LiteralPath "$repo/src" -Filter '*.java' -Recurse -File | ForEach-Object FullName)
    if ($SmokeTest) { $sources += "$repo/tests/ClassicalRetrievalHttpTests.java" }
    & "$jdk/bin/javac.exe" '-J-XX:-UsePerfData' -encoding UTF-8 -cp $dependencies -d "$demo/classes" @sources
    if ($LASTEXITCODE -ne 0) { throw "Compilation failed (exit $LASTEXITCODE)." }
    $classpath = "$demo/classes;$dependencies"
}

Write-Host "Disposable acceptance collection is $demo/data"
Write-Host 'Open http://127.0.0.1:8080/ for read-only acceptance. Stop with Ctrl+C.'
Push-Location -LiteralPath $demo
try {
    $entry = if ($SmokeTest) { 'ClassicalRetrievalHttpTests' } else { 'SearchServer' }
    & "$jdk/bin/java.exe" '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp $classpath $entry
    if ($LASTEXITCODE -ne 0) { throw "Java process failed (exit $LASTEXITCODE)." }
} finally {
    Pop-Location
    Assert-FreePort
    Write-Host 'Port 8080 is free.'
}
