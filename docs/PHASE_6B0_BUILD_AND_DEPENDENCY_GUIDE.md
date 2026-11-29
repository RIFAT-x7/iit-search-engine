# Phase 6B.0 build and dependency guide

IIT Search Engine · SPL-1 · Rifat Al Maruf (BSSE1705) · Institute of Information Technology, University of Dhaka

Phase 6B.0 establishes the build and resolves PDFBox for a later extraction batch. The application accepts TXT only. Its Java sources, retrieval algorithms, managed storage, HTTP routes, and browser assets are the Phase 6A versions.

## Build and test on Windows

Use a checkout containing this batch, Windows PowerShell 5.1, Eclipse Temurin JDK 25, and `node.exe` on PATH. The supplied test scripts select `C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot`. The HTTP suites need free loopback port 8080 and permission to read process identities through CIM and inspect TCP listeners. An existing listener is left alone. The first run needs HTTPS access to Maven Central for Maven, plugins, and dependencies.

From the repository root, run:

```powershell
powershell.exe -NoProfile -File .\tests\RunFullRegression.ps1
```

After the first successful run, rebuild and rerun the same suites with Maven in offline mode:

```powershell
powershell.exe -NoProfile -File .\tests\RunFullRegression.ps1 -Offline
```

Keep `out/phase-6b0/maven-user/wrapper/dists` and `out/phase-6b0/maven-user/repository` for offline use. The Wrapper needs its Maven distribution before Maven can interpret `-o`. Both regression modes clean `target/` and compile all sources again. The Windows HTTP tests still use loopback during an offline run. A different machine needs its own initial provisioning.

## What Maven builds

