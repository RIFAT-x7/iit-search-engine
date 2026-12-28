import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Query-local expansion and ranking over a single published index generation. */
final class ClassicalRetrieval {
    enum Mode {
        FUZZY, PREFIX, SUBSTRING;

        static Mode fromWire(String value) {
            return switch (value) {
                case "fuzzy" -> FUZZY;
                case "prefix" -> PREFIX;
                case "substring" -> SUBSTRING;
                default -> null;
            };
        }
    }

    static final int MAX_QUERY_UNITS = 512;
    static final int MAX_QUERY_TERMS = 6;
    static final int MAX_QUERY_POINTS = 64;
    static final int MAX_PARTIAL_TARGET_POINTS = 128;
    static final int MAX_EXPANSIONS = 64;
    static final int MAX_VISITS = 100_000;
    static final int MAX_WORK = 8_000_000;
    static final int MAX_POSTINGS = 50_000;
    static final int MAX_HITS = 2_000;
    private static final int EXACT_SCORE = 1_000; // Greater than six partial scores combined.
    private static final TextProcessor PROCESSOR = new TextProcessor();

    record Hit(Document document, int score, List<String> matchedTerms) { }
    record Counts(int vocabularyVisits, int expansions, int postingVisits, int work) { }
    record Outcome(List<Hit> hits, Counts counts) { }
    private record Match(String term, int score) { }

    static Outcome search(String query, Mode mode, Integer k, List<String> vocabulary,
                          InvertedIndex index, List<Document> documents) {
        return search(query, mode, k, vocabulary, index, documents, document -> true);
    }

    static Outcome search(String query, Mode mode, Integer k, List<String> vocabulary,
                          InvertedIndex index, List<Document> documents,
                          java.util.function.Predicate<Document> eligible) {
        if (k != null && k < 1) { throw new IllegalArgumentException("Top-K limit must be at least 1."); }
        if (query == null || query.length() > MAX_QUERY_UNITS) {
            throw new IllegalArgumentException("Enter a query of at most 512 UTF-16 units.");
        }
        var terms = new TreeSet<>(PROCESSOR.process(query));
        if (terms.isEmpty() || terms.size() > MAX_QUERY_TERMS) {
            throw new IllegalArgumentException("Enter 1 to 6 distinct searchable words.");
        }
        for (String term : terms) {
            int length = term.codePointCount(0, term.length());
            if (length > MAX_QUERY_POINTS) {
                throw new IllegalArgumentException("Use words of at most 64 Unicode code points.");
            }
            if (mode != Mode.FUZZY && length < 3) {
                throw new IllegalArgumentException("Prefix and substring require at least 3 Unicode code points per word.");
            }
        }

        Budget budget = new Budget();
        Map<Integer, List<Match>> joined = new HashMap<>();
        boolean first = true;
        for (String term : terms) {
            List<Match> matches = expand(term, mode, vocabulary, budget);
            Map<Integer, Match> best = new HashMap<>();
            for (Match match : matches) {
                var postings = index.getPostings(match.term());
                budget.postings(postings.size());
                for (int id : postings.keySet()) {
                    if (first || joined.containsKey(id)) {
                        // Expansion walks lexical order. On equal quality keep the earlier term.
                        best.merge(id, match, (left, right) -> right.score() > left.score() ? right : left);
                    }
                }
            }
            joined.keySet().retainAll(best.keySet());
            for (var entry : best.entrySet()) {
                joined.computeIfAbsent(entry.getKey(), unused -> new ArrayList<>()).add(entry.getValue());
            }
            first = false;
            if (joined.isEmpty()) { break; }
        }
        if (joined.size() > MAX_HITS) {
            throw new IllegalArgumentException("More than 2,000 documents match. Add a more specific word.");
        }
        List<Hit> hits = new ArrayList<>(joined.size());
        joined.forEach((id, matches) -> {
            Document document = documents.get(id - 1);
            if (eligible.test(document)) {
                hits.add(new Hit(document, matches.stream().mapToInt(Match::score).sum(),
                        matches.stream().map(Match::term).distinct().toList()));
            }
        });
        hits.sort(Comparator.comparingInt(Hit::score).reversed()
                .thenComparing(hit -> hit.document().getFilename()));
        return new Outcome(List.copyOf(hits.subList(0, k == null ? hits.size() : Math.min(k, hits.size()))),
                new Counts(budget.visits, budget.expansions, budget.postings, budget.work));
    }

