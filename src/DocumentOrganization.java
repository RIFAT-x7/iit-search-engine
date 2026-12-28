import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Immutable organization data shared with one search generation. */
record DocumentOrganization(Map<String, String> categories, Map<String, Entry> entries,
                            boolean visibilityEnabled, Set<String> readerVisible) {
    static final String DEFAULT = "uncategorized";
    static final String DEFAULT_NAME = "Uncategorized";
    static final int MAX_CATEGORIES = 100;
    static final int MAX_ENTRIES = 4096;
    static final int MAX_TAGS = 12;
    static final int CATEGORY_LENGTH = 64;
    static final int TAG_LENGTH = 32;
    static final Entry UNASSIGNED = new Entry(DEFAULT, List.of());
    static final DocumentOrganization EMPTY = new DocumentOrganization(Map.of(DEFAULT, DEFAULT_NAME), Map.of());
    enum Visibility { READER_VISIBLE, ADMIN_ONLY }

    record Entry(String category, List<String> tags) {
        Entry { tags = List.copyOf(tags); }
    }

    DocumentOrganization(Map<String, String> categories, Map<String, Entry> entries) {
        this(categories, entries, false, Set.of());
    }

    DocumentOrganization {
        categories = Map.copyOf(categories);
        entries = Map.copyOf(entries);
        readerVisible = Set.copyOf(readerVisible);
        if (readerVisible.size() > MAX_ENTRIES || (!visibilityEnabled && !readerVisible.isEmpty())) {
            throw new IllegalArgumentException("Invalid document visibility grants.");
        }
    }

    Entry entry(String filename) { return entries.getOrDefault(filename, UNASSIGNED); }

    void requireCategory(String id) {
        if (!categories.containsKey(id)) { throw new IllegalArgumentException("Unknown category. Refresh the category list."); }
    }

    DocumentOrganization createCategory(String name) {
        if (categories.size() >= MAX_CATEGORIES) { throw new IllegalArgumentException("Category limit reached."); }
        return saveCategory(UUID.randomUUID().toString(), name);
    }

    DocumentOrganization renameCategory(String id, String name) {
        requireEditable(id);
        return saveCategory(id, name);
    }

    private DocumentOrganization saveCategory(String id, String name) {
        String normalized = label(name, CATEGORY_LENGTH);
        for (var existing : categories.entrySet()) {
            if (!id.equals(existing.getKey()) && key(normalized).equals(key(existing.getValue()))) {
                throw new IllegalArgumentException("A category with that name already exists.");
            }
        }
        var next = new LinkedHashMap<>(categories);
        next.put(id, normalized);
        return new DocumentOrganization(next, entries, visibilityEnabled, readerVisible);
    }

    DocumentOrganization deleteCategory(String id) {
        requireEditable(id);
        if (entries.values().stream().anyMatch(entry -> entry.category().equals(id))) {
            throw new IllegalArgumentException("Move the documents out of the category before deleting it.");
        }
        var next = new LinkedHashMap<>(categories);
        next.remove(id);
        return new DocumentOrganization(next, entries, visibilityEnabled, readerVisible);
    }

    private void requireEditable(String id) {
        requireCategory(id);
        if (DEFAULT.equals(id)) { throw new IllegalArgumentException("Uncategorized is protected."); }
    }

    DocumentOrganization assign(String filename, String category, List<String> tags) {
        requireCategory(category);
        if (tags.size() > MAX_TAGS) { throw new IllegalArgumentException("Use at most 12 tags."); }
        var keys = new LinkedHashSet<String>();
        var normalized = tags.stream().map(tag -> label(tag, TAG_LENGTH))
                .filter(tag -> keys.add(key(tag))).toList();
        var next = new LinkedHashMap<>(entries);
        var entry = new Entry(category, normalized);
        if (entry.equals(UNASSIGNED)) { next.remove(filename); }
        else { next.put(filename, entry); }
        if (next.size() > MAX_ENTRIES) { throw new IllegalArgumentException("Document organization limit reached."); }
        return new DocumentOrganization(categories, next, visibilityEnabled, readerVisible);
    }

    DocumentOrganization relocate(String from, String to) {
        if (!entries.containsKey(from) && !readerVisible.contains(from)) { return this; }
        var next = new LinkedHashMap<>(entries);
        Entry entry = next.remove(from);
        if (to != null && entry != null) { next.put(to, entry); }
        var grants = new LinkedHashSet<>(readerVisible);
        if (grants.remove(from) && to != null) { grants.add(to); }
        return new DocumentOrganization(categories, next, visibilityEnabled, grants);
    }

    DocumentOrganization enableVisibility(Set<String> existing) {
        if (visibilityEnabled) { throw new IllegalArgumentException("Document visibility has already been enabled."); }
        return new DocumentOrganization(categories, entries, true, existing);
    }

    Visibility visibility(String name) {
        return readerVisible.contains(name) ? Visibility.READER_VISIBLE : Visibility.ADMIN_ONLY;
    }

    DocumentOrganization setVisibility(String name, Visibility visibility) {
        if (!visibilityEnabled) { throw new IllegalArgumentException("Enable document visibility first."); }
        var grants = new LinkedHashSet<>(readerVisible);
        if (visibility == Visibility.READER_VISIBLE) { grants.add(name); }
        else { grants.remove(name); }
        return new DocumentOrganization(categories, entries, true, grants);
    }

    DocumentOrganization readerOrganization() {
        var labels = new LinkedHashMap<String, String>();
        var assignments = new LinkedHashMap<String, Entry>();
        labels.put(DEFAULT, DEFAULT_NAME);
        for (String filename : readerVisible) {
            String category = entry(filename).category();
            labels.put(category, categories.get(category));
            if (!DEFAULT.equals(category)) { assignments.put(filename, new Entry(category, List.of())); }
        }
        return new DocumentOrganization(labels, assignments);
    }

    static String key(String value) {
        return Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
    }

    static String label(String value, int limit) {
        String normalized = Normalizer.normalize(value.strip(), Normalizer.Form.NFC);
        if (normalized.isEmpty() || normalized.codePointCount(0, normalized.length()) > limit
                || normalized.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                        || Character.getType(cp) == Character.SURROGATE
                        || Character.getType(cp) == Character.LINE_SEPARATOR
                        || Character.getType(cp) == Character.PARAGRAPH_SEPARATOR
                        || (Character.getType(cp) == Character.FORMAT && cp != 0x200c && cp != 0x200d))) {
            throw new IllegalArgumentException("Use a nonblank label of at most " + limit + " Unicode characters.");
        }
        return normalized;
    }
}
