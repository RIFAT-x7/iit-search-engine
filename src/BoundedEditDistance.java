/** Banded Levenshtein over code points. A return of limit + 1 means outside the band. */
final class BoundedEditDistance {
    private final int[] query;
    private final int[] first;
    private final int[] second;

    BoundedEditDistance(int[] query) {
        this.query = query;
        first = new int[query.length + 1];
        second = new int[query.length + 1];
    }

    int distance(String candidate, int length, int limit) {
        int outside = limit + 1;
        if (Math.abs(length - query.length) > limit) { return outside; }
        int[] previous = first;
        int[] current = second;
        for (int column = 0; column <= Math.min(query.length, limit); column++) {
            previous[column] = column;
        }
        if (limit < query.length) { previous[limit + 1] = outside; }
        int offset = 0;
        for (int row = 1; row <= length; row++) {
            int point = candidate.codePointAt(offset);
            offset += Character.charCount(point);
            int start = Math.max(1, row - limit);
            int end = Math.min(query.length, row + limit);
            current[start - 1] = start == 1 ? row : outside;
            int minimum = current[start - 1];
            for (int column = start; column <= end; column++) {
                current[column] = Math.min(Math.min(previous[column] + 1, current[column - 1] + 1),
                        previous[column - 1] + (query[column - 1] == point ? 0 : 1));
                minimum = Math.min(minimum, current[column]);
            }
            if (minimum > limit) { return outside; }
            if (end < query.length) { current[end + 1] = outside; }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return Math.min(outside, previous[query.length]);
    }
}
