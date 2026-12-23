# Phase 9A bounded classical retrieval

Fuzzy, Prefix and Substring are explicit search modes for the indexed English and Unicode Bangla text. Phase 9A is implemented on a local feature branch from the accepted Phase 7G checkpoint. Automated verification and student-reported browser acceptance are complete. Phase 9A is locally closed. The SPL-1 roadmap retains native Bangla PDF fidelity, OCR, document organization, controlled access, current-build physical LAN acceptance, consolidated UI/UX polishing and final academic verification. [SPL-1 final roadmap](SPL1_FINAL_ROADMAP.md) · [Post-SPL product roadmap](POST_SPL_PRODUCT_ROADMAP.md)

## Semantics and limits

| Mode | An indexed word matches when |
| --- | --- |
| Fuzzy | Its normalized Levenshtein distance from the query word is within the length threshold. Insertions, deletions and substitutions cost one each. Adjacent transposition typically costs two. |
| Prefix | The query word starts the indexed word. |
| Substring | The query word occurs anywhere in the indexed word, including its start. |

Phase 9A applies the existing tokenizer to both query and indexed text. It performs NFC, locale-independent lowercase and NFC again. Letters, digits, attached marks and supported Bangla joiners follow the existing tokenizer rules. Punctuation separates words and the twelve existing keyword stop words are removed. All distinct searchable query words must match within the same document. Order and adjacency are irrelevant, and one indexed word may satisfy multiple clauses. Repeating a query word adds no weight. Basic Keyword, Exact Phrase and Advanced Boolean retain their own semantics.

Fuzzy edit distance uses normalized Unicode code points. A supplementary letter counts once, and a Bangla vowel sign, virama or retained joiner can count separately from its base letter. A visible grapheme cluster or conjunct may comprise several code points. For example, `মানচিতর` and `মানচিত্র` differ by a virama. The matcher applies no grapheme segmentation, linguistic equivalence, keyboard adjacency or transliteration.

| Limit | Rule |
| --- | --- |
| Query | At most 512 UTF-16 units before normalization, then 1–6 distinct searchable words of at most 64 code points each. |
| Fuzzy | Query words of 1–3 code points require exact lookup. Lengths 4–7 allow one edit and lengths 8–64 allow two. An approximate indexed word must have at least four code points. |
| Partial | Query words need at least 3 code points. Indexed words over 128 code points are outside the partial modes' scope. Matches stay inside a tokenizer word. |
| Expansion | At most 64 matching vocabulary terms per clause, including an exact term. |
| Work | At most 100,000 sequential vocabulary visits, 8,000,000 estimated character/DP work units, and 50,000 posting-list entries per query. A substring test is charged conservatively by the product of candidate and query UTF-16 lengths, plus a candidate-length charge. |
| Results | At most 2,000 matching documents before Top-K. |

The engine validates every query word before lookup, evaluates clauses in normalized lexical order and stops when the document intersection is empty. An expansion, work or result limit encountered during evaluation returns HTTP 400 with guidance to narrow the query or choose another mode. It never returns a truncated candidate expansion. A valid query with no hits returns HTTP 200 and an empty array.

## Ranking, HTTP and source context

For each clause, a document receives the score of its best matching indexed word. Exact matches score 1,000. One-edit and two-edit alternatives score 2 and 1. A non-exact partial match scores `128 − (indexed word length − query word length)`, using code-point lengths. Scores sum across the distinct clauses. One additional exact match outweighs all approximate clause scores. Equal-quality alternatives within a clause choose the lexically first term. Equal document scores sort by Java filename order. Term frequency and document frequency do not affect this ranking.

The existing `GET /search` route accepts `mode=fuzzy`, `mode=prefix` or `mode=substring`. These responses have `query`, `mode` and `results`. Each result contains `filename`, `score` and deduplicated `matchedTerms`, the selected indexed words in normalized clause order. The same positive integer `k` accepted by keyword mode returns the first K results of the full bounded ranking. The new modes sort at most 2,000 hits before slicing. Keyword Top-K retains its existing heap. Top-K changes the response size. It does not reduce matching work or bypass the limits.

