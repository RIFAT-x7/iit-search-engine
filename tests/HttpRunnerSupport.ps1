function Get-IitTestJdkHome {
    if ($env:IIT_TEST_JAVA_HOME) {
        return (Resolve-Path -LiteralPath $env:IIT_TEST_JAVA_HOME -ErrorAction Stop).ProviderPath
    }
    $adoptium = Join-Path $env:ProgramFiles 'Eclipse Adoptium'
    foreach ($directory in 'jdk-25.0.5.10002-hotspot', 'jdk-25.0.3.9-hotspot') {
        $candidate = Join-Path $adoptium $directory
        if ((Test-Path -LiteralPath (Join-Path $candidate 'bin\java.exe') -PathType Leaf) -and
            (Test-Path -LiteralPath (Join-Path $candidate 'bin\javac.exe') -PathType Leaf)) {
            return (Resolve-Path -LiteralPath $candidate).ProviderPath
        }
    }
    throw 'Set IIT_TEST_JAVA_HOME for this test run to the approved Temurin 25 JDK directory.'
}

function Resolve-HttpTestClassPath([string] $RepoRoot, [string] $ClassPath) {
    $entries = foreach ($entry in $ClassPath.Split([IO.Path]::PathSeparator)) {
        if ([string]::IsNullOrWhiteSpace($entry) -or $entry -match '["\r\n]') {
            throw 'Use a semicolon-separated classpath with no empty or quoted entries.'
        }
        $path = if ([IO.Path]::IsPathRooted($entry)) { $entry } else { Join-Path $RepoRoot $entry }
        (Resolve-Path -LiteralPath $path -ErrorAction Stop).ProviderPath
    }
    $entries -join [IO.Path]::PathSeparator
}

function Assert-FreePort {
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    if (@($listeners | Where-Object { $_.Port -eq 8080 }).Count) {
        throw 'Port 8080 is occupied. No existing process will be stopped.'
    }
}

function Invoke-LanHttpRegression([string] $RunnerPath, [string] $ClassPath) {
    $configured = [Environment]::GetEnvironmentVariables('Process').Contains('IIT_LAN_TEST_ADDRESS')
    if (-not $configured) {
        Write-Host 'SKIP: LAN HTTP acceptance (IIT_LAN_TEST_ADDRESS is not configured).'
        return
    }
    & $RunnerPath -ClassPath $ClassPath
    if ($LASTEXITCODE -ne 0) { throw 'LAN HTTP suite failed' }
}

function Read-OwnedIdentity([Diagnostics.Process] $Process) {
    $start = $Process.StartInfo
    # ProcessStartInfo launches the quoted executable followed by its raw argument string.
    $expectedCommandLine = '"' + $start.FileName + '" ' + $start.Arguments
    $identity = Get-CimInstance Win32_Process -Filter "ProcessId = $($Process.Id)"
    if ($null -eq $identity -or $identity.ProcessId -ne $Process.Id -or
        $identity.ExecutablePath -ne $start.FileName -or
        -not [string]::Equals($identity.CommandLine, $expectedCommandLine, [StringComparison]::Ordinal)) {
        throw 'Process identity mismatch; no process will be stopped.'
    }
    return $identity
}
