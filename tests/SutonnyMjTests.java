import edu.du.iit.spl1.bijoy.ConversionResult;
import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.SutonnyMjConverter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;

public final class SutonnyMjTests {
    private static final SutonnyMjConverter CONVERTER = new SutonnyMjConverter();

    public static void main(String[] args) throws Exception {
        // Expected Unicode spellings specified independently of the reference fixture.
        equal("Av B K N", "আ ই ক ঘ");
        equal("cwo", "পড়ি");
        equal("Avwg eB cwo|", "আমি বই পড়ি।");
        equal("w³ wK&Z", "ক্তি ক্তি");
        equal("‡bŠKv", "নৌকা");
        equal("‡Kvb", "কোন");
        equal("Mªy", "গ্রু");
        equal("c„w_ex", "পৃথিবী");
        equal("Kvh©", "কার্য");
        equal("m‡e©v”P", "সর্বোচ্চ");
        equal("‡e©v", "র্বো");
        equal("‡e©Š", "র্বৌ");
        equal("A¨vbv¯Ívg", "অ্যানাস্তাম");
        equal("A¨v", "অ্যা");
        equal("G¨v", "এ্যা");
        equal("cv‡k©¦", "পার্শ্বে");
        equal("i¨ve", "র\u200d্যাব");
        equal("bK&", "নক্");
        equal("wk¶v", "শিক্ষা");
        equal("১২৩", "১২৩");
        equal("123|\tAv\r\n", "১২৩।\tআ\r\n");
        require(convert("বাংলা লেখা").text().equals("বাংলা লেখা"), "Unicode is preserved");

        var selected = CONVERTER.convert("file Avwg বাংলা", 5, 9, LegacyEncoding.BIJOY_2000);
        require(selected.text().equals("file আমি বাংলা") && selected.issues().isEmpty(), "explicit span");
        selected = CONVERTER.convert("Av", 0, 1, LegacyEncoding.BIJOY_2000);
        require(selected.text().equals("অv") && selected.issues().isEmpty(), "overlap stops at span edge");

        for (String invalid : new String[]{"¶", "(¶)", "K©©", "w", "v", "¨", "🙂", "বাংলাK", "K🙂",
                "‡e©©v", "A¨", "A&K", "A&", "A¨K"}) {
            var result = convert("Av " + invalid);
            require(result.text().equals("আ " + invalid) && result.issues().size() == 1
                    && result.issues().getFirst().start() == 3
                    && result.issues().getFirst().end() == 3 + invalid.length(), "unresolved input " + invalid);
        }
        rejects(() -> convert("\ud800"));
        rejects(() -> CONVERTER.convert("🙂", 1, 2, LegacyEncoding.BIJOY_2000));
        rejects(() -> CONVERTER.convert("A", 0, 1, LegacyEncoding.BIJOY_52));
        System.out.println("SutonnyMJ focused checks: 41 passed");
        if (args.length == 1) { compareGolden(Path.of(args[0])); }
    }

    private static void compareGolden(Path path) throws Exception {
        int count = 0;
        int matches = 0;
        int different = 0;
        int unsupported = 0;
        for (String line : Files.readAllLines(path)) {
            if (line.isBlank() || line.startsWith("#")) { continue; }
            String[] fields = line.split("\t", -1);
            String expected = nfc(fields[1].replace("<ZWJ>", "\u200d"));
            var actual = convert(fields[0]);
            count++;
            if (actual.issues().isEmpty() && actual.text().equals(expected)) {
                matches++;
            } else {
                if (actual.issues().isEmpty()) { different++; }
                else {
                    unsupported++;
                    require(fields[0].equals("t") || fields[0].equals("t "),
                            "unexpected rejected reference input " + fields[0]);
                    require(actual.text().equals(fields[0]), "rejected input must be preserved");
                }
                System.out.printf("Vector %d %s: %s -> %s (expected %s)%n", count,
                        actual.issues().isEmpty() ? "different" : "unsupported", fields[0], actual.text(), expected);
            }
        }
        System.out.printf("BanglaKit golden TSV: %d/%d, %d different, %d unsupported%n",
                matches, count, different, unsupported);
        require(count == 71 && matches == 69 && different == 0 && unsupported == 2,
                "unexpected results for pinned BanglaKit corpus");
    }

    private static ConversionResult convert(String input) {
        return CONVERTER.convert(input, 0, input.length(), LegacyEncoding.BIJOY_2000);
    }

    private static void equal(String input, String expected) {
        var result = convert(input);
        require(result.text().equals(nfc(expected)) && result.issues().isEmpty(),
                input + " expected " + expected + ", got " + result);
    }

    private static String nfc(String text) { return Normalizer.normalize(text, Normalizer.Form.NFC); }

    private static void rejects(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected rejected input or selection");
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
    }
}
