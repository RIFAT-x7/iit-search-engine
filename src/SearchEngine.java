import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class SearchEngine {
    private final boolean managed;
    private final TextProcessor processor = new TextProcessor();
    private volatile EngineState state;

    public SearchEngine() { this(false); }

    SearchEngine(boolean managed) {
        this(managed, new EngineState(List.of(), new InvertedIndex(), Map.of()));
    }

    private SearchEngine(boolean managed, EngineState state) {
        this.managed = managed;
        this.state = state;
    }

    static SearchEngine captured(EngineState state) { return new SearchEngine(true, state); }

    // Only the builder mutates the candidate index, before publication.
    // Each content value owns its original bytes and shares the ordered metadata.
    static final class EngineState {
        private final List<Document> documents;
        private final InvertedIndex index;
        private final List<String> vocabulary;
        private final Map<String, IndexedContent> indexedDocuments;
        private final DocumentOrganization organization;
        private final EngineState reader;

        private EngineState(List<Document> documents, InvertedIndex index,
                            Map<String, IndexedContent> indexedDocuments) {
            this.documents = List.copyOf(documents);
            this.index = index;
            this.vocabulary = index.sortedVocabulary();
            // Preserve the existing null-name lookup behavior (a missing document).
            this.indexedDocuments = Collections.unmodifiableMap(new HashMap<>(indexedDocuments));
            this.organization = DocumentOrganization.EMPTY;
            this.reader = null;
        }

        private EngineState(EngineState source, DocumentOrganization organization, EngineState reader) {
            documents = source.documents;
            index = source.index;
            vocabulary = source.vocabulary;
            indexedDocuments = source.indexedDocuments;
            this.organization = organization;
            this.reader = reader;
        }

        DocumentOrganization organization() { return organization; }
        EngineState withOrganization(DocumentOrganization next) { return new EngineState(this, next, null); }
        EngineState reader() { return reader; }

        java.util.function.Predicate<Document> eligibility(String category) {
            if (category == null) { return document -> true; }
            organization.requireCategory(category);
            return document -> organization.entry(document.getFilename()).category().equals(category);
        }
        Set<String> names() { return indexedDocuments.keySet(); }
        IndexedContent find(String name) { return indexedDocuments.get(name); }

    }

    // Serialize builders, not readers. An older scan cannot finish after a newer
    // scan and overwrite it; any failure leaves the published generation intact.
    public synchronized void buildIndex(String folderPath) throws IOException {
        if (managed) { throw new IOException("Rebuild a managed engine through DocumentStore.reload()."); }
        File folder = new File(folderPath);
        if (Files.isSymbolicLink(folder.toPath())) {
            throw new IOException("Symbolic-link collections are not allowed.");
        }
        Path collectionRoot = folder.toPath().toRealPath();
        DocumentStore.requireUnprotectedIndexPath(collectionRoot);
        File[] files = folder.listFiles(file -> file.getName().toLowerCase(Locale.ROOT).endsWith(".txt"));
        if (files == null) {
            throw new IOException("Cannot read data folder. Run from the prototype folder.");
        }
        Arrays.sort(files, Comparator.comparing(File::getName));

        Candidate candidate = new Candidate();
        for (File file : files) {
            Path path = file.toPath();
            // Reject even dangling .txt symlinks rather than silently following or skipping them.
            if (Files.isSymbolicLink(path)) {
                throw new IOException("Symbolic-link documents are not allowed.");
            }
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { continue; }
            if (!path.toRealPath().getParent().equals(collectionRoot)) {
                throw new IOException("Document is outside the collection.");
            }
            byte[] bytes;
            // NOFOLLOW_LINKS also refuses a file replaced by a symlink before opening.
            try (var channel = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                bytes = Channels.newInputStream(channel).readAllBytes();
            }
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            candidate.add(file.getName(), DocumentFormat.TXT, bytes, text, Integer.MAX_VALUE);
        }
        publish(candidate.finish());
    }

    // The store serializes its builders. Its owned engine rejects direct folder rebuilds.
    final class Candidate {
        private final List<Document> documents = new ArrayList<>();
        private InvertedIndex index = new InvertedIndex();
        private final Map<String, IndexedContent> contents = new HashMap<>();
        private final boolean retainTokens;

        Candidate() { this(false); }

        Candidate(boolean retainTokens) { this.retainTokens = retainTokens; }

        int add(String filename, DocumentFormat format, byte[] bytes, String text, int remainingPositions)
                throws IOException {
            return add(filename, format, bytes, ExtractedDocument.nativeText(text), remainingPositions);
        }

        int add(String filename, DocumentFormat format, byte[] bytes, ExtractedDocument extraction, int remainingPositions)
                throws IOException {
            ensureOpen();
            List<String> tokens = tokenizeExtraction(extraction.text(), extraction.source());
            return add(filename, tokens, remainingPositions,
                    document -> new IndexedContent(document, format, bytes, extraction, retainTokens ? tokens : null));
        }

        int add(IndexedContent original, int remainingPositions) throws IOException {
            ensureOpen();
            List<String> tokens = original.normalizedTokens();
            if (tokens == null) { tokens = tokenizeExtraction(original.extractedText(), original.source()); }
            return add(original.document().getFilename(), tokens, remainingPositions, original::withDocument);
        }

        private List<String> tokenizeExtraction(String text, ExtractedDocument.Source source) {
            if (source == ExtractedDocument.Source.NATIVE || text.indexOf('\f') < 0) { return processor.tokenize(text); }
            List<String> tokens = new ArrayList<>();
            for (String page : text.split("\\f", -1)) {
                if (!tokens.isEmpty()) { tokens.add(""); }
                tokens.addAll(processor.tokenize(page));
            }
            return tokens;
        }

        private int add(String filename, List<String> tokens, int remainingPositions,
                        java.util.function.Function<Document, IndexedContent> content) throws IOException {
            if (tokens.size() > remainingPositions) {
                throw new DocumentStore.CollectionLimitException("Managed collection exceeds the tokenizer position limit.");
            }
            Document document = new Document(documents.size() + 1, filename);
            documents.add(document);
            index.addDocumentWithPositions(document, tokens);
            contents.put(filename, content.apply(document));
            return tokens.size();
        }

        EngineState finish() {
            ensureOpen();
            EngineState finished = new EngineState(documents, index, contents);
            index = null;
            return finished;
        }

        private void ensureOpen() {
            if (index == null) { throw new IllegalStateException("Candidate is already complete."); }
        }
    }

    EngineState snapshot() { return state; }
    void publish(EngineState candidate) { state = candidate; }

    /** Materialize reader vocabulary and postings from the allowed canonical payloads only. */
    EngineState withReaderView(EngineState administrator) throws IOException {
        var organization = administrator.organization();
        if (!organization.visibilityEnabled()) { return administrator; }
        var projected = organization.readerOrganization();
        var granted = organization.readerVisible();
        var previous = state.reader();
        EngineState reader;
        if (previous != null && previous.names().equals(granted) && previous.organization().equals(projected)
                && granted.stream().allMatch(name -> administrator.find(name).sharesPayload(previous.find(name)))) {
            reader = previous;
        } else {
            var candidate = new Candidate();
            for (Document document : administrator.documents) {
                String name = document.getFilename();
                if (granted.contains(name)) { candidate.add(administrator.find(name), Integer.MAX_VALUE); }
            }
            reader = candidate.finish().withOrganization(projected);
        }
        return new EngineState(administrator, organization, reader);
    }

    // Exact filename lookup within one published generation.
    IndexedContent findIndexedContent(String exactName) {
        EngineState snapshot = state;
        return snapshot.find(exactName);
    }

    public byte[] getIndexedDocumentBytes(String filename) {
        IndexedContent content = findIndexedContent(filename);
        return content == null ? null : content.copyOriginalBytes();
    }

    public List<SearchResult> search(String query) {
        return search(query, null);
    }

    List<SearchResult> search(String query, String category) {
        EngineState snapshot = state;
        var eligible = snapshot.eligibility(category);
        List<Document> documents = snapshot.documents;
        InvertedIndex index = snapshot.index;
        // Count each distinct query term once; repetition does not inflate its weight.
        Set<String> queryTerms = new LinkedHashSet<>(processor.process(query));
        double[] scores = new double[documents.size() + 1];
        for (String term : queryTerms) {
            Map<Integer, Integer> postings = index.getPostings(term);
            if (postings.isEmpty()) {
                continue;
            }
            int documentFrequency = postings.size();
            // Smoothed IDF = ln((N + 1) / (df + 1)) + 1. TF is the raw word count.
            double idf = Math.log((documents.size() + 1.0)
                    / (documentFrequency + 1.0)) + 1.0;
            for (Map.Entry<Integer, Integer> posting : postings.entrySet()) {
                scores[posting.getKey()] += posting.getValue() * idf;
            }
        }

        List<SearchResult> results = new ArrayList<>();
        for (Document document : documents) {
            if (scores[document.getId()] > 0 && eligible.test(document)) {
                results.add(new SearchResult(document, scores[document.getId()]));
            }
        }
        // Manual insertion sort: largest score first; filename order breaks ties.
        // Initial result order is alphabetical because documents were loaded that way.
        for (int i = 1; i < results.size(); i++) {
            SearchResult current = results.get(i);
            int j = i - 1;
            while (j >= 0 && results.get(j).getScore() < current.getScore()) {
                results.set(j + 1, results.get(j));
                j--;
            }
            results.set(j + 1, current);
        }
        return results;
    }

    ClassicalRetrieval.Outcome searchClassical(String query, ClassicalRetrieval.Mode mode, Integer k) {
        return searchClassical(query, mode, k, null);
    }

    ClassicalRetrieval.Outcome searchClassical(String query, ClassicalRetrieval.Mode mode, Integer k, String category) {
        EngineState snapshot = state;
        return ClassicalRetrieval.search(query, mode, k, snapshot.vocabulary, snapshot.index, snapshot.documents,
                snapshot.eligibility(category));
    }

    /**
     * Scores posting-list candidates only and retains at most k in a worst-first
     * binary heap. Scores and query-term addition order match search() exactly.
     * No full result sort or document-text scan is needed.
     *
     * @throws IllegalArgumentException when k is less than one
     */
    public List<SearchResult> searchTopK(String query, int k) {
        return searchTopK(query, k, null);
    }

    List<SearchResult> searchTopK(String query, int k, String category) {
        EngineState snapshot = state;
        var eligible = snapshot.eligibility(category);
        List<Document> documents = snapshot.documents;
        InvertedIndex index = snapshot.index;
        if (k < 1) {
            throw new IllegalArgumentException("Top-K limit must be at least 1.");
        }
        Set<String> queryTerms = new LinkedHashSet<>(processor.process(query));
        Map<Integer, Double> scores = new HashMap<>();
        for (String term : queryTerms) {
            Map<Integer, Integer> postings = index.getPostings(term);
            if (postings.isEmpty()) {
                continue;
            }
            int documentFrequency = postings.size();
            double idf = Math.log((documents.size() + 1.0)
                    / (documentFrequency + 1.0)) + 1.0;
            for (Map.Entry<Integer, Integer> posting : postings.entrySet()) {
                int documentId = posting.getKey();
                scores.put(documentId, scores.getOrDefault(documentId, 0.0)
                        + posting.getValue() * idf);
            }
        }

        BoundedResultHeap heap = new BoundedResultHeap(k);
        for (Map.Entry<Integer, Double> candidate : scores.entrySet()) {
            if (candidate.getValue() > 0) {
                // buildIndex assigns contiguous IDs starting at 1, so metadata
                // lookup is O(1); no scan of all N documents is required.
                Document document = documents.get(candidate.getKey() - 1);
                if (eligible.test(document)) { heap.offer(new SearchResult(document, candidate.getValue())); }
            }
        }
        List<SearchResult> results = new ArrayList<>();
        while (!heap.entries.isEmpty()) {
            results.add(heap.removeWorst());
        }
        // Extractions are worst-to-best. Reverse only the retained entries.
        Collections.reverse(results);
        return results;
    }

    private static class BoundedResultHeap {
        private final int limit;
        // Grow on demand rather than allocating k slots (k may be MAX_VALUE).
        private final List<SearchResult> entries = new ArrayList<>();

        private BoundedResultHeap(int limit) {
            this.limit = limit;
        }

        private static boolean isWorse(SearchResult left, SearchResult right) {
            if (left.getScore() != right.getScore()) {
                return left.getScore() < right.getScore();
            }
            return left.getDocument().getFilename()
                    .compareTo(right.getDocument().getFilename()) > 0;
        }

        private void offer(SearchResult candidate) {
            if (entries.size() < limit) {
                entries.add(candidate);
                siftUp(entries.size() - 1);
            } else if (isWorse(entries.get(0), candidate)) {
                entries.set(0, candidate);
                siftDown(0);
            }
        }

        private void siftUp(int child) {
            while (child > 0) {
                int parent = (child - 1) / 2;
                if (!isWorse(entries.get(child), entries.get(parent))) {
                    break;
                }
                swap(child, parent);
                child = parent;
            }
        }

        private void siftDown(int parent) {
            // A node has a child iff parent < size/2. This also avoids overflow
            // in 2*parent+1 even for an unusually large heap.
            while (parent < entries.size() / 2) {
                int worseChild = 2 * parent + 1;
                int right = worseChild + 1;
                if (right < entries.size()
                        && isWorse(entries.get(right), entries.get(worseChild))) {
                    worseChild = right;
                }
                if (!isWorse(entries.get(worseChild), entries.get(parent))) {
                    break;
                }
                swap(parent, worseChild);
                parent = worseChild;
            }
        }

        private SearchResult removeWorst() {
            SearchResult worst = entries.get(0);
            SearchResult last = entries.remove(entries.size() - 1);
            if (!entries.isEmpty()) {
                entries.set(0, last);
                siftDown(0);
            }
            return worst;
        }

        private void swap(int first, int second) {
            SearchResult saved = entries.get(first);
            entries.set(first, entries.get(second));
            entries.set(second, saved);
        }
    }

    /** Matches consecutive normalized tokens, including stop words, in filename order.
     * The input is phrase text; quotation marks have no query-language meaning.
     */
    public List<Document> searchPhrase(String phrase) {
        return searchPhrase(phrase, null);
    }

    List<Document> searchPhrase(String phrase, String category) {
        EngineState snapshot = state;
        var eligible = snapshot.eligibility(category);
        List<Document> documents = snapshot.documents;
        InvertedIndex index = snapshot.index;
        List<String> terms = processor.tokenize(phrase);
        List<Document> matches = new ArrayList<>();
        if (terms.isEmpty()) {
            return matches;
        }

        List<Map<Integer, List<Integer>>> phrasePostings = new ArrayList<>();
        for (String term : terms) {
            Map<Integer, List<Integer>> positions = index.getPositionalPostings(term);
            if (positions.isEmpty()) {
                return matches;
            }
            phrasePostings.add(positions);
        }

        // Documents were loaded in filename order. Check each ID independently;
        // even several phrase occurrences produce only one matching document.
        for (Document document : documents) {
            if (!eligible.test(document)) { continue; }
            int documentId = document.getId();
            List<Integer> starts = phrasePostings.get(0).getOrDefault(documentId, List.of());
            for (int offset = 1; offset < terms.size() && !starts.isEmpty(); offset++) {
                List<Integer> positions = phrasePostings.get(offset)
                        .getOrDefault(documentId, List.of());
                starts = retainPhraseStarts(starts, positions, offset);
            }
            if (!starts.isEmpty()) {
                matches.add(document);
            }
        }
        return matches;
    }

    /**
     * Evaluates term (AND term)* groups joined by OR, without ranking.
     * Operators are standalone, whitespace-separated AND/OR (case-insensitive).
     * Each operand must normalize to exactly one Unicode token using
     * the keyword rules. Surrounding punctuation is allowed, but stop words are
     * rejected rather than silently removed. AND/OR are reserved operators.
     * Parentheses, NOT, quoted operands and wildcards are not supported.
     *
     * @throws IllegalArgumentException for null, blank or malformed expressions
     */
    public List<Document> searchBoolean(String expression) {
        return searchBoolean(expression, null);
    }

    List<Document> searchBoolean(String expression, String category) {
        EngineState snapshot = state;
        var eligible = snapshot.eligibility(category);
        List<Document> documents = snapshot.documents;
        InvertedIndex index = snapshot.index;
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("Boolean expression must not be null or blank.");
        }
        String[] parts = expression.strip().split("\\s+");
        Set<Integer> matches = new HashSet<>();
        Set<Integer> group = booleanOperandDocuments(parts[0], index);

        // Finish each AND group before including it in the OR union. Never
        // short-circuit parsing: even an unknown term must not hide invalid input.
        for (int i = 1; i < parts.length; i += 2) {
            String operator = parts[i];
            if (!operator.equalsIgnoreCase("AND") && !operator.equalsIgnoreCase("OR")) {
                throw new IllegalArgumentException("Expected AND or OR, found: " + operator);
            }
            if (i + 1 == parts.length) {
                throw new IllegalArgumentException("Missing operand after " + operator + ".");
            }
            Set<Integer> next = booleanOperandDocuments(parts[i + 1], index);
            if (operator.equalsIgnoreCase("AND")) {
                group = intersectDocuments(group, next);
            } else {
                includeDocuments(matches, group);
                group = next;
            }
        }
        includeDocuments(matches, group);

        // Document metadata is already in filename order; set iteration order
        // cannot affect results. No source text is read and no scores are used.
        List<Document> results = new ArrayList<>();
        for (Document document : documents) {
            if (matches.contains(document.getId()) && eligible.test(document)) {
                results.add(document);
            }
        }
        return results;
    }

    private Set<Integer> booleanOperandDocuments(String operand, InvertedIndex index) {
        if (operand.equalsIgnoreCase("AND") || operand.equalsIgnoreCase("OR")) {
            throw new IllegalArgumentException("Expected an operand, found operator: " + operand);
        }
        if (operand.equalsIgnoreCase("NOT")) {
            throw new IllegalArgumentException("NOT is not supported in Boolean expressions.");
        }
        // Reject query syntax explicitly instead of treating it as punctuation.
        for (int i = 0; i < operand.length(); i++) {
            if ("()[]{}\"'*?&|".indexOf(operand.charAt(i)) >= 0) {
                throw new IllegalArgumentException("Unsupported Boolean syntax in operand: " + operand);
            }
        }
        List<String> terms = processor.tokenize(operand);
        if (terms.size() != 1) {
            throw new IllegalArgumentException("Operand must normalize to one term; separate terms"
                    + " with AND or OR: " + operand);
        }
        String term = terms.get(0);
        // Same stop-word rule as process(); no stop word may disappear from a
        // Boolean expression, since that would silently change its meaning.
        if (TextProcessor.isStopWord(term)) {
            throw new IllegalArgumentException("Stop-word operand is not searchable: " + operand);
        }
        Set<Integer> ids = new HashSet<>();
        for (Integer documentId : index.getPostings(term).keySet()) {
            ids.add(documentId);
        }
        return ids;
    }

    private Set<Integer> intersectDocuments(Set<Integer> left, Set<Integer> right) {
        Set<Integer> intersection = new HashSet<>();
        for (Integer documentId : left) {
            if (right.contains(documentId)) {
                intersection.add(documentId);
            }
        }
        return intersection;
    }

    private void includeDocuments(Set<Integer> target, Set<Integer> source) {
        for (Integer documentId : source) {
            target.add(documentId);
        }
    }

    // Merge two sorted lists, retaining each original start p only if this term
    // occurs at p + offset. Keeping the same start across all terms prevents
    // unrelated adjacent pairs from being mistaken for one complete phrase.
    private List<Integer> retainPhraseStarts(List<Integer> starts, List<Integer> positions,
                                             int offset) {
        List<Integer> retained = new ArrayList<>();
        int startIndex = 0;
        int positionIndex = 0;
        while (startIndex < starts.size() && positionIndex < positions.size()) {
            int expectedPosition = starts.get(startIndex) + offset;
            int actualPosition = positions.get(positionIndex);
            if (actualPosition < expectedPosition) {
                positionIndex++;
            } else if (actualPosition > expectedPosition) {
                startIndex++;
            } else {
                retained.add(starts.get(startIndex));
                startIndex++;
                positionIndex++;
            }
        }
        return retained;
    }

    // Each call captures one generation. Separate calls may observe a rebuild
    // between them; these getters do not promise a cross-call transaction.
    public int getDocumentCount() {
        EngineState snapshot = state;
        return snapshot.documents.size();
    }
    /** Read-only positional snapshot, keyed by document ID, for a normalized term. */
    public Map<Integer, List<Integer>> getPositionalPostings(String term) {
        EngineState snapshot = state;
        return snapshot.index.getPositionalPostings(term);
    }

    public int getUniqueTermCount() {
        EngineState snapshot = state;
        return snapshot.index.getUniqueTermCount();
    }
    public int getTotalTokens() {
        EngineState snapshot = state;
        return snapshot.index.getTotalTokens();
    }
}
