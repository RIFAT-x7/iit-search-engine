package edu.du.iit.spl1.docworker.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Closed, bounded ASCII protocol for selecting whole groups in canonical DOC text. */
public record BijoyRequest(Mode mode, Selection selection) {
    // The verified bundle advertises this conversion contract in its protocol pin.
    public static final String CONVERTER_VERSION = "bijoy-3";
    public static final int MAX_GROUPS = 256;
    private static final String ENCODING = "bijoy-2000";
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern RANGE = Pattern.compile("(0|[1-9][0-9]{0,5}):(0|[1-9][0-9]{0,5})");

    public enum Mode { DEFAULT, DISCOVER, CONVERT }

    public record Group(int start, int end) {
        public Group {
            if (start < 0 || end <= start || end > Frame.MAX_UNITS) {
                throw new IllegalArgumentException("Invalid group bounds");
            }
        }

        String wire() { return start + ":" + end; }
    }

    public record Selection(String binding, List<Group> groups) {
        public Selection {
            if (binding == null || !DIGEST.matcher(binding).matches() || groups == null
                    || groups.size() > MAX_GROUPS) {
                throw new IllegalArgumentException("Invalid selection");
            }
            groups = List.copyOf(groups);
            int end = 0;
            for (Group group : groups) {
                if (group.start() < end) { throw new IllegalArgumentException("Groups must be ordered and disjoint"); }
                end = group.end();
            }
        }

        public String discoveryPayload() {
            var result = new StringBuilder(binding);
            for (Group group : groups) { result.append('\n').append(group.wire()); }
            return result.toString();
        }

        public static Selection readDiscovery(String payload) {
            if (payload == null || payload.length() > Frame.MAX_DISCOVERY) {
                throw new IllegalArgumentException("Invalid discovery payload");
            }
            return parseSelection(payload.split("\n", -1), 0);
        }
    }

    public BijoyRequest {
        if (mode == null || (mode == Mode.CONVERT ? selection == null || selection.groups().isEmpty()
                : selection != null)) { throw new IllegalArgumentException("Invalid mode or selection"); }
    }

    public static BijoyRequest discover() { return new BijoyRequest(Mode.DISCOVER, null); }
    public static BijoyRequest convert(Selection selection) { return new BijoyRequest(Mode.CONVERT, selection); }

    public List<String> arguments() {
        if (mode == Mode.DEFAULT) { return List.of(); }
        if (mode == Mode.DISCOVER) { return List.of("discover", ENCODING); }
        var args = new ArrayList<>(List.of("convert", ENCODING, selection.binding()));
        for (Group group : selection.groups()) { args.add(group.wire()); }
        return List.copyOf(args);
    }

    public static BijoyRequest parse(String[] args) {
        if (args.length == 0) { return new BijoyRequest(Mode.DEFAULT, null); }
        if (args.length < 2 || args.length > MAX_GROUPS + 3 || !ENCODING.equals(args[1])) {
            throw new IllegalArgumentException("Unsupported conversion arguments");
        }
        if (args.length == 2 && "discover".equals(args[0])) { return discover(); }
        if (args.length >= 4 && "convert".equals(args[0])) { return convert(parseSelection(args, 2)); }
        throw new IllegalArgumentException("Unsupported conversion mode");
    }

    private static Selection parseSelection(String[] fields, int start) {
        if (fields.length - start - 1 > MAX_GROUPS) { throw new IllegalArgumentException("Too many groups"); }
        var groups = new ArrayList<Group>();
        for (int i = start + 1; i < fields.length; i++) {
            var match = RANGE.matcher(fields[i]);
            if (!match.matches()) { throw new IllegalArgumentException("Invalid group encoding"); }
            groups.add(new Group(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2))));
        }
        return new Selection(fields[start], groups);
    }
}
