# Phase 6C.0 — Apache POI dependency guide

## Scope and architectural decision

This batch adds Apache POI to the existing Maven build and checks that the
required Office classes initialize under Temurin 25. The running search engine
still loads TXT only. The isolated PDFBox extractor and all existing tests
continue to use the integrated Phase 6B.1 code.

The historical Phase 6 plan proposed a restricted DOCX extractor using JDK ZIP
and StAX. The student subsequently approved Apache POI before that proposal was
implemented. XWPF and XSSF share POI's Office Open XML package handling, schema
support, documentation, and maintenance. That reduces the code the project
would otherwise need to maintain for both DOCX and future XLSX. Phase 6C.1 will
need separate approval to add bounded DOCX extraction. XLSX extraction requires
its own approval. [Historical Phase 6 plan](PHASE_6_MULTIFORMAT_INGESTION_PLAN.md),
[Apache POI components](https://poi.apache.org/components/).

Apache released POI **6.0.0** on **October 22, 2026**. It requires Java **17
or later**. The selected version, release date, and artifacts were checked
against Apache and Maven Central. The coursework still builds for Java 25.
[Apache release notes](https://poi.apache.org/changes.html),
[POI OOXML on Maven Central](https://central.sonatype.com/artifact/org.apache.poi/poi-ooxml/6.0.0).

```xml
<dependency>
    <groupId>org.apache.poi</groupId>
    <artifactId>poi-ooxml</artifactId>
    <version>6.0.0</version>
</dependency>
```

The build retains Maven 3.10.2, Wrapper 3.3.4, UTF-8, the forked Java 25
compiler, the `src/` and `tests/` source directories, and the existing
`target/classes` and `target/test-classes` outputs. Plugin versions remain
Clean 3.5.0, Resources 3.5.0, Compiler 3.16.0, and Dependency 3.11.0.
[Phase 6B.0 build foundation](PHASE_6B0_BUILD_AND_DEPENDENCY_GUIDE.md).

## Resolved application dependencies

The baseline tree contained the direct dependency `pdfbox:3.0.8` and its
transitive dependencies `pdfbox-io:3.0.8`, `fontbox:3.0.8`, and
`commons-logging:1.4.0`. They retained their baseline versions and exact
Phase 6B.0 JAR hashes. There are now two direct dependencies (rows marked
Project) and 15 transitives, all Maven compile scope and available at runtime.

Each coordinates link goes to the artifact's HTTPS Maven Central directory
with its published POM and JAR. Parent names identify resolution paths. For
example, Commons Lang is reachable through Project → POI OOXML → Commons
Compress. The last column shows the strongest Central checksum sidecar
available for the JAR when verified.

| Group, artifact, version | Parent(s) | JAR bytes | Local JAR SHA-256 | Central sidecar |
| --- | --- | ---: | --- | --- |
| [`org.apache.pdfbox:pdfbox:3.0.8`](https://repo.maven.apache.org/maven2/org/apache/pdfbox/pdfbox/3.0.8/) | Project | 2,070,583 | `97647cfbde61ebcfc06b4cf8c9b0ffcaaee073396eceb4a7f6836a9b9128903c` | SHA-1 |
| [`org.apache.pdfbox:pdfbox-io:3.0.8`](https://repo.maven.apache.org/maven2/org/apache/pdfbox/pdfbox-io/3.0.8/) | PDFBox and FontBox | 51,906 | `36a0e04001010b4c764857817412b96339930b19755e728959805cc0352061b2` | SHA-1 |
| [`org.apache.pdfbox:fontbox:3.0.8`](https://repo.maven.apache.org/maven2/org/apache/pdfbox/fontbox/3.0.8/) | PDFBox | 1,647,000 | `a1915c24e3edbe0ecec93896dfbf6d41427810b663ade97bd4e8bae86ec3fdab` | SHA-1 |
| [`commons-logging:commons-logging:1.4.0`](https://repo.maven.apache.org/maven2/commons-logging/commons-logging/1.4.0/) | PDFBox, PDFBox IO and FontBox | 75,828 | `d175dbd751dd782a63bde28c7a039520e971f25e84b79c19b8435edc3603e0dc` | SHA-1 |
| [`org.apache.poi:poi-ooxml:6.0.0`](https://repo.maven.apache.org/maven2/org/apache/poi/poi-ooxml/6.0.0/) | Project | 2,099,900 | `759d97d608ef03b8aa701f56fef0cf9c67fac49f7fa0de4be43c01ca97542c9c` | SHA-512 |
| [`org.apache.poi:poi:6.0.0`](https://repo.maven.apache.org/maven2/org/apache/poi/poi/6.0.0/) | POI OOXML | 3,102,357 | `4977f1ae04e1c77e42c81dd94cca008e0d81ff8d0daa8b85e2a0740c3c1da3cc` | SHA-512 |
| [`commons-codec:commons-codec:1.23.0`](https://repo.maven.apache.org/maven2/commons-codec/commons-codec/1.23.0/) | POI core and Commons Compress (mediated) | 440,773 | `47504a3ce71d73a1b0af07675546b8d8c5af87f82ef12b6381f9eb3c17dd5a5b` | SHA-1 |
| [`org.apache.commons:commons-math3:3.6.1`](https://repo.maven.apache.org/maven2/org/apache/commons/commons-math3/3.6.1/) | POI core | 2,213,560 | `1e56d7b058d28b65abd256b8458e3885b674c1d588fa43cd7d1cbb9c7ef2b308` | SHA-1 |
| [`com.zaxxer:SparseBitSet:1.3`](https://repo.maven.apache.org/maven2/com/zaxxer/SparseBitSet/1.3/) | POI core | 25,843 | `f76b85adb0c00721ae267b7cfde4da7f71d3121cc2160c9fc00c0c89f8c53c8a` | SHA-1 |
| [`org.apache.poi:poi-ooxml-lite:6.0.0`](https://repo.maven.apache.org/maven2/org/apache/poi/poi-ooxml-lite/6.0.0/) | POI OOXML | 6,079,238 | `d722039d325de73562ec79758253e6a659750a53d2e8e998bb3da54c0ad157fc` | SHA-512 |
| [`org.apache.xmlbeans:xmlbeans:5.4.1`](https://repo.maven.apache.org/maven2/org/apache/xmlbeans/xmlbeans/5.4.1/) | POI OOXML and OOXML Lite | 2,227,616 | `b8fe946b41983e86496a7a68508af82a41daafd0e2a2cc8c9302c53fcbd9802c` | SHA-512 |
| [`org.apache.commons:commons-compress:1.28.0`](https://repo.maven.apache.org/maven2/org/apache/commons/commons-compress/1.28.0/) | POI OOXML | 1,117,221 | `e1522945218456f3649a39bc4afd70ce4bd466221519dba7d378f2141a4642ca` | SHA-1 |
| [`org.apache.commons:commons-lang3:3.18.0`](https://repo.maven.apache.org/maven2/org/apache/commons/commons-lang3/3.18.0/) | Commons Compress | 702,952 | `4eeeae8d20c078abb64b015ec158add383ac581571cddc45c68f0c9ae0230720` | SHA-1 |
| [`commons-io:commons-io:2.22.0`](https://repo.maven.apache.org/maven2/commons-io/commons-io/2.22.0/) | POI OOXML, POI core and Commons Compress (mediated) | 609,182 | `2b9a7b1f726fb86216dbd2c8321eabe0221dbd5b1be81c18e1cb53811b104758` | SHA-1 |
| [`com.github.virtuald:curvesapi:1.08`](https://repo.maven.apache.org/maven2/com/github/virtuald/curvesapi/1.08/) | POI OOXML | 117,159 | `ad95b08b8bbf9d7d17e5e00814898fa23324f32bc5b62f1a37801e6a56ce0079` | SHA-1 |
| [`org.apache.logging.log4j:log4j-api:2.26.1`](https://repo.maven.apache.org/maven2/org/apache/logging/log4j/log4j-api/2.26.1/) | POI OOXML and POI core, and XMLBeans POM via its BOM | 351,428 | `f1810a4704ccce019d02bba029dc02a4f2ac0c997f647b465e7d409c1927f822` | SHA-1 |
| [`org.apache.commons:commons-collections4:4.6.0`](https://repo.maven.apache.org/maven2/org/apache/commons/commons-collections4/4.6.0/) | POI OOXML and POI core | 934,384 | `4e0d0896bac5356cead277bac0283f09813e14417e3e84e0c86b573b54d218a3` | SHA-1 |

The verbose Maven tree resolves two version conflicts within the new POI
graph. Commons Compress requests Commons Codec 1.19.0 and Commons IO 2.20.0.
The selected versions are Commons Codec 1.23.0 from POI core and Commons IO
2.22.0 declared directly by POI OOXML. For Codec the two paths are equally
deep and the POI core path comes first. IO also has a shorter path. Repeated
paths for Collections, IO, Log4j API, XMLBeans, PDFBox IO, and Commons Logging
resolve to the same versions. XMLBeans also declares Log4j API 2.26.1 through
its BOM. This batch adds no overrides, exclusions, repositories, or plugin
changes. POI core, OOXML and OOXML Lite are all 6.0.0.

The runtime graph contains the Lite schema set, Log4j API, and the dependencies
listed above. Full OOXML schemas, Scratchpad, Bouncy Castle, XML security
libraries, Batik, Tika and Log4j Core are absent. XWPF and XSSF both come from
`poi-ooxml`.

### Acquisition and integrity

The existing checkout-local Maven configuration uses strict checksums
(`-C`), HTTPS Maven Central, `out/phase-6b0/maven-user/` for Maven user
home, and `out/phase-6b0/maven-user/repository/` for the artifact cache.
The POI artifacts were absent before provisioning. The baseline PDFBox tree
was generated offline, then the new graph was provisioned through Maven
and verified against the Central sidecars. Cache origin markers identified
the Central mirror in the existing checkout-local Maven settings.

Each locally computed SHA-256 above is an identifier for the exact cached
JAR. Independent comparisons against Central's SHA-512 sidecars matched the
three POI JARs and XMLBeans. The other 13 matched Central SHA-1 metadata.
SHA-1 is legacy integrity evidence. Repository metadata retrieved from the
same service gives a separate check of the downloaded bytes but cannot
independently establish publisher identity. No OpenPGP signatures were
verified for this batch. The earlier PDFBox verification remains documented
in the Phase 6B.0 guide. No POI source archive or optional runtime library
was needed. [Maven Central](https://repo.maven.apache.org/maven2/).

### License and NOTICE

Apache License 2.0 is the primary license of the Apache POI, XMLBeans, Commons
Codec, Commons Math, Commons Compress, Commons Lang, Commons IO, Commons
Collections, Log4j API, the three PDFBox-family artifacts, Commons Logging
and SparseBitSet. CurvesAPI 1.08 uses **BSD 3-Clause**. LICENSE and NOTICE
entries were inspected in the Apache project JARs. They include additional
upstream material, including schema material in POI/XMLBeans, Orekit
attribution in Commons Math, and Unicode and font-related notices in
PDFBox/FontBox. The CurvesAPI and SparseBitSet license evidence comes from
their POM or upstream project because their JARs do not carry the usual
META-INF license pair. [CurvesAPI 1.08 metadata](https://central.sonatype.com/artifact/com.github.virtuald/curvesapi/1.08),
[SparseBitSet license](https://github.com/brettwooldridge/SparseBitSet/blob/master/LICENSE).

Maven downloads these JARs into the ignored checkout-local cache. The
repository ships no dependency JAR in this batch. If a future distribution
bundles them, review the full embedded terms, preserve required Apache
LICENSE/NOTICE information, and include the CurvesAPI copyright, license
conditions and disclaimer as required.

### Advisory review and logging

| Component | Finding for the resolved version |
| --- | --- |
| POI 6.0.0 | Includes the duplicate ZIP entry validation introduced in 5.4.0 for CVE-2025-31672. [Apache POI security](https://poi.apache.org/security.html) |
| XMLBeans 5.4.1 | Beyond the 3.0.0 fix for CVE-2021-23926 involving external entities. The 5.4 series also documents lexical-length controls. [XMLBeans announcement and advisory](https://xmlbeans.apache.org/), [XMLBeans changes](https://xmlbeans.apache.org/status.html) |
| Commons Compress 1.28.0 | Beyond the published affected ranges for the reviewed ZIP amplification and malformed archive cases, including CVE-2021-36090. [Commons Compress security](https://commons.apache.org/proper/commons-compress/security.html) |
| Commons IO 2.22.0 | Beyond the 2.14.0 fix for CVE-2024-47554. [Commons IO security](https://commons.apache.org/proper/commons-io/security.html) |
| Commons Lang 3.18.0 | At the fixed boundary for CVE-2025-48924. [Apache disclosure](https://www.openwall.com/lists/oss-security/2025/07/11/1) |
| Log4j API 2.26.1 | Includes the API fix for CVE-2026-49844. Advisories restricted to Log4j Core do not apply to the resolved API-only graph. [Apache Log4j security](https://logging.apache.org/security.html) |
| Other resolved artifacts | No applicable blocking advisory surfaced in the publisher checks for this local foundation. Keep PDFBox within the established Phase 6B.1 scope. [Commons security](https://commons.apache.org/security.html), [PDFBox security](https://pdfbox.apache.org/security.html) |

The initialization check printed `ERROR Log4j API could not find a logging
provider.` once during startup. The API selected
`org.apache.logging.log4j.simple.SimpleLoggerContextFactory`, all requested
classes initialized, and the process exited successfully. No logging backend
was added. Application-owned parsing limits and future security verification
are still required even with current dependency releases.

## Build and verification

From the repository root in Windows PowerShell, with the existing Temurin
25.0.3 installation and Node on PATH, run:

```powershell
powershell.exe -NoProfile -File .\tests\RunFullRegression.ps1
powershell.exe -NoProfile -File .\tests\RunFullRegression.ps1 -Offline
```

The first run needs Maven Central access for artifacts absent from the cache.
The offline command cleans and rebuilds against an already provisioned cache.
The runner selects the Temurin JDK, writes the runtime classpath and verbose
dependency tree under `target/`, and uses the existing owned HTTP runners
on port 8080. [Current launch commands and classpaths](../README.md#maven-launch-classpaths).

The Windows verification used Temurin Java/Javac 25.0.3, PowerShell
5.1.26100.9818, Node 24.13.0, and Git 2.55.0.windows.5. Each Maven build
compiled 13 application and 11 test source files. POSIX execution, IntelliJ
import, and an offline installation on a fresh machine were outside this
verification. The old dependency-free direct-javac command described in the
Phase 6B.0 historical guide cannot compile all current sources since Phase
6B.1 added PDFBox imports. Use the Maven workflow for this source tree.

### Regression results

The clean online run and the completed clean offline run each recorded
**830 passed, 0 failed, 2 skipped**. The skips were the existing Windows
symlink fixtures that require creation privileges. These are separate
executions of the same checks.

| Suite group | Online pass / fail / skip | Offline pass / fail / skip |
| --- | ---: | ---: |
| Java core and managed storage | 185 / 0 / 2 | 185 / 0 / 2 |
| Isolated PDF extraction | 32 / 0 / 0 | 32 / 0 / 0 |
| Fixed HTTP collections | 390 / 0 / 0 | 390 / 0 / 0 |
| Admin HTTP and managed startup | 42 / 0 / 0 | 42 / 0 / 0 |
| Node browser models | 181 / 0 / 0 | 181 / 0 / 0 |

The first offline attempt compiled successfully and recorded 184 passes,
one failure and two skips before the runner stopped. Windows returned
`AccessDeniedException` during an atomic replacement in
`ManagedDocumentTests`. The cause of that denial was undetermined. The
same clean offline command passed in full on retry with the same source,
test runner, and dependency configuration. Both completed runs checked
JavaScript syntax and PowerShell parsing and released port 8080.

### Class initialization

In a temporary Java source-mode program, `Class.forName` initialized the
classes below with both the online and offline Maven-generated classpaths.
Code sources were checked in
the checkout-local repository. The version and relative path in the table
identify the actual code sources. No Office files were created or parsed.

| Initialized classes | Code source beneath `out/phase-6b0/maven-user/repository/` |
| --- | --- |
| `XWPFDocument`, `XWPFWordExtractor`, `XSSFWorkbook`, `XSSFReader`, `OPCPackage`, `ZipSecureFile` | `org/apache/poi/poi-ooxml/6.0.0/poi-ooxml-6.0.0.jar` |
| `XmlObject` | `org/apache/xmlbeans/xmlbeans/5.4.1/xmlbeans-5.4.1.jar` |
| WordprocessingML `CTDocument1`, `DocumentDocument` | `org/apache/poi/poi-ooxml-lite/6.0.0/poi-ooxml-lite-6.0.0.jar` |
| SpreadsheetML `CTWorkbook`, `WorkbookDocument` | `org/apache/poi/poi-ooxml-lite/6.0.0/poi-ooxml-lite-6.0.0.jar` |
| PDFBox `Loader`, `PDDocument`, `PDFTextStripper` | `org/apache/pdfbox/pdfbox/3.0.8/pdfbox-3.0.8.jar` |

Successful loading confirms linkage for those classes. Document parsing,
fidelity, encryption, active content handling, memory use, and throughput
remain separate acceptance questions.

## Proposed Phase 6C.1 DOCX design

Keep the Office extractor isolated like the PDF extractor. Use the
macro-free DOCX profile from the historical plan as a starting point.
Use XWPF to read paragraphs, runs, and tables from the main document body in
order, including supported nested tables with bounded traversal. Define
explicit separators for paragraphs, table rows and cells, visible hyperlink
labels, and meaningful whitespace. Apply the existing output character and
normalized-position rules at the adapter. Exclude unsupported layers such as
headers, footers, comments, field instructions/results, revisions, drawing
text and directly hidden text under the initial profile. The generic
`XWPFWordExtractor.getText()` selects other parts such as headers,
footers, and notes and builds a complete string, so the adapter needs its
own content and output policy. [POI XWPF quick guide](https://poi.apache.org/components/document/quick-guide-xwpf.html),
[tagged extractor source](https://github.com/apache/poi/blob/REL_6_0_0/poi-ooxml/src/main/java/org/apache/poi/xwpf/extractor/XWPFWordExtractor.java).

| Control | What POI 6.0.0 supplies and what the next batch must decide |
| --- | --- |
| ZIP entry guards | `ZipSecureFile` and the guarded streams implement a default 1% minimum inflate ratio beyond a 100 KiB grace size and a per-entry read cap of 4,294,967,295 bytes. Default maximum file count is 1,000. The POI package paths check duplicate names with case/normalization handling. These controls do not establish a low aggregate inflated-byte budget. [ZipSecureFile API](https://poi.apache.org/apidocs/6.0/org/apache/poi/openxml4j/util/ZipSecureFile.html), [guarded stream source](https://github.com/apache/poi/blob/REL_6_0_0/poi-ooxml/src/main/java/org/apache/poi/openxml4j/util/ZipArchiveThresholdInputStream.java) |
| File-based opening | The usual file path uses a seekable ZIP reader and can defer individual member reads. `ZipPackage` can fall back to a stream path after certain I/O errors, even when the package is read-only. Prefer testing a strict, guarded file-backed path from a verified byte snapshot, with separately approved owned temporary storage if needed. One candidate is `ZipSecureFile` plus `ZipFileZipEntrySource` and `OPCPackage.open(ZipEntrySource)`. That overload adds no ZIP-bomb guard of its own. Prove that the supplied source's guarded reads, count limits and close behavior cover the complete path without fallback. [Tagged ZipPackage source](https://github.com/apache/poi/blob/REL_6_0_0/poi-ooxml/src/main/java/org/apache/poi/openxml4j/opc/ZipPackage.java), [OPCPackage API](https://poi.apache.org/apidocs/6.0/org/apache/poi/openxml4j/opc/OPCPackage.html) |
| Stream-based opening | `OPCPackage.open(InputStream)` uses entry guards, but reads and materializes ZIP members eagerly. A compressed-input limit alone cannot bound that allocation. Temp-file spooling is configurable and off by default on this path. Opening from a stream has a close-stream option. Prefer a path whose ownership and resource limits hold before part construction. [Stream ZIP-entry source](https://github.com/apache/poi/blob/REL_6_0_0/poi-ooxml/src/main/java/org/apache/poi/openxml4j/util/ZipInputStreamZipEntrySource.java), [OPCPackage API](https://poi.apache.org/apidocs/6.0/org/apache/poi/openxml4j/opc/OPCPackage.html) |
| Budget and static settings | The historical plan proposes 128 entries, 2 MiB inflated per entry, 8 MiB aggregate including ignored members, 200,000 UTF-16 units, and 50,000 normalized token positions. Treat those as candidates for Phase 6C.1 approval. Count actual inflation on a path that can enforce the budget before materialization. ZipSecureFile's thresholds and POI's streaming/temp settings are static JVM-wide controls. Do not change them per document. They cannot replace independent compressed, aggregate, XML, text and token limits or a separate assessment of time and peak memory. [POI configuration](https://poi.apache.org/components/configuration.html), [historical plan](PHASE_6_MULTIFORMAT_INGESTION_PLAN.md) |
| XML and external resources | XWPF's normal XML options disable DOCTYPE and configure entity-expansion protection. Its main-body DOM also has a depth check after parsing. POI XML helpers request secure parser settings, and XMLBeans exposes entity resolver and parsing options. Verify the actual parser and all reachable part paths with deterministic tests, including external entity blocking and limits for oversized or deeply nested XML. Avoid mutations to shared XML defaults. Never dereference external relationships. [POI XML options source](https://github.com/apache/poi/blob/REL_6_0_0/poi-ooxml/src/main/java/org/apache/poi/ooxml/POIXMLTypeLoader.java), [POI XML helper source](https://github.com/apache/poi/blob/REL_6_0_0/poi/src/main/java/org/apache/poi/util/XMLHelper.java), [XMLBeans SAX helper source](https://github.com/apache/xmlbeans/blob/REL_5_4_1/src/main/java/org/apache/xmlbeans/impl/common/SAXHelper.java) |
| Package profile | Check normalized unique part names, content types, relationships, and the expected internal macro-free WordprocessingML main part. Reject unsupported layouts and protected containers, including mislabeled macro-enabled files, macro or active embedded parts, OLE/ActiveX, embedded packages, encrypted ZIP members and encrypted OOXML in OLE/CFB. Skip ordinary image data. Reject an external main part and never follow any external link. |
| Cleanup | Keep ownership of the package and its input through XWPF constructor failure. Close the document and every owned input on all paths. When using a read-only package, close or revert it without saving. Close file handles before deleting any approved owned temp file. Exercise failure and Windows handle cleanup explicitly. [OPCPackage API](https://poi.apache.org/apidocs/6.0/org/apache/poi/openxml4j/opc/OPCPackage.html) |

## Proposed XLSX direction

`XSSFWorkbook` offers a convenient workbook/row/cell user model that can
materialize a substantial part of a workbook. For larger spreadsheets,
investigate an `XSSFReader` event path with SAX per worksheet. Event-based
reading allows limits to be checked as rows and cells arrive. Shared-string,
style and relationship structures still require independent bounds.

A future design should set worksheet, row, cell and shared-string limits
alongside compressed/inflated archive and output limits. Treat formulas as
data and avoid evaluating them. Decide whether to use stored cached values
and how to handle absent caches. POI 6.0.0's `DataFormatter` defaults to
cached formula values when used without an evaluator. Choose explicit cell
formatting, locale and date-system handling. Define hidden-sheet behavior and
canonical sheet, row and cell separators. Reject or ignore unsupported
macro-enabled content and external workbook relationships according to an
approved profile. [POI 6.0.0 release notes](https://poi.apache.org/changes.html).
[POI XSSF user and event models](https://poi.apache.org/components/spreadsheet/how-to.html),
[XSSFReader API](https://poi.apache.org/apidocs/6.0/org/apache/poi/xssf/eventusermodel/XSSFReader.html).

## Deployment boundaries and rollback

This foundation is for controlled local SPL-1 coursework. The intended
institutional use is a design motivation. A deployment would require
independent approval for resource budgets and capacity, access control,
confidential documents, concurrent workloads, operations and recovery.
Supervisor feedback on larger limits and OCR is still pending.

For a baseline comparison, use a separate clean checkout at
`1ad913c59dd62b5ba2aa5785cccf884f7b47584f` and run its Maven build.
That checkpoint resolves only the established PDFBox graph. POI cache
entries are inert when the POM does not reference them. Keep any uncommitted
work intact. If this change is later published and needs removal, use a
separately reviewed Git change that reverses the dependency and current
guide updates.