Maven reads `pom.xml` to find project coordinates, compilation settings, plugins, and dependencies. The artifact is `edu.du.iit.spl1:iit-search-engine:0.1.0`. The POM sets UTF-8 and Java release 25 and uses the `javac` executable under the Java home running Maven. The source directories remain `src/` and `tests/` so the existing default-package classes, test mains, and layout work as before. `web/` and `data/` still resolve from the working directory when the app runs. [Maven POM reference](https://maven.apache.org/pom.html)

| Plugin | Version | Purpose |
| --- | --- | --- |
| Maven Clean | `3.5.0` | Cleans generated output under `target/`. Its `force` option handles Windows read-only attributes on the generated build tree. |
| Maven Resources | `3.5.0` | Pins the resource phases Maven visits on the way to `test-compile`. |
| Maven Compiler | `3.16.0` | Compiles application and test sources into separate class directories using the JDK 25 compiler. |
| Maven Dependency | `3.11.0` | Writes the runtime dependency classpath and verbose dependency tree. |
| Maven Wrapper | `3.3.4` | Official, explicitly versioned generation goal for the checked-in scripts. Used for bootstrap only. |

These are stable Apache releases compatible with the verified Maven 3 build. The supported workflow uses `clean test-compile`, `dependency:build-classpath`, and `dependency:tree`. The regression explicitly invokes each test main because Maven's `test-compile` phase only compiles the tests. [Apache Maven plugin index](https://maven.apache.org/plugins/) · [Clean plugin parameters](https://maven.apache.org/plugins/maven-clean-plugin/clean-mojo.html)

## Wrapper provenance and integrity

`mvnw.cmd` is the Windows entry point and `mvnw` is the POSIX shell entry point (`sh ./mvnw` also works on a checkout without an executable bit). The official Wrapper `only-script` distribution fetches the pinned Maven ZIP, checks `distributionSha256Sum`, and invokes that Maven version. Both scripts were generated with `org.apache.maven.plugins:maven-wrapper-plugin:3.3.4:wrapper` and matched the `only-script` artifact byte for byte. The Windows script reported Maven `3.10.2` and Temurin `25.0.3`, with the Java home specified above. [Apache Maven downloads](https://maven.apache.org/download.cgi) · [Wrapper documentation](https://maven.apache.org/tools/wrapper/) · [Wrapper release downloads](https://maven.apache.org/tools/wrapper/download.cgi)

The temporary bootstrap ZIP came from the fixed Maven Central URL in the wrapper properties. Before extracting or executing it, its SHA-512 matched Apache's published digest. The resulting SHA-256 was pinned in the properties so the Wrapper checks the same archive on first use. [Central archive](https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.10.2/apache-maven-3.10.2-bin.zip) · [Apache SHA-512](https://downloads.apache.org/maven/maven-3/3.10.2/binaries/apache-maven-3.10.2-bin.zip.sha512)

```text
Maven 3.10.2 ZIP SHA-512
a24007fbf26eb885de8ba07c54fa05bb12e97082d16bfcd37283708b9db60232768435a0165ef0ed7c1309af843c11bf797f9959b9ca0a7343b055a165d8761c
Maven 3.10.2 ZIP SHA-256
7d69999d218e025cf1c14691ba748a09706e47999bd505009403cef9d757c2df
Wrapper 3.3.4 only-script ZIP SHA-256 (local identifier)
6cb584c2bc907b849a0b931d8266d3ff3214cdd3127115ed4f49fb7176413d36
```

Wrapper generation and the regression build used Maven strict checksum mode (`-C`) and a generated settings file mapping remote repositories to HTTPS Maven Central. The official Wrapper source ZIP for attribution matched the Apache SHA-512. These checks use HTTPS publisher checksums and repository integrity metadata. PGP signature verification was not performed. [Wrapper source ZIP SHA-512](https://downloads.apache.org/maven/wrapper/maven-wrapper-3.3.4-source-release.zip.sha512)

## PDFBox dependency graph

A direct dependency is declared in this project's POM. Maven reads the dependency's published POM to find required libraries, called transitive dependencies. Plugins and their build-time libraries are separate from the application launch classpath. The resolved application graph from `target/application-dependencies.txt` is below. Every entry has compile scope and appears on the runtime classpath. Maven omitted duplicate paths to the same versions and reported no version conflicts. [PDFBox dependency declaration](https://pdfbox.apache.org/3.0/getting-started.html) · [Central PDFBox POM](https://central.sonatype.com/artifact/org.apache.pdfbox/pdfbox/3.0.8)

```text
org.apache.pdfbox:pdfbox:3.0.8
├── org.apache.pdfbox:pdfbox-io:3.0.8
│   └── commons-logging:commons-logging:1.4.0 (duplicate)
├── org.apache.pdfbox:fontbox:3.0.8
│   ├── org.apache.pdfbox:pdfbox-io:3.0.8 (duplicate)
│   └── commons-logging:commons-logging:1.4.0 (duplicate)
└── commons-logging:commons-logging:1.4.0
```

| Resolved Maven Central JAR | Local SHA-256 |
| --- | --- |
| `pdfbox-3.0.8.jar` | `97647cfbde61ebcfc06b4cf8c9b0ffcaaee073396eceb4a7f6836a9b9128903c` |
| `pdfbox-io-3.0.8.jar` | `36a0e04001010b4c764857817412b96339930b19755e728959805cc0352061b2` |
| `fontbox-3.0.8.jar` | `a1915c24e3edbe0ecec93896dfbf6d41427810b663ade97bd4e8bae86ec3fdab` |
| `commons-logging-1.4.0.jar` | `d175dbd751dd782a63bde28c7a039520e971f25e84b79c19b8435edc3603e0dc` |

The repository recorded Central provenance for the JARs. All three PDFBox JARs matched the SHA-512 digests from Apache's PDFBox downloads page. Commons Logging matched Central's SHA-1 sidecar and the embedded JAR in Apache's SHA-512-verified Commons Logging binary ZIP. The table's local SHA-256 values identify the exact JARs used. [PDFBox checksums](https://pdfbox.apache.org/download.html) · [Commons Logging distribution](https://commons.apache.org/proper/commons-logging/download_logging.cgi)

The resolved classpath contains neither PDFBox's optional Bouncy Castle providers nor its test image codecs, XMP, tools, or debugger. Apache lists PDFBox `3.0.8` as the fix for CVE-2026-33929 in the embedded-file extraction example. The reviewed Maven and Commons Logging advisories yielded no applicable finding for the approved artifacts and this build workflow. PDF parsing, encrypted-document handling, extraction quality, and resource limits remain untested for future work. [PDFBox advisories](https://pdfbox.apache.org/security.html) · [Maven advisories](https://maven.apache.org/security.html) · [Commons Logging advisories](https://commons.apache.org/proper/commons-logging/security.html)

The four JARs are Apache-2.0 distributions and carry their own `META-INF` license and notice files. Those files include component-specific notices, such as PDFBox glyph lists and FontBox Unicode data. Maven downloads the JARs into an ignored cache and this repository distributes only the wrapper scripts and project sources. The unmodified scripts retain their Apache headers, and the corresponding [LICENSE](../.mvn/wrapper/LICENSE) and [NOTICE](../.mvn/wrapper/NOTICE) are copied from the official Wrapper source release. [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)

## Compile and launch without running the suites

After provisioning, run these commands from the repository root in a dedicated PowerShell window. These environment changes are local to that process.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
$env:MAVEN_USER_HOME = Join-Path (Get-Location).Path 'out\phase-6b0\maven-user'
$env:MAVEN_SKIP_RC = 'true'
Remove-Item Env:MVNW_REPOURL, Env:MAVEN_ARGS -ErrorAction SilentlyContinue
$mavenSettings = Join-Path $env:MAVEN_USER_HOME 'settings.xml'
$mavenRepository = Join-Path $env:MAVEN_USER_HOME 'repository'
$classpathFile = Join-Path (Get-Location).Path 'target\runtime-classpath.txt'
.\mvnw.cmd -B -ntp -C -s $mavenSettings "-Dmaven.repo.local=$mavenRepository" `
    clean test-compile dependency:build-classpath '-DincludeScope=runtime' "-Dmdep.outputFile=$classpathFile"
if ($LASTEXITCODE -ne 0) { throw 'Maven compilation failed' }

$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$dependencies = (Get-Content -Raw -LiteralPath $classpathFile).Trim()
$mainClasses = (Resolve-Path -LiteralPath 'target\classes').Path
$testClasses = (Resolve-Path -LiteralPath 'target\test-classes').Path
$appClasspath = "$mainClasses;$dependencies"
$testClasspath = "$testClasses;$appClasspath"

# Run one command at a time. Use the repository root so data/ and web/ resolve.
& $java -cp $appClasspath Main
& $java -cp $appClasspath SearchServer --showcase
```

Use `SearchServer` with no flag for the default collection or `--phrase-demo` for the phrase collection. Use `--managed` only with the existing managed setup described in the [README](../README.md). Shut down any server you started before running the regression. For a manual offline compile after provisioning, add `-o` to the Maven command above.

The application classpath contains `target/classes` and four dependency JARs. The test classpath prepends `target/test-classes`. On Windows `;` separates entries within a single `-cp` argument. Passing the string variable as one argument preserves spaces in directory names. The HTTP scripts accept the prepared paths as `-ClassPath` and, for the administrative test JVM, `-TestClassPath`. They resolve absolute paths and quote the entire classpath in `ProcessStartInfo`. The helper compares the exact launched command line and checks the executable and PID before accepting ownership. Fixed servers also have to own the expected loopback listener. The admin runner retains its separate fixture, timeout rules, and disposable credentials.

## Import into IntelliJ IDEA manually

Choose **File → Open**, select the project's `pom.xml`, and choose **Open as Project**. Set the Project SDK to Temurin 25. In the Maven settings, select the Wrapper for Maven home and use Temurin 25 for the importer and runner. If you want IntelliJ to use the verified local cache after provisioning, point its Maven user settings and local repository at `out/phase-6b0/maven-user/settings.xml` and `out/phase-6b0/maven-user/repository`. Use the repository root as the working directory in any `Main` or `SearchServer` run configuration. The PowerShell runner remains the regression entry point. [Open a Maven project](https://www.jetbrains.com/help/idea/maven-support.html) · [Maven importer JDK](https://www.jetbrains.com/help/idea/maven-importing.html)

## Direct javac compatibility and rollback

The Java code still uses only JDK classes, so it compiles without the Maven classpath in this batch. Use the previous README workflow with an isolated output directory if both builds are present:

```powershell
$jdk = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
& "$jdk\bin\javac.exe" -encoding UTF-8 -d out\legacy-javac src\*.java tests\*.java
if ($LASTEXITCODE -ne 0) { throw 'Direct compilation failed' }
& "$jdk\bin\java.exe" -cp out\legacy-javac BaselineTests
```

Future Java imports from PDFBox may require the resolved classpath for both compilation and execution. If this foundation is rejected, use a clean checkout at Phase 6A (`3147832ad9dc8e8e8dacd72b72487bb681272e58`) and its direct javac workflow. Keep any build artifacts or caches separate from the source checkout used for rollback.

## Stage 1 verification on Windows

The first online build started with a new checkout-local Maven artifact repository. With the final POM, online and offline builds each cleaned `target/`, compiled 11 application and 10 test sources with `javac` release 25, and regenerated the classpath and dependency tree. The first offline attempt exposed read-only Windows attributes on generated class directories. With the Clean plugin configured to handle them, the clean offline rebuild and full regression completed using the provisioned cache.

| Suite group | Online passed | Offline passed | Failed in each run | Skipped in each run |
| --- | ---: | ---: | ---: | ---: |
| Java core and storage | 185 | 185 | 0 | 2 |
| Fixed HTTP collections | 390 | 390 | 0 | 0 |
| Administrative HTTP and startup | 42 | 42 | 0 | 0 |
| Node browser models | 181 | 181 | 0 | 0 |
| **Total per run** | **798** | **798** | **0** | **2** |

The two skips were the existing indexed-document and managed-store symlink fixtures. Windows denied symlink creation. JavaScript and PowerShell syntax checks and server startup guards passed separately. Both owned HTTP runners finished with port 8080 free. Direct `javac` also compiled all sources into a separate output, passed `BaselineTests` (7 checks), and ran the CLI against the six-document default collection.

A temporary smoke program initialized `Loader`, `PDDocument`, `PDFTextStripper`, `RandomAccessRead`, `TTFParser`, and `LogFactory`. Each reported the expected version and JAR under `out/phase-6b0/maven-user/repository`. This also exercised one quoted Windows classpath argument with a directory name containing spaces. The smoke program loaded classes only. These results cover this Windows checkout and the provisioned offline cache. IntelliJ import, another fresh machine, and actual PDF handling were outside Stage 1 verification.
