param([switch] $PrepareOnly, [switch] $SmokeTest, [switch] $CapacityFixtures, [switch] $OperationalFixtures)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'HttpRunnerSupport.ps1')
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (Get-Process GoogleDriveFS,GoogleDrive -ErrorAction SilentlyContinue) {
    throw 'Exit Google Drive before preparing the disposable acceptance collection.'
}
$jdk = Get-IitTestJdkHome
$java = Join-Path $jdk 'bin/java.exe'
$runtime = (Get-Content (Join-Path $repo 'target/runtime-classpath.txt') -Raw).Trim()
$dependencies = Join-Path $repo 'out/phase-7c-real-acceptance/phase-7c-18c/worker/doc-worker/lib'
$demo = Join-Path $repo ('out/phase-7d6-acceptance-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory "$demo/data","$demo/stage","$demo/tmp" | Out-Null
Copy-Item -LiteralPath "$repo/web" -Destination "$demo/web" -Recurse

& python "$repo/legacy-doc-worker/build_worker.py" --artifacts $dependencies --java-home $jdk --output "$demo/worker"
if ($LASTEXITCODE -ne 0) { throw "Worker build failed (exit $LASTEXITCODE)." }
$sources = @(Get-ChildItem "$repo/src","$repo/tests" -Filter '*.java' -Recurse -File | ForEach-Object FullName)
& "$jdk/bin/javac.exe" '-J-XX:-UsePerfData' -encoding UTF-8 -cp $runtime -d "$demo/classes" @sources
if ($LASTEXITCODE -ne 0) { throw "Compilation failed (exit $LASTEXITCODE)." }
$classpath = "$demo/classes;$runtime"
& $java '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp $classpath IngestionQueueAcceptance "$demo/fixtures"
if ($LASTEXITCODE -ne 0) { throw "Fixture generation failed (exit $LASTEXITCODE)." }

$privateFixtures = Join-Path $repo 'out/phase-7c-real-acceptance/documents'
foreach ($name in 'Bijoy Bangla.doc', 'Unicode Bangla + Bijoy Bangla + English.doc') {
    $source = Join-Path $privateFixtures $name
    if (Test-Path -LiteralPath $source -PathType Leaf) {
        Copy-Item -LiteralPath $source -Destination "$demo/fixtures/review"
    } else { Write-Warning "Optional local DOC fixture missing: $name" }
}
if ($CapacityFixtures -or $OperationalFixtures) {
    & $java '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp $classpath Phase7fCapacityTests fixtures "$demo/fixtures/capacity"
    if ($LASTEXITCODE -ne 0) { throw "Capacity fixture generation failed (exit $LASTEXITCODE)." }
    Write-Host "Capacity fixtures: $demo/fixtures/capacity"
}
if ($OperationalFixtures) {
    & $java '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp $classpath Phase7gOperationalTests "$demo/data/managed-bijoy-doc" 249 fixtures
    if ($LASTEXITCODE -ne 0) { throw "Operational collection generation failed (exit $LASTEXITCODE)." }
    Write-Host 'Disposable collection seeded with 249 documents.'
}
Write-Host "Disposable acceptance directory: $demo"
Write-Host "Fixture folders: $demo/fixtures/batch-20, $demo/fixtures/review and $demo/fixtures/rejected"
if ($PrepareOnly -and -not $SmokeTest) { return }

Assert-FreePort
$pins = Get-Content "$demo/worker/worker-build.json" -Raw | ConvertFrom-Json
$settings = @{
    IIT_DOC_WORKER_INSTALL = "$demo/worker/doc-worker"
    IIT_DOC_WORKER_STAGING = "$demo/stage"
    IIT_DOC_WORKER_JAVA = $java
    IIT_DOC_WORKER_JAVA_SIZE = [string]$pins.java_size
    IIT_DOC_WORKER_JAVA_SHA256 = $pins.java_sha256
    IIT_DOC_WORKER_MANIFEST_SHA256 = $pins.manifest_sha256
    IIT_SEARCH_ADMIN_TOKEN = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
}
$previous = @{}
Push-Location -LiteralPath $demo
try {
    foreach ($name in $settings.Keys) {
        $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        [Environment]::SetEnvironmentVariable($name, $settings[$name], 'Process')
    }
    if ($SmokeTest) {
        & $java '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp $classpath IngestionQueueAcceptance --smoke
        if ($LASTEXITCODE -ne 0) { throw "Startup smoke failed (exit $LASTEXITCODE)." }
        Assert-FreePort
        Write-Host 'Port 8080 is free after smoke-test shutdown.'
    } else {
        Set-Clipboard -Value $env:IIT_SEARCH_ADMIN_TOKEN
        Write-Host 'Token copied to the clipboard. Open http://127.0.0.1:8080/admin.html after startup. Stop with Ctrl+C.'
        & $java '-XX:-UsePerfData' "-Djava.io.tmpdir=$demo/tmp" -cp $classpath SearchServer --managed-bijoy-doc
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
} finally {
    Pop-Location
    foreach ($name in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process')
    }
}
