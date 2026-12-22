package edu.du.iit.spl1.docworker;

import edu.du.iit.spl1.bijoy.BijoyConverter;
import edu.du.iit.spl1.bijoy.ConversionResult;
import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.VersionedLegacyMapping;
import edu.du.iit.spl1.docworker.protocol.Frame;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Synthetic renderer cases. Real CFB documents are exercised by the adapter suite. */
public final class FontAwareDocTests {
    private static final LogicalDoc.RunFont LEGACY = new LogicalDoc.RunFont("sutonnymj", "sutonnymj");
    private static final LogicalDoc.RunFont ASCII = new LogicalDoc.RunFont("sutonnymj", null);
    private static final LogicalDoc.RunFont ENGLISH = new LogicalDoc.RunFont("calibri", "calibri");

    public static void main(String[] args) throws Exception {
        String bangla = "\u09AC\u09BE\u0982\u09B2\u09BE";
        var calls = new ArrayList<String>();
        BijoyConverter brackets = (text, from, to, variant) -> {
            equal(LegacyEncoding.BIJOY_52, variant);
            equal(text, text.substring(from, to));
            calls.add(text);
            return new ConversionResult("[" + text + "]", "synthetic", List.of());
        };
        var selected = new LogicalDoc.LegacyConversion(LegacyEncoding.BIJOY_52, brackets, s -> !s.equals("English"));
        var mixed = model("abx" + bangla + "English\r", List.of(run(0, 1, LEGACY), run(1, 2, LEGACY),
                run(2, 3, ENGLISH), run(3, 16, LEGACY)));
        equal("abx" + bangla + "English", body(mixed, null, 16));
        equal("[ab]x" + bangla + "English", body(mixed, selected, 16));
        equal(List.of("ab"), calls);
        System.out.println("PASS default, explicit selection, mixed fonts, split runs and native Unicode");

        var separate = model("ab\tcd\ref\r", List.of(run(0, 1, LEGACY), run(1, 5, ASCII), run(5, 9, LEGACY)));
        equal("[a][b]\t[cd]\n[ef]", body(separate, selected, 6, 9));
        System.out.println("PASS incompatible font, tab and paragraph boundaries");

        var exclusions = new LogicalDoc("aHbIcD\023x\024y\025e\r", List.of(run(0, 1, LEGACY),
                new LogicalDoc.Run(1, 2, LogicalDoc.HIDDEN, LEGACY), run(2, 3, LEGACY),
                new LogicalDoc.Run(3, 4, LogicalDoc.INSERTED, LEGACY), run(4, 5, LEGACY),
                new LogicalDoc.Run(5, 6, LogicalDoc.DELETED, LEGACY),
                new LogicalDoc.Run(6, 7, LogicalDoc.SPECIAL, LEGACY), run(7, 8, LEGACY),
                new LogicalDoc.Run(8, 9, LogicalDoc.SPECIAL, LEGACY), run(9, 10, LEGACY),
                new LogicalDoc.Run(10, 11, LogicalDoc.SPECIAL, LEGACY), run(11, 13, LEGACY)),
                List.of(new LogicalDoc.Marker(6, LogicalDoc.BEGIN, 35),
                        new LogicalDoc.Marker(8, LogicalDoc.SEPARATOR, 255), new LogicalDoc.Marker(10, LogicalDoc.END, 128)),
                Map.of(6, new LogicalDoc.FieldSpan(8, 10, 35)), Set.of());
        equal("[a][b][c][e]", body(exclusions, selected, 13));
        System.out.println("PASS hidden, revision and field boundaries");

        var table = model("a\007b\007\007", List.of(run(0, 5, LEGACY))).renderer(selected);
        table.startRow();
        table.startCell(true);
        table.cell(2, true);
        table.startCell(false);
        table.cell(4, true);
        table.rowEnd(5);
        equal("[a]\t[b]", table.finish());
        System.out.println("PASS table cell and row boundaries");

        for (var kind : List.of(VersionedLegacyMapping.Kind.UNKNOWN, VersionedLegacyMapping.Kind.UNSUPPORTED)) {
            rejects(mixed, (s, from, to, variant) -> new ConversionResult(s, "synthetic",
                    List.of(new ConversionResult.Issue(from, to, kind))), Frame.Status.PARSER_FAILURE);
        }
        rejects(mixed, (s, from, to, variant) -> new ConversionResult("x\u0000", "synthetic", List.of()),
                Frame.Status.PARSER_FAILURE);
        rejects(mixed, (s, from, to, variant) -> new ConversionResult("x".repeat(Frame.MAX_UNITS + 1),
                "synthetic", List.of()), Frame.Status.OUTPUT_LIMIT);
        System.out.println("PASS unresolved results, invalid output and output limits");
        protocolChecks();
        candidateLimit();
    }

    private static void candidateLimit() throws Exception {
        int count = BijoyRequest.MAX_GROUPS + 1;
        String raw = "Avwg\r".repeat(count);
        var doc = model(raw, List.of(run(0, raw.length(), LEGACY)));
        int[] paragraphs = java.util.stream.IntStream.rangeClosed(1, count).map(i -> i * 5).toArray();
        try {
            protocol(doc, BijoyRequest.discover(), new byte[32], paragraphs);
            throw new AssertionError("DOC candidate limit was not enforced");
        } catch (DocAdmission.Rejected rejected) {
            var wire = new ByteArrayOutputStream();
            Frame.write(wire, rejected.status, new byte[0]);
            equal(Frame.Status.CANDIDATE_LIMIT, Frame.read(wire.toByteArray(), wire.size()).status());
        }
        System.out.println("PASS DOC candidate limit has a distinct worker status");
    }

