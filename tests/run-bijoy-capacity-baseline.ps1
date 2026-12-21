param(
    [string]$Jdk = 'C:/Program Files/Eclipse Adoptium/jdk-25.0.5.10002-hotspot',
    [string]$DocControl,
    [string]$WorkerInstall
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (Get-Process GoogleDriveFS -ErrorAction SilentlyContinue) { throw 'Exit Google Drive before running.' }
if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains 8080) {
    throw 'Port 8080 is occupied.'
}
if ([bool]$DocControl -ne [bool]$WorkerInstall) { throw 'Supply both DOC control and worker install, or neither.' }
$runtime = (Get-Content "$repo/target/runtime-classpath.txt" -Raw).Trim()
$java = (Resolve-Path "$Jdk/bin/java.exe").Path
$run = Join-Path $repo ('out/phase-7d-5c/run-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory "$run/classes" | Out-Null
Write-Host "Evidence directory: $run"
$sources = @(Get-ChildItem "$repo/src" -Recurse -Filter '*.java' -File | ForEach-Object FullName)
$sources += "$repo/tests/DocxTextExtractorTests.java", "$repo/tests/BijoyCapacityBaseline.java"
& "$Jdk/bin/javac.exe" -encoding UTF-8 -cp $runtime -d "$run/classes" @sources
if ($LASTEXITCODE -ne 0) { throw "javac exited $LASTEXITCODE" }
Write-Host 'javac exit 0'

function Invoke-Baseline([string]$name, [hashtable]$settings, [string]$fixture = '') {
    $work = Join-Path $run $name
    New-Item -ItemType Directory "$work/tmp", "$work/stage", "$work/data" | Out-Null
    Copy-Item -LiteralPath "$repo/web" -Destination "$work/web" -Recurse
    $settings.IIT_SEARCH_ADMIN_TOKEN = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
    $previous = @{}
    try {
        foreach ($key in $settings.Keys) {
            $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
            [Environment]::SetEnvironmentVariable($key, $settings[$key], 'Process')
        }
        $arguments = @('-Xms32m', '-Xmx512m', '-XX:-UsePerfData', ('"-Djava.io.tmpdir=' + "$work\tmp" + '"'),
            '-cp', ('"' + "$run/classes;$runtime" + '"'), 'BijoyCapacityBaseline')
        if ($fixture) { $arguments += ('"' + $fixture + '"') }
        $process = Start-Process -FilePath $java -WorkingDirectory $work -ArgumentList $arguments -PassThru `
            -WindowStyle Hidden -RedirectStandardOutput "$work/baseline.log" -RedirectStandardError "$work/errors.log"
        # Keep the native handle open so Windows PowerShell can recover the exit code.
        $null = $process.Handle
        if (!$process.WaitForExit(240000)) {
            Stop-Process -Id $process.Id -ErrorAction SilentlyContinue
            throw "$name baseline exceeded 240 seconds. Only its launcher JVM was stopped."
        }
        Get-Content "$work/baseline.log"
        Get-Content "$work/errors.log"
        Write-Host "$name native exit $($process.ExitCode)"
        if ($process.ExitCode -ne 0) { throw "$name baseline failed." }
        if (Get-ChildItem "$work/stage" -Force) { throw "$name worker staging is not empty." }
        if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains 8080) {
            throw 'Port 8080 still has a listener after baseline shutdown.'
        }
    } finally {
        foreach ($key in $previous.Keys) {
            [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
        }
    }
}

Invoke-Baseline 'docx' @{}
if ($DocControl) {
    $worker = (Resolve-Path -LiteralPath $WorkerInstall).Path
    $pins = Get-Content (Join-Path (Split-Path $worker) 'worker-build.json') -Raw | ConvertFrom-Json
    Invoke-Baseline 'doc' @{
        IIT_DOC_WORKER_INSTALL = $worker
        IIT_DOC_WORKER_STAGING = "$run/doc/stage"
        IIT_DOC_WORKER_JAVA = $java
        IIT_DOC_WORKER_JAVA_SIZE = [string]$pins.java_size
        IIT_DOC_WORKER_JAVA_SHA256 = $pins.java_sha256
        IIT_DOC_WORKER_MANIFEST_SHA256 = $pins.manifest_sha256
    } (Resolve-Path -LiteralPath $DocControl).Path
}
