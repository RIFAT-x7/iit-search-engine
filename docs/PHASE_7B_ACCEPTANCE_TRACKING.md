# Phase 7B acceptance tracking

## Current automated evidence

The previous full offline regression completed with 1032 passed, 0 failed and
3 Windows symlink privilege skips. That result is historical evidence; the
script and documentation corrections recorded here receive targeted checks and
do not trigger another full regression. The run emitted a non-blocking Log4j
missing-provider warning.

The prior LAN suite used an explicitly configured private address on the test
host. This is localhost/private-interface automation evidence only; it is not
physical multi-device acceptance.

## Accepted scope limitations

- Java and JavaScript have known contextual lowercase differences for Greek
  sigma in strings such as `U+039F U+03A3-U+0391` and
  `U+039F U+03A3_U+0391`. Universal tokenizer parity is not claimed.
- Java and browser runtimes can use different Unicode data versions. Universal
  parity across Unicode versions is not claimed.
- The `Intl.Segmenter` fallback protects surrogate pairs and combining marks,
  but it does not implement complete grapheme-cluster segmentation.
- Three full-regression checks were skipped because Windows symlink creation
  privilege was unavailable. Security-sensitive symlink behavior still needs
  verification in an environment with that capability.
- The Log4j missing-provider message was non-blocking for the recorded tests.
- The Bangla PDF fixture is generated and carries an explicit `ToUnicode`
  mapping. It verifies that fixture's retrieval path, not compatibility with
  representative real-world Bangla PDFs or arbitrary font encodings.

## Outstanding Phase 7D acceptance

These items remain open and are not represented as completed:

- Run actual browser smoke tests for Bangla and mixed-language search,
  snippets, document reader rendering and advanced search.
- Test representative real-world native Unicode Bangla PDF and DOCX documents;
  record extraction limitations separately from search behavior.
- Complete physical LAN device acceptance using bilingual queries and verify
  exact original downloads on independent devices.
- Document any remaining browser, extraction, Unicode-version and network
  compatibility limitations based on those observations.
- Verify symlink security behavior on an environment with symlink creation
  capability.