Previews fetch canonical text through `/document/text`. They map the server's selected terms to complete tokens in that source text and copy a nearby passage, preserving case, punctuation and combining sequences. They never mark a typo that the document does not contain. The reader resolves matched terms through the same search route so opening the link independently works. If evidence is unavailable or a selected term is absent from the fetched text, it shows plain indexed text. Search, text and download requests can see different complete generations during a managed write. The original-byte download contract is shared by all modes. New-mode previews allow four concurrent document fetches. The LAN listener serves the same read paths and retains its existing administration restrictions.

## Implementation and viva notes

1. `TextProcessor` demonstrates why normalization belongs at both index and query time. For instance, both composed `Café` and decomposed `Café` yield the same normalized token.
2. `InvertedIndex` keeps frequency and positional postings. The published search generation adds a sorted list of references to existing searchable term strings. No postings or positions are copied for retrieval. The generation publishes atomically through the existing builder path after successful load, management operations or restart.
3. `BoundedEditDistance` implements Levenshtein with two reusable rows. Cell `(i, j)` is the minimum of insertion, deletion and substitution from its neighboring cells. With threshold `d`, any path within the threshold stays in the band `|i-j| ≤ d`. Rejecting a length difference greater than `d` is safe. The algorithm can also stop when the entire active row exceeds `d`. For example, `harbr → harbor` inserts `o`, while `habror → harbor` takes two edits and is outside its threshold of one.
4. `ClassicalRetrieval` demonstrates expansion and posting-list joins. The prefix lower bound comes from a binary search. All strings beginning with the normalized prefix occupy a contiguous lexical range. Substring scans the sorted vocabulary and verifies matches against the words themselves. For each clause, the best match for each document is retained and the surviving document IDs are intersected across clauses.

For `V` vocabulary entries, publication sorts `V` references in `O(V log V)` comparisons and retains `O(V)` references. Prefix lookup needs `O(log V + r)` word comparisons for a range of `r` entries, with prefix length bounding each comparison. Fuzzy examines up to `V` words per approximate clause, uses a length filter and spends `O(m × (2d+1))` DP work for a candidate of `m` code points. Its two rows and query use `O(q)` space for a query word of `q` code points. Substring scanning has a conservative per-clause bound proportional to the sum of candidate lengths times the query length, subject to the shared budgets. For `P` posting visits and `H` final hits, posting joins take expected `O(P)` map work and sorting takes `O(H log H)` comparisons. Query-local intermediate storage is bounded by visited postings and the clause count.

## Reproducing the evaluation

The six original fictional TXT documents and 16 query-level judgments are in [tests/fixtures/classical-retrieval](../tests/fixtures/classical-retrieval). Judgments list relevant filenames for each query. They intentionally include a semantically unrelated near-spelling and a transposition that a one-edit threshold will miss. The benchmark calculates micro precision and recall from filename sets before Top-K. Timing samples use a single JVM thread with 100 warm-ups and 300 timed evaluations per query/configuration. All and Top 10 use the same index. The measurements exclude network, JSON, browser and cold application startup.

From an offline build with `target/classes`, `target/test-classes` and `target/runtime-classpath.txt` in the repository root, keep Google Drive exited and run in PowerShell:

```powershell
. .\tests\HttpRunnerSupport.ps1
$jdk = Get-IitTestJdkHome
$deps = (Get-Content target/runtime-classpath.txt -Raw).Trim()
$cp = "target/test-classes;target/classes;$deps"
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$out = 'out/phase-9a-benchmark-' + [guid]::NewGuid().ToString('N')
& "$jdk/bin/java.exe" -XX:-UsePerfData -Xms128m -Xmx512m '-Dstdout.encoding=UTF-8' -cp $cp ClassicalRetrievalBenchmark $out
```

The benchmark calls the Phase 7G fixture generator for the compact 250-document mix of TXT, PDF and DOCX. It also generates a separate 250-TXT fixture with 30,000 distinct catalogue terms to stress vocabulary size. Both are synthetic. No real institutional collection, concurrent load or institutional quality was measured.

## Measured results