    private static List<Match> expand(String query, Mode mode, List<String> vocabulary, Budget budget) {
        int length = query.codePointCount(0, query.length());
        int limit = mode == Mode.FUZZY ? editLimit(length) : 0;
        int start = 0;
        if (mode == Mode.PREFIX || (mode == Mode.FUZZY && limit == 0)) {
            int position = Collections.binarySearch(vocabulary, query);
            if (mode == Mode.FUZZY) {
                if (position < 0) { return List.of(); }
                budget.expansions++;
                return List.of(new Match(query, EXACT_SCORE));
            }
            start = position >= 0 ? position : -position - 1;
        }
        var distance = limit == 0 ? null : new BoundedEditDistance(query.codePoints().toArray());
        List<Match> matches = new ArrayList<>();
        for (int i = start; i < vocabulary.size(); i++) {
            String term = vocabulary.get(i);
            budget.visit();
            if (mode == Mode.PREFIX && !term.startsWith(query)) { break; }
            int score = term.equals(query) ? EXACT_SCORE : switch (mode) {
                case FUZZY -> fuzzyScore(term, length, limit, distance, budget);
                case PREFIX, SUBSTRING -> partialScore(term, query, length, mode, budget);
            };
            if (score > 0) {
                if (matches.size() == MAX_EXPANSIONS) {
                    throw new IllegalArgumentException("A word matches more than 64 indexed terms. Use a longer word or exact search.");
                }
                matches.add(new Match(term, score));
            }
        }
        budget.expansions += matches.size();
        return matches;
    }

    static int editLimit(int length) {
        if (length < 4) { return 0; }
        return length < 8 ? 1 : 2;
    }

    private static int fuzzyScore(String term, int queryLength, int limit, BoundedEditDistance distance, Budget budget) {
        if (term.length() > 2 * (queryLength + limit) || term.length() < queryLength - limit) { return 0; }
        budget.work(term.length());
        int length = term.codePointCount(0, term.length());
        if (length < 4 || Math.abs(length - queryLength) > limit) { return 0; }
        budget.work(length * (2 * limit + 1));
        int edits = distance.distance(term, length, limit);
        return edits <= limit ? 3 - edits : 0;
    }

    private static int partialScore(String term, String query, int queryLength, Mode mode, Budget budget) {
        if (term.length() > 2 * MAX_PARTIAL_TARGET_POINTS || term.length() < query.length()) { return 0; }
        // Charge the conservative worst case for a UTF-16 substring scan before calling it.
        budget.work(term.length() * (mode == Mode.SUBSTRING ? query.length() + 1 : 1));
        if (mode == Mode.SUBSTRING && !term.contains(query)) { return 0; }
        int length = term.codePointCount(0, term.length());
        return length <= MAX_PARTIAL_TARGET_POINTS ? MAX_PARTIAL_TARGET_POINTS - (length - queryLength) : 0;
    }

    private static final class Budget {
        int visits;
        int expansions;
        int postings;
        int work;

        void visit() {
            if (++visits > MAX_VISITS) { throw exceeded(); }
        }

        void postings(int amount) {
            if ((postings += amount) > MAX_POSTINGS) { throw exceeded(); }
        }

        void work(int amount) {
            if ((work += amount) > MAX_WORK) { throw exceeded(); }
        }

        private IllegalArgumentException exceeded() {
            return new IllegalArgumentException("Query exceeds the retrieval work limit. Try fewer or longer words, Prefix, or Basic Keyword Search.");
        }
    }
}
