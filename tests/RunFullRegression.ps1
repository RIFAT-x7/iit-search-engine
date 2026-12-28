param([switch] $Offline)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2.0
. (Join-Path $PSScriptRoot 'HttpRunnerSupport.ps1')

$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).ProviderPath
$mavenWrapper = Join-Path $repoRoot 'mvnw.cmd'
$jdkHome = Get-IitTestJdkHome
$java = Join-Path $jdkHome 'bin\java.exe'
$javac = Join-Path $jdkHome 'bin\javac.exe'
foreach ($path in @($mavenWrapper, (Join-Path $repoRoot 'pom.xml'), $java, $javac)) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Required file missing: $path" }
}
$node = (Get-Command node.exe -CommandType Application).Source
& $node --version
if ($LASTEXITCODE -ne 0) { throw 'Node.js version check failed' }
Write-Host "PowerShell $($PSVersionTable.PSVersion)"
& $java -version
if ($LASTEXITCODE -ne 0) { throw 'Java version check failed' }
& $javac -version
if ($LASTEXITCODE -ne 0) { throw 'javac version check failed' }

Assert-FreePort
$shellIdentity = Get-CimInstance Win32_Process -Filter "ProcessId = $PID"
if (-not $shellIdentity.ExecutablePath -or -not $shellIdentity.CommandLine) {
    throw 'CIM process identity is required for the owned HTTP runners.'
}
Get-NetTCPConnection -State Listen | Out-Null