    private static void protocolChecks() throws Exception {
        byte[] digest = new byte[32];
        String raw = "Avwg\rEnglish \u09ac\r\u00b6\r";
        var doc = model(raw, List.of(run(0, 2, LEGACY), run(2, 5, LEGACY), run(5, 13, LEGACY),
                run(13, 15, ENGLISH), run(15, 17, LEGACY)));
        var discovered = protocol(doc, BijoyRequest.discover(), digest, 5, 15, 17);
        equal(Frame.Status.DISCOVERED, discovered.status());
        var response = new ByteArrayOutputStream();
        Frame.write(response, discovered.status(), Frame.encode(discovered.text()));
        equal(discovered, Frame.read(response.toByteArray(), response.size()));
        var listing = BijoyRequest.Selection.readDiscovery(discovered.text());
        equal(List.of(new BijoyRequest.Group(0, 4), new BijoyRequest.Group(5, 13),
                new BijoyRequest.Group(15, 16)), listing.groups());
        var request = BijoyRequest.convert(new BijoyRequest.Selection(listing.binding(), List.of(listing.groups().getFirst())));
        equal(request, BijoyRequest.parse(request.arguments().toArray(String[]::new)));
        equal("\u0986\u09ae\u09bf\nEnglish \u09ac\n\u00b6", protocol(doc, request, digest, 5, 15, 17).text());
        System.out.println("PASS Bijoy wire discovery, exact groups, practical conversion and unselected text");

        byte[] changed = digest.clone();
        changed[0] = 1;
        var changedGroups = model(raw, List.of(run(0, 1, ENGLISH), run(1, 13, LEGACY),
                run(13, 15, ENGLISH), run(15, 17, LEGACY)));
        protocolReject(doc, request, changed, Frame.Status.INVALID_SELECTION);
        protocolReject(changedGroups, request, digest, Frame.Status.INVALID_SELECTION);
        protocolReject(doc, BijoyRequest.convert(new BijoyRequest.Selection(listing.binding(),
                List.of(new BijoyRequest.Group(0, 2)))), digest, Frame.Status.INVALID_SELECTION);
        protocolReject(doc, BijoyRequest.convert(new BijoyRequest.Selection(listing.binding(),
                List.of(listing.groups().getLast()))), digest, Frame.Status.CONVERSION_FAILURE);
        response.reset();
        Frame.write(response, Frame.Status.CONVERSION_FAILURE, new byte[0]);
        equal(Frame.Status.CONVERSION_FAILURE, Frame.read(response.toByteArray(), response.size()).status());
        System.out.println("PASS stale document, changed structure, partial group and conversion diagnostic");
        for (String malformed : List.of("00:1", "0:0", "0:999999", "0:1\n0:1", "0:2\n1:3",
                "x".repeat(Frame.MAX_DISCOVERY + 1))) {
            try {
                BijoyRequest.Selection.readDiscovery(listing.binding() + "\n" + malformed);
                throw new AssertionError("Expected malformed discovery rejection");
            } catch (IllegalArgumentException expected) { }
        }
        System.out.println("PASS malformed, duplicate, overlapping and oversized discovery");
    }

    private static Frame.Result protocol(LogicalDoc doc, BijoyRequest request, byte[] digest, int... ends)
            throws Exception {
        var renderer = doc.protocolRenderer();
        for (int end : ends) { renderer.body(end); }
        return renderer.finish(request, digest);
    }

    private static void protocolReject(LogicalDoc doc, BijoyRequest request, byte[] digest, Frame.Status want)
            throws Exception {
        try {
            protocol(doc, request, digest, 5, 15, 17);
            throw new AssertionError("Expected " + want);
        } catch (DocAdmission.Rejected rejection) { equal(want, rejection.status); }
    }

    private static LogicalDoc.Run run(int from, int to, LogicalDoc.RunFont font) {
        return new LogicalDoc.Run(from, to, 0, font);
    }

    private static LogicalDoc model(String text, List<LogicalDoc.Run> runs) throws Exception {
        return new LogicalDoc(text, runs, List.of(), Map.of(), Set.of());
    }

    private static String body(LogicalDoc doc, LogicalDoc.LegacyConversion conversion, int... ends) throws Exception {
        var renderer = doc.renderer(conversion);
        for (int end : ends) { renderer.body(end); }
        return renderer.finish();
    }

    private static void rejects(LogicalDoc doc, BijoyConverter converter, Frame.Status status) throws Exception {
        try {
            body(doc, new LogicalDoc.LegacyConversion(LegacyEncoding.BIJOY_52, converter, s -> true), 16);
            throw new AssertionError("Expected " + status);
        } catch (DocAdmission.Rejected rejection) {
            equal(status, rejection.status);
        }
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) { throw new AssertionError("Expected " + expected + ", got " + actual); }
    }
}
