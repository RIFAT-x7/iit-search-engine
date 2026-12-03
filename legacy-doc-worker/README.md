# Isolated legacy DOC worker

The worker provides canonical text for the demonstrated legacy Word profile through the package-private application API `LegacyDocAdapter.extract(byte[])`. Construct the adapter with an application-owned installation, a separate private staging root, the approved `java.exe`, and deployment-verified bundle and executable pins. Close the adapter when done. The application still admits TXT only. Normal application startup needs no worker installation.

## Offline build

Use Windows, Python 3.11 or later, the approved Temurin 25.0.5.1+2 JDK, and a local directory containing the eight exact JAR files listed in [dependencies.tsv](dependencies.tsv). Supply the artifact directory explicitly. The build has no dependency resolver and accepts the retained verified binaries, including copies staged independently of any research workspace.

From the repository root, with process-local variables pointing to the approved JDK and verified artifact files:

    python -B legacy-doc-worker/build_worker.py --java-home "$jdk" --artifacts "$artifacts" --output out/legacy-doc-build

Use a new output directory on each run. `out/legacy-doc-build/doc-worker` is the complete installation. `worker-build.json` holds the generated worker, manifest and Java executable digests. Keep independently approved expected digests in configuration outside the mutable installation. At each extraction the parent verifies the manifest and all listed files before launch. A manifest plus its own untrusted digest cannot establish provenance. The JDK and package directory need to stay under the application's control between verification and child loading.

The worker and application compile the same DOCW v1 frame source. The application Maven graph has no Scratchpad dependency. A child JVM receives only the worker and the eight ordered JAR URLs. POIFS and HWPF run inside that child. The parent uses an ASCII-named per-job manifest to pass encoded file URLs on Windows and a private relative temporary directory. The expected result is a complete canonical string or the checked `DocumentExtractionException` with a DOC-specific reason. Child diagnostics stay inside the supervisor.

## Fixture regression

Provide the eight existing fictional Word documents as local copies in a single directory. Preserve each original name, source hash and canonical expectation recorded in [expected.tsv](../tests/fixtures/legacy-doc/expected.tsv). The fixture manifest records text in exact UTF-8 hexadecimal with LF and tab bytes, which avoids code-page ambiguities. Use the retained original copies supplied by the student. The fixture bytes are deliberately left out of the tracked tree and review archive.

    python -B legacy-doc-worker/test_adapter.py --java-home "$jdk" --worker-build out/legacy-doc-build --fixtures "$fixtures" --output out/legacy-doc-tests

The suite compiles the parent and tests without parser libraries, verifies the fixture hashes and exercises each fixture twice. It also checks relocated installations and staging, Unicode paths, input ownership, limits and checked errors. For the ordinary application suites, use `tests/RunFullRegression.ps1 -Offline` with the provisioned application cache. `IIT_TEST_JAVA_HOME` can explicitly select the approved JDK for that process.

## Supported profile and release gates

The admitted profile covers CFB v3 flat Word documents with checked FAT and MiniFAT ownership and an admitted stream inventory. Demonstrated documents include ordinary and Bangla text, flat tables, direct hidden text, excluded field instructions and caches, and the covered story and revision cases. Encrypted documents, embedded storage, other CFB versions, broader producer compatibility, genuinely revised field controls and genuinely populated nested caches are outside the validated profile.

Limits are 1 MiB of input, 200,000 UTF-16 units, 600,000 UTF-8 bytes, 50,000 existing tokenizer positions, two active jobs per supervisor instance, a 15-second ordinary deadline and a three-second cleanup allowance. The subprocess provides fault containment. Broader package-failure validation, independent security review and exact dependency advisory disposition are release gates. Untrusted uploads remain out of scope.

## Dependencies, licenses and notices

The runtime worker graph contains Apache POI Scratchpad and POI 6.0.0, Apache Commons Collections 4.6.0, SparseBitSet 1.3, Log4j API 2.26.1, Apache Commons Math 3.6.1, Apache Commons Codec 1.23.0, and Apache Commons IO 2.22.0. The build copies their available LICENSE, NOTICE and DEPENDENCIES resources to the installation. For SparseBitSet 1.3, the build supplies the Apache 2.0 text and credits Brett Wooldridge and Dr. Bruce K. Haddon. Preserve these files alongside the exact binaries in any future distribution. The retained Scratchpad signature showed a valid signature with trust undefined. Artifact integrity is tracked through the lock and separately reviewed provenance.
