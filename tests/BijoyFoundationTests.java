import edu.du.iit.spl1.bijoy.BijoyConverter;
import edu.du.iit.spl1.bijoy.ConversionResult;
import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.RuleBasedBijoyConverter;
import edu.du.iit.spl1.bijoy.VersionedLegacyMapping;
import java.util.List;

public class BijoyFoundationTests {
    private static int passed;
    private static void check(boolean value) { if (!value) throw new AssertionError(); passed++; }
    private static void rejects(Runnable action) {
        try { action.run(); throw new AssertionError("Expected rejection"); }
        catch (IllegalArgumentException expected) { passed++; }
    }
    public static void main(String[] args) {
        // These invented rules do not describe Bijoy.
        VersionedLegacyMapping rules = new VersionedLegacyMapping() {
            public String version() { return "synthetic-1"; }
            public boolean supports(LegacyEncoding variant) { return variant == LegacyEncoding.BIJOY_2000; }
            public Match match(String s, int offset, LegacyEncoding variant) {
                if (s.startsWith("ab", offset)) return new Match(Kind.MAPPED, 2, "X");
                if (s.charAt(offset) == '!') return new Match(Kind.UNSUPPORTED, 1, null);
                return new Match(Kind.UNKNOWN, Character.charCount(s.codePointAt(offset)), null);
            }
        };
        BijoyConverter converter = new RuleBasedBijoyConverter(rules);
        String input = "English ab!? \u09AC\u09BE\u0982\u09B2\u09BE";
        var result = converter.convert(input, 8, 12, LegacyEncoding.BIJOY_2000);
        check(result.text().equals("English X!? \u09AC\u09BE\u0982\u09B2\u09BE"));
        check(result.mappingVersion().equals("synthetic-1"));
        check(result.issues().equals(List.of(new ConversionResult.Issue(10, 11, VersionedLegacyMapping.Kind.UNSUPPORTED),
                new ConversionResult.Issue(11, 12, VersionedLegacyMapping.Kind.UNKNOWN))));
        check(result.equals(converter.convert(input, 8, 12, LegacyEncoding.BIJOY_2000)));
        check(converter.convert(input, 0, 0, LegacyEncoding.BIJOY_2000).text().equals(input));
        check(converter.convert("", 0, 0, LegacyEncoding.BIJOY_2000).text().isEmpty());
        check(converter.convert("\uD83D\uDE00", 0, 2, LegacyEncoding.BIJOY_2000).issues().get(0).end() == 2);
        rejects(() -> converter.convert(input, 0, 2, LegacyEncoding.BIJOY_52));
        rejects(() -> converter.convert("\uD83D\uDE00", 1, 2, LegacyEncoding.BIJOY_2000));
        rejects(() -> converter.convert("\uD800", 0, 1, LegacyEncoding.BIJOY_2000));
        rejects(() -> converter.convert(input, 12, 8, LegacyEncoding.BIJOY_2000));
        rejects(() -> new VersionedLegacyMapping.Match(VersionedLegacyMapping.Kind.MAPPED, 0, "x"));
        System.out.println("Synthetic foundation checks: " + passed + " passed");
    }
}