The six-document corpus gave **24 true positives, one false positive and one false negative** in 16 judged queries. Micro precision and recall were each **96.0%**. `Barbor` matched the fuzzy `harbor` query because of a single substitution. The threshold rejected `habror`, which was judged relevant to the harbor notice. Prefix and Substring returned every judged match for their queries without false positives in this fixture.

All-results measurements from Windows with Temurin 25.0.5.1+2 and a 512 MiB max heap:

| Workload and query | Hits | Vocabulary visits | Expanded terms | Posting visits | p50 / p95 ms | p50 query allocation |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Bilingual fuzzy `harbr মানচিতর` | 1 | 98 | 2 | 3 | 0.066 / 0.214 | 4,584 B |
| Bilingual prefix `মানচি` | 2 | 2 | 1 | 2 | 0.021 / 0.050 | 4,192 B |
| Bilingual substring `harbor` | 3 | 49 | 3 | 3 | 0.023 / 0.104 | 4,680 B |
| Operational fuzzy `harbr regstry` | 250 | 478 | 2 | 500 | 0.139 / 0.219 | 284,128 B |
| Operational prefix `reg` | 250 | 2 | 1 | 250 | 0.083 / 0.133 | 253,088 B |
| Operational substring `gistry` | 250 | 239 | 1 | 250 | 0.050 / 0.122 | 253,088 B |
| Diverse fuzzy `inventori` | 250 | 30,003 | 1 | 250 | 0.268 / 0.460 | 253,400 B |
| Diverse prefix `folio10ea` | 1 | 17 | 16 | 16 | 0.002 / 0.006 | 4,632 B |
| Diverse substring `0ea2entry` | 1 | 30,003 | 1 | 1 | 0.252 / 0.346 | 2,288 B |

The operational run indexed 431,066 searchable positions and 239 terms. Top 10 produced the ranking prefix for each workload, with operational p95 of 0.129 ms fuzzy, 0.105 ms prefix and 0.114 ms substring. Query allocation is the measured calling-thread allocation per operation. It includes temporary objects. The list of 239 vocabulary references occupies about 956 bytes of reference slots assuming 4-byte compressed references, plus list and array overhead. At 30,003 terms the estimate is 120,012 bytes of slots.

The benchmark-only trigram prototype built a map from distinct code-point trigrams to existing term references, shortlisted on the query's first trigram and verified full substring matches. Enumeration-only p95 on the operational fixture was 0.0106 ms for a scan and 0.0002 ms for the shortlist. On the diverse fixture, scan p95 was 0.1663 ms and shortlist p95 was 0.0002 ms. The diverse shortlist contained 24 terms. Its temporary build allocated about 45.5 MB in 44.5 ms and produced 4,140 buckets and 389,970 term references, compared with 30,003 references for the sorted list. These are allocation and reference counts, with no retained-heap estimate for the prototype. The production scan remained below 0.35 ms p95 for the measured diverse substring query. The sorted vocabulary serves Prefix, Fuzzy and Substring together and avoids maintaining a gram index across managed rebuilds.

## Automated verification

| Check | Result | Exit |
| --- | --- | ---: |
| Fresh Temurin 25 direct compilation | Application and test sources compiled | 0 |
| Focused Java retrieval and managed lifecycle | 38 passes, including a comparison of 348,843 banded and full-distance cases | 0 |
| Standalone disposable launcher HTTP smoke | 17 passes and port 8080 released | 0 |
| Full offline regression with LAN configured | 1,132 passes, zero failures and three Windows symlink privilege skips in 92.50 s | 0 |
| Synthetic benchmark | All three workloads completed and agreed with their Top 10 ranking prefixes | 0 |

The regression performed a fresh offline Maven compilation and JavaScript and PowerShell syntax checks. Its pass total contains 1,118 checks from 34 suite summaries plus 14 tokenizer parity checks. This includes the Phase 9A Java and HTTP suites, 29 LAN HTTP checks, 113 browser-client checks and 44 highlight/reader checks. The LAN suite verified closure of both owned listeners. HTTP and browser-model checks are separate from student-operated browser and physical LAN acceptance.

The offline regression ran in an isolated copy with a copied Maven cache, one Node executable on the process PATH and Google Drive exited. All 159 build, application, web, fixture and test inputs checked against the working tree matched. Local logs are under `out/phase-9a-regression-b2152dc04ee54ed18e38a31480667dc0` and benchmark evidence is under `out/phase-9a-verify-d17e903e89784663ba8ab94e5b0375ba`.