$mavenHome = Join-Path $repoRoot 'out\phase-6b0\maven-user'
$mavenRepository = Join-Path $mavenHome 'repository'
$settings = Join-Path $mavenHome 'settings.xml'
$target = Join-Path $repoRoot 'target'
$dependencyClasspath = Join-Path $target 'runtime-classpath.txt'
$dependencyTree = Join-Path $target 'application-dependencies.txt'
if ((Test-Path -LiteralPath $target) -and
    ((Get-Item -LiteralPath $target -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    throw 'Maven target must be a local build directory for clean to run.'
}
New-Item -ItemType Directory -Path $mavenHome -Force | Out-Null
Set-Content -LiteralPath $settings -Encoding Ascii -Value @'
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <mirrors>
    <mirror>
      <id>verified-central</id>
      <url>https://repo.maven.apache.org/maven2</url>
      <mirrorOf>*</mirrorOf>
    </mirror>
  </mirrors>
</settings>
'@

# Keep Maven's Java selection and cache local to this run.
$mavenEnvironment = @{
    JAVA_HOME = $jdkHome
    MAVEN_USER_HOME = $mavenHome
    MAVEN_SKIP_RC = 'true'
    MVNW_REPOURL = $null
    MAVEN_ARGS = $null
}
$previousEnvironment = @{}
foreach ($name in $mavenEnvironment.Keys) {
    $previousEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
    [Environment]::SetEnvironmentVariable($name, $mavenEnvironment[$name], 'Process')
}

Push-Location -LiteralPath $repoRoot
try {
    Write-Host "Build JAVA_HOME=$env:JAVA_HOME"
    $version = & $mavenWrapper --version
    $version | Write-Host
    if ($LASTEXITCODE -ne 0 -or -not ($version -match '^Apache Maven 3\.10\.2 ') -or
        -not ($version -match ('^Java version: 25\..+runtime: ' + [regex]::Escape($jdkHome) + '$'))) {
        throw 'The Wrapper must launch Maven 3.10.2 using the configured Temurin 25 JDK.'
    }

    $mavenArgs = @('-B', '-ntp', '-C', '-s', $settings, "-Dmaven.repo.local=$mavenRepository")
    if ($Offline) { $mavenArgs += '-o' }
    & $mavenWrapper @mavenArgs clean test-compile dependency:build-classpath dependency:tree `
        '-DincludeScope=runtime' "-Dmdep.outputFile=$dependencyClasspath" "-DoutputFile=$dependencyTree" '-Dverbose'
    if ($LASTEXITCODE -ne 0) { throw 'Maven compilation or dependency resolution failed' }

    $dependencies = (Get-Content -Raw -LiteralPath $dependencyClasspath).Trim()
    $appPath = Resolve-HttpTestClassPath $repoRoot "target\classes;$dependencies"
    $testPath = Resolve-HttpTestClassPath $repoRoot "target\test-classes;$appPath"
    $temp = (New-Item -ItemType Directory -Path (Join-Path $target 'regression-temp')).FullName
    Write-Host 'Java suite auth.AuthenticationFoundationTests'
    & $java --enable-native-access=ALL-UNNAMED "-Djava.io.tmpdir=$temp" "-Dorg.sqlite.tmpdir=$target" `
        -cp $testPath auth.AuthenticationFoundationTests
    if ($LASTEXITCODE -ne 0) { throw 'Java suite failed: auth.AuthenticationFoundationTests' }
    if ([Environment]::GetEnvironmentVariables('Process').Contains('IIT_LAN_TEST_ADDRESS')) {
        Write-Host 'Java suite HttpsTransportTests'
        & $java "-Djava.io.tmpdir=$temp" -cp $testPath HttpsTransportTests
        if ($LASTEXITCODE -ne 0) { throw 'Java suite failed: HttpsTransportTests' }
        Write-Host 'Java suite HttpsAuthorizationTests'
        & $java --enable-native-access=ALL-UNNAMED "-Djava.io.tmpdir=$temp" "-Dorg.sqlite.tmpdir=$target" `
            -cp $testPath HttpsAuthorizationTests
        if ($LASTEXITCODE -ne 0) { throw 'Java suite failed: HttpsAuthorizationTests' }
    } else {
        Write-Host 'SKIP: HTTPS transport integration (IIT_LAN_TEST_ADDRESS is not configured).'
    }
    & $node (Join-Path $PSScriptRoot 'TokenizerParity.js') $java $testPath
    if ($LASTEXITCODE -ne 0) { throw 'JavaScript/Java tokenizer parity failed' }
    foreach ($suite in 'BaselineTests', 'PositionalIndexTests', 'UnicodeRetrievalTests', 'PhraseSearchTests', 'BooleanSearchTests',
            'TopKSearchTests', 'ClassicalRetrievalTests', 'ShowcaseCorpusTests', 'IndexedDocumentTests', 'RuntimeRebuildTests', 'ManagedDocumentTests', 'MixedManagedDocumentTests',
            'PdfTextExtractorTests', 'PdfFidelityTests', 'OcrTests', 'DocxTextExtractorTests', 'DocumentOrganizationTests',
            'DocumentVisibilityTests', 'LoginChallengeTests') {
        Write-Host "Java suite $suite"
        & $java "-Djava.io.tmpdir=$temp" -cp $testPath $suite
        if ($LASTEXITCODE -ne 0) { throw "Java suite failed: $suite" }
    }

    & (Join-Path $PSScriptRoot 'RunHttpIntegrationTests.ps1') -ClassPath $appPath
    & (Join-Path $PSScriptRoot 'RunAdminHttpTests.ps1') -ClassPath $appPath -TestClassPath $testPath
    Assert-FreePort
    Invoke-LanHttpRegression (Join-Path $PSScriptRoot 'RunLanHttpTests.ps1') $testPath
    if ([Environment]::GetEnvironmentVariables('Process').Contains('IIT_LAN_TEST_ADDRESS')) { Assert-FreePort }
    & (Join-Path $PSScriptRoot 'StartClassicalRetrievalAcceptance.ps1') -SmokeTest -TestClassPath $testPath

    foreach ($asset in 'web/app.js', 'web/highlight.js', 'web/document-ui.js', 'web/reader.js', 'web/admin.js', 'web/auth.js', 'web/ui.js', 'tests/SharedUiTests.js',
            'tests/BrowserClientTests.js', 'tests/HighlightPresentationTests.js', 'tests/AdminBrowserTests.js', 'tests/AuthBrowserTests.js') {
        & $node --check $asset
        if ($LASTEXITCODE -ne 0) { throw "JavaScript syntax check failed: $asset" }
    }
    foreach ($suite in 'BrowserClientTests.js', 'HighlightPresentationTests.js', 'AdminBrowserTests.js', 'AuthBrowserTests.js', 'SharedUiTests.js') {
        Write-Host "Node suite $suite"
        & $node (Join-Path $PSScriptRoot $suite)
        if ($LASTEXITCODE -ne 0) { throw "Node suite failed: $suite" }
    }
    Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.ps1' -File | ForEach-Object {
        $tokens = $null
        $parseErrors = $null
        [System.Management.Automation.Language.Parser]::ParseFile($_.FullName, [ref] $tokens, [ref] $parseErrors) | Out-Null
        if ($parseErrors.Count) { throw "PowerShell syntax check failed: $($_.Name)" }
    }
    Write-Host 'Full regression completed. Port 8080 is free.'
} finally {
    Pop-Location
    foreach ($name in $previousEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previousEnvironment[$name], 'Process')
    }
}
