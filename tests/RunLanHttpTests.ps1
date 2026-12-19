param([Parameter(Mandatory = $true)][string] $ClassPath)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot 'HttpRunnerSupport.ps1')
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).ProviderPath
$address = $env:IIT_LAN_TEST_ADDRESS
$previous = $env:IIT_SEARCH_ADMIN_TOKEN
$pushedLocation = $false
try {
    if ([string]::IsNullOrWhiteSpace($address)) {
        throw 'Set IIT_LAN_TEST_ADDRESS to an assigned private IPv4 address for the standalone LAN suite.'
    }
    $cp = Resolve-HttpTestClassPath $root $ClassPath
    $java = Join-Path (Get-IitTestJdkHome) 'bin\java.exe'
    $fixture = Join-Path $root ('out\verification-temp\lan-http-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $fixture, (Join-Path $fixture 'data') -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $root 'web') -Destination (Join-Path $fixture 'web') -Recurse
    Assert-FreePort
    $env:IIT_SEARCH_ADMIN_TOKEN = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
    Push-Location -LiteralPath $fixture
    $pushedLocation = $true
    & $java -cp $cp LanHttpTests $address
    if ($LASTEXITCODE -ne 0) { throw 'LAN HTTP suite failed. Its isolated fixture is preserved.' }
    Assert-FreePort
    Write-Host 'PASS: LAN suite exited with port 8080 free.'
} finally {
    try {
        if ($pushedLocation) { Pop-Location }
    } finally {
        [Environment]::SetEnvironmentVariable('IIT_SEARCH_ADMIN_TOKEN', $previous, 'Process')
    }
}