## Student browser acceptance

1. Exit Google Drive and run the launcher from the repository root. It requires the dependency classpath produced by the offline build and compiles current Java sources into a new disposable directory.

   ```powershell
   powershell.exe -NoProfile -File tests/StartClassicalRetrievalAcceptance.ps1
   ```

2. Open **http://127.0.0.1:8080/**. The launcher prints `out/phase-9a-acceptance-…/data`. This contains a copy of [the bilingual fixtures](../tests/fixtures/classical-retrieval/collection) and the generated `07-budget.txt`. The fictional collection is served in read-only mode.

| Mode and query | Expected result |
| --- | --- |
| Basic Keyword `harbr` | No results. |
| Fuzzy `harbor`, all | `01-harbor.txt`, `02-harbour.txt`, `05-barbor.txt`, in order. |
| Fuzzy `harbor`, Top 1 | Only `01-harbor.txt`. Return to All results for the remaining checks. |
| Fuzzy `HARBR, মানচিতর!` | Only `01-harbor.txt`. Preview and reader highlight source `Harbor` and `মানচিত্র`. |
| Fuzzy `CAFÉ` | `01-harbor.txt`. The reader marks the decomposed source spelling. |
| Prefix `harbor` | `01-harbor.txt`, then `03-harborlight.txt`. |
| Substring `harbor` | `01-harbor.txt`, `04-seaharbor.txt`, then `03-harborlight.txt`. The preview highlights the full source token `Seaharbor`. |
| Prefix `ha` | A minimum-length message. |
| Prefix `budget`, Top 1 | An error that the prefix matches more than 64 indexed terms. |
| Exact Phrase `harbor registry` and Advanced Search `harbor AND registry` | Only `01-harbor.txt` in each mode. In Advanced Search, enter two words in the same AND group. |

3. Download `01-harbor.txt` and compare it with the printed fixture path using `Get-FileHash -Algorithm SHA256 -LiteralPath <path>` on each file. Confirm the two hashes match. Stop the foreground launcher with **Ctrl+C**. Verify that no listener remains on 8080. The following command should return no rows.

   ```powershell
   [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners() |
       Where-Object Port -eq 8080
   ```

For automated HTTP acceptance and an owned shutdown check, run `powershell.exe -NoProfile -File tests/StartClassicalRetrievalAcceptance.ps1 -SmokeTest`. This prepares an independent fixture directory. Physical LAN browser acceptance remains a separate academic checkpoint.

## Student-reported acceptance and local closure

The student confirmed all 15 tracked checks using the disposable launcher. These are student-reported observations.

1. The server started with seven indexed documents.
2. Basic Keyword `harbr` returned no results.
3. Fuzzy `harbor` returned `01-harbor.txt`, `02-harbour.txt`, and `05-barbor.txt` in that order.
4. Fuzzy `harbor` with Top 1 returned only `01-harbor.txt`.
5. Fuzzy `HARBR, ???????!` returned only `01-harbor.txt`. Preview and reader highlighted source words `Harbor` and `????????`.
6. Fuzzy `CAF?` returned the correct result and highlighted the decomposed source word.
7. Prefix `harbor` returned `01-harbor.txt`, then `03-harborlight.txt`.
8. Substring `harbor` returned `01-harbor.txt`, `04-seaharbor.txt`, then `03-harborlight.txt`.
9. The substring preview highlighted the complete source token `Seaharbor`.
10. Prefix `ha` produced the minimum-length validation.
11. Prefix `budget` with Top 1 triggered the 64-term expansion safeguard.
12. Exact Phrase `harbor registry` returned only `01-harbor.txt`.
13. Advanced Boolean `harbor AND registry` returned only `01-harbor.txt`.
14. PowerShell SHA-256 comparison of the downloaded `01-harbor.txt` and original fixture returned True.
15. The student stopped the foreground server with Ctrl+C and reported no rows in the port 8080 listener check.

Current-build physical LAN browser acceptance remains a separate pending academic milestone.
