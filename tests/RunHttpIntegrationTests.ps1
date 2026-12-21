# Compile first. Runs all three fixed collections on port 8080 and stops only its own servers.
param([string] $ClassPath = 'out\app')

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot 'HttpRunnerSupport.ps1')
$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).ProviderPath
if ((Get-Location).ProviderPath -ne $repoRoot) {
    throw 'Run fixed collection HTTP tests from the repository root.'
}
$javaPath = Join-Path (Get-IitTestJdkHome) 'bin\java.exe'
$resolvedClassPath = Resolve-HttpTestClassPath $repoRoot $ClassPath

function Start-TestProcess([string] $Arguments) {
    $info = [Diagnostics.ProcessStartInfo]::new()
    $info.FileName = $javaPath
    $info.Arguments = '-cp "' + $resolvedClassPath + '" SearchServer'
    if ($Arguments) { $info.Arguments += ' ' + $Arguments }
    $info.WorkingDirectory = $repoRoot
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $info
    if (-not $process.Start()) { throw 'Could not start test process' }
    return $process
}

function Stop-OwnedProcess($Process) {
    if (-not $Process.HasExited) {
        Read-OwnedIdentity $Process | Out-Null
        $Process.Kill()
        $Process.WaitForExit()
        Write-Host "Stopped verified owned server PID=$($Process.Id)"
    }
}

Assert-FreePort
foreach ($unsupported in @('--unknown', 'data', '--phrase-demo --phrase-demo', '--showcase --showcase', '--phrase-demo --showcase', '--showcase data/showcase')) {
    $process = Start-TestProcess $unsupported
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    try {
        if (-not $process.WaitForExit(5000)) { throw 'Unsupported startup arguments did not exit promptly' }
        $output = $stdout.GetAwaiter().GetResult()
        $errorText = $stderr.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 1 -or -not $errorText.Contains('Usage: SearchServer [--phrase-demo | --showcase | --managed | --managed-mixed | --managed-bijoy-doc]') -or
            -not $errorText.Contains('LAN usage: SearchServer --managed-lan <private-ipv4> <port>') -or $output.Contains('Listening')) {
            throw "Unsupported arguments were not rejected clearly: $unsupported"
        }
        Write-Host "PASS: Rejected startup arguments: $unsupported"
    } finally {
        Stop-OwnedProcess $process
        $process.Dispose()
    }
    Assert-FreePort
}

foreach ($collection in @('default', 'phrase-demo', 'showcase')) {
    Assert-FreePort
    $arguments = switch ($collection) { 'phrase-demo' { '--phrase-demo' } 'showcase' { '--showcase' } default { '' } }
    $process = Start-TestProcess $arguments
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    try {
        $identity = Read-OwnedIdentity $process
        Write-Host "Owned server PID=$($process.Id); executable=$($identity.ExecutablePath); command=$($identity.CommandLine)"
        $ready = $false
        for ($attempt = 0; $attempt -lt 50; $attempt++) {
            if ($process.HasExited) { throw 'Server exited during startup' }
            try {
                $request = [Net.HttpWebRequest]::Create('http://127.0.0.1:8080/health')
                $request.Proxy = $null
                $request.Timeout = 500
                $response = $request.GetResponse()
                $response.Dispose()
                $ready = $true
                break
            } catch { Start-Sleep -Milliseconds 100 }
        }
        if (-not $ready) { throw 'Server did not become ready' }
        $listeners = @(Get-NetTCPConnection -LocalPort 8080 -State Listen)
        if ($listeners.Count -ne 1 -or $listeners[0].OwningProcess -ne $process.Id -or
            $listeners[0].LocalAddress -ne '127.0.0.1') { throw 'Unexpected listener ownership or binding' }
        if ($collection -eq 'default') {
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tests\HttpSmokeTests.ps1
            if ($LASTEXITCODE -ne 0) { throw 'Original HTTP suite failed' }
        }
        if ($collection -ne 'showcase') {
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tests\PhraseHttpTests.ps1 -Collection $collection
            if ($LASTEXITCODE -ne 0) { throw "Phrase HTTP tests failed for $collection" }
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tests\BooleanHttpTests.ps1 -Collection $collection
            if ($LASTEXITCODE -ne 0) { throw "Boolean HTTP tests failed for $collection" }
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tests\TopKHttpTests.ps1 -Collection $collection
            if ($LASTEXITCODE -ne 0) { throw "Top-K HTTP tests failed for $collection" }
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tests\DocumentHttpTests.ps1 -Collection $collection
            if ($LASTEXITCODE -ne 0) { throw "Document HTTP tests failed for $collection" }
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tests\ReaderHttpTests.ps1 -Collection $collection
            if ($LASTEXITCODE -ne 0) { throw "Reader HTTP tests failed for $collection" }
        }
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tests\ShowcaseHttpTests.ps1 -Collection $collection
        if ($LASTEXITCODE -ne 0) { throw "Showcase HTTP tests failed for $collection" }
    } finally {
        Stop-OwnedProcess $process
        $output = $stdout.GetAwaiter().GetResult()
        $errorText = $stderr.GetAwaiter().GetResult()
        $process.Dispose()
        Write-Host $output
        if ($errorText) { Write-Host $errorText }
    }
    $folder = switch ($collection) { 'phrase-demo' { 'data/phrase_samples' } 'showcase' { 'data/showcase' } default { 'data' } }
    $count = switch ($collection) { 'phrase-demo' { 9 } 'showcase' { 25 } default { 6 } }
    if (-not $output.Contains("Collection: $folder`r`n") -or -not $output.Contains("Indexed $count documents.")) {
        throw 'Startup log does not identify the expected collection and document count'
    }
    Write-Host "PASS: $collection collection startup log and document count"
    Assert-FreePort
}
Write-Host 'PASS: All three server collections tested; owned processes stopped; port 8080 is free.'
