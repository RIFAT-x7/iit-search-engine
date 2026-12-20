import edu.du.iit.spl1.bijoy.LegacyEncoding;
import edu.du.iit.spl1.bijoy.RuleBasedBijoyConverter;
import edu.du.iit.spl1.bijoy.SutonnyDigitsMapping;
import edu.du.iit.spl1.bijoy.VersionedLegacyMapping;
import java.util.List;

public class SutonnyDigitsTests {
    public static void main(String[] args) {
        var converter = new RuleBasedBijoyConverter(new SutonnyDigitsMapping());
        var result = converter.convert("A 0123456789 \u09ac\u09be\u0982\u09b2\u09be Z", 2, 12, LegacyEncoding.BIJOY_2000);
        if (!result.text().equals("A \u09e6\u09e7\u09e8\u09e9\u09ea\u09eb\u09ec\u09ed\u09ee\u09ef \u09ac\u09be\u0982\u09b2\u09be Z")
                || !result.issues().isEmpty() || !result.mappingVersion().equals("sutonny-2000-digits-1")) {
            throw new AssertionError("Digit mapping or selection");
        }
        var unsupported = converter.convert("A\u09ac\ud83d\ude00", 0, 4, LegacyEncoding.BIJOY_2000);
        if (!unsupported.text().equals("A\u09ac\ud83d\ude00") || unsupported.issues().size() != 3
                || unsupported.issues().stream().anyMatch(i -> i.kind() != VersionedLegacyMapping.Kind.UNSUPPORTED)) {
            throw new AssertionError("Unsupported content must be reported");
        }
        if (!converter.convert("", 0, 0, LegacyEncoding.BIJOY_2000).issues().equals(List.of())) throw new AssertionError();
        try {
            converter.convert("1", 0, 1, LegacyEncoding.BIJOY_52);
            throw new AssertionError("Expected unsupported variant");
        } catch (IllegalArgumentException expected) { }
        System.out.println("Digit subset checks passed: 4");
    }
}
