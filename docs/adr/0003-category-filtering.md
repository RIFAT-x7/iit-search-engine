# ADR 0003 · Category eligibility before ranked result selection

Accepted for Phase 9D, 2026-12-28.

Filtering global Top-K would lose eligible hits below that cutoff. Separate category indexes would change TF-IDF and vocabulary expansion behavior and multiply index maintenance work. Use eligibility from the captured search generation before the keyword heap and before classical result ordering and truncation. Keep global corpus statistics and global classical expansion, join, posting and hit budgets. Phrase checks skip ineligible documents. Boolean expressions retain their full validation and use category membership on results.

This preserves ranking and isolation of tags from index contents. Broad queries can still hit a global safety limit in a small or empty category. The future authorization design must evaluate observable effects from inaccessible content across all disclosure paths.
