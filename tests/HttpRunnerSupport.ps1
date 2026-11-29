function Get-IitTestJdkHome {
    'C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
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
