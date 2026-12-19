import java.util.List;

public class TokenizerParity {
    public static void main(String[] args) {
        List<String> inputs = List.of("Java 25", "\u09ac\u09be\u0982\u09b2\u09beJAVA",
                "\u09dc \u09a1\u09bc", "\u09be A\u0301", "\u09e7\u09e8 12",
                "\u0995\u09cd\u200d\u09b7", "\u09a1\u09bc\u09cd\u200c\u0995",
                "\u0995\u09cd\u200d\u200c\u09b7", "\u0130 java", "CAFE\u0301", "\u039f\u03a3'\u0391",
                "\u039f\u03a3 \u0391", "\u0130 \u039f\u03a3'\u0391 Cafe\u0301 \ud801\udc00",
                "\u09dc\u09cd\u200c\u0995 \u0995\u09cd\u200d\u09dc");
        TextProcessor processor = new TextProcessor();
        for (String input : inputs) {
            String output = String.join("|", processor.tokenize(input)) + "\n";
            try {
                System.out.write(output.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (java.io.IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }
    }
}
