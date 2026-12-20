import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.SutonnyBasicConverter;

public final class SutonnyBasicTests {
    public static void main(String[] args) {
        var converter = new SutonnyBasicConverter();
        check(converter, "Avgvi", "\u0986\u09ae\u09be\u09b0");
        check(converter, "Kjg", "\u0995\u09b2\u09ae");
        check(converter, "wK", "\u0995\u09bf");
        check(converter, "Mvb", "\u0997\u09be\u09a8");
        check(converter, "GK 12|", "\u098f\u0995 \u09e7\u09e8\u0964");
        var selected = converter.convert("English wK \u09ac\u09be\u0982\u09b2\u09be", 8, 10, LegacyEncoding.BIJOY_2000);
        if (!selected.text().equals("English \u0995\u09bf \u09ac\u09be\u0982\u09b2\u09be") || !selected.issues().isEmpty()) throw new AssertionError();
        for (String input : new String[]{"\u00b6", "K\u00a9", "w", "v", "K&"}) {
            var result = converter.convert(input, 0, input.length(), LegacyEncoding.BIJOY_2000);
            if (result.issues().isEmpty()) throw new AssertionError("Expected unsupported " + input);
        }
        try { converter.convert("\ud800", 0, 1, LegacyEncoding.BIJOY_2000); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { }
        System.out.println("Basic subset checks passed: 12");
    }

    private static void check(SutonnyBasicConverter converter, String input, String expected) {
        var result = converter.convert(input, 0, input.length(), LegacyEncoding.BIJOY_2000);
        if (!result.text().equals(expected) || !result.issues().isEmpty()) throw new AssertionError(input + " -> " + result);
    }
}
