import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Offline before/after evaluation. Retained files stay in the ignored workspace. */
final class PdfFidelityEvaluation {
    record Sample(String file, String sha256, String line, String keyword, String phrase, String negative) { }
    private static final String POEM_LINE =
            "আমার সোনার বাংলা আমি তোমায় ভালবাসি চিরদিন তোমার আকাশ তোমার বাতাস আমার";
    private static final String NOTICE_LINE = "ঢাকা বিশ্ববিদ্যালয়ের শিক্ষার্থীদের জন্য গুরুত্বপূর্ণ বিজ্ঞপ্তি।";
    private static final List<Sample> RETAINED = List.of(
            new Sample("Unicode Bangla.pdf", "8512264402B82065CA4ED860505E0BE97461B6DDB72AF46ABA119FC0EAB054A1",
                    POEM_LINE, "আমার", "সোনার বাংলা", "বাংলা সোনার"),
            new Sample("Unicode Bangla + English.pdf", "9AB736AD7F1F8192848B692ABB73DE171AD2E97F8C099C2E3B4A94AA13F87C53",
                    POEM_LINE, "আমার", "সোনার বাংলা", "বাংলা সোনার"),
            new Sample("Unicode Bangla + Bijoy Bangla + English.pdf", "0A997606AB30AE48ACB21B04ED0A234A24B17AF214205AC3BE5EF0A9D4B95710",
                    NOTICE_LINE, "গুরুত্বপূর্ণ", "গুরুত্বপূর্ণ বিজ্ঞপ্তি", "বিজ্ঞপ্তি গুরুত্বপূর্ণ"),
            new Sample("Bijoy Bangla.pdf", "70C1104DA6E786E77229E4DC4E4EF08BB18A96E916D8F7A299E6F8C54076D8AC",
                    null, "রাসায়নিক", "রাসায়নিক পরিবর্তন", "পরিবর্তন রাসায়নিক"));

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        Path out = Files.createDirectory(Path.of(args[1]));
        Path synthetic = out.resolve("synthetic");
        PdfFidelityTests.writeFixtures(synthetic);
        for (var sample : List.of(
                new Sample("english.pdf", null, "English campus notice", "campus", "campus notice", "notice campus"),
                new Sample("mixed.pdf", null, "সোনার বাংলা", "সোনার", "সোনার বাংলা", "বাংলা সোনার"),
                new Sample("image-only.pdf", null, null, "image", "image only", "only image"),
                new Sample("legacy-control.pdf", null, null, "বাংলা", "সোনার বাংলা", "বাংলা সোনার"))) {
            evaluate(sample, synthetic, out);
        }
        for (var sample : RETAINED) { evaluate(sample, Path.of(args[0]), out); }
    }

    private static void evaluate(Sample sample, Path source, Path out) throws Exception {
        byte[] bytes = Files.readAllBytes(source.resolve(sample.file()));
        if (sample.sha256() != null && !HexFormat.of().withUpperCase()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).equals(sample.sha256())) {
            throw new IOException("Retained fixture identity differed: " + sample.file());
        }
        try (var store = DocumentStore.openMixed(out.resolve("managed"))) {
            String name = "sample.pdf";
            try {
                store.add(name, bytes);
            } catch (DocumentExtractionException rejected) {
                System.out.printf("%s rejected=%s%n", sample.file(), rejected.reason());
                return;
            }
            var engine = store.getSearchEngine();
            var text = engine.findIndexedContent(name).extractedText();
            String first = text.lines().filter(line -> !line.isBlank()).findFirst().orElse("");
            if (sample.line() != null) {
                var expected = normalize(sample.line());
                var actual = normalize(first);
                var expectedWords = expected.split(" ");
                var expectedPoints = expected.codePoints().boxed().toArray();
                System.out.printf("%s line CER=%d/%d WER=%d/%d%n", sample.file(),
                        distance(expectedPoints, actual.codePoints().boxed().toArray()), expectedPoints.length,
                        distance(expectedWords, actual.split(" ")), expectedWords.length);
            }
            boolean english = engine.searchPhrase("Students must submit their applications before the deadline").size() == 1
                    || engine.searchPhrase("Harbor registry").size() == 1
                    || engine.searchPhrase("Hello guys").size() == 1;
            boolean bytesEqual = Arrays.equals(bytes, engine.getIndexedDocumentBytes(name));
            System.out.printf("%s keyword=%b phrase=%b negative=%b mixedEnglish=%b original=%b BanglaLetters=%d textUnits=%d%n",
                    sample.file(), !engine.search(sample.keyword()).isEmpty(), !engine.searchPhrase(sample.phrase()).isEmpty(),
                    !engine.searchPhrase(sample.negative()).isEmpty(), english, bytesEqual,
                    text.codePoints().filter(cp -> cp >= 0x0980 && cp <= 0x09ff && Character.isLetter(cp)).count(),
                    text.length());
            if (sample.file().equals("Bijoy Bangla.pdf")) {
                System.out.println("Legacy Latin fragment keyword=" + !engine.search("ivmvqwbK").isEmpty());
            }
            store.delete(name);
            measure(sample.file(), bytes);
        }
    }

    private static String normalize(String line) {
        return Normalizer.normalize(line.strip().replaceAll("\\s+", " "), Normalizer.Form.NFC);
    }

    private static int distance(Object[] a, Object[] b) {
        int[] previous = new int[b.length + 1];
        int[] current = new int[b.length + 1];
        for (int j = 0; j <= b.length; j++) { previous[j] = j; }
        for (int i = 1; i <= a.length; i++) {
            current[0] = i;
            for (int j = 1; j <= b.length; j++) {
                current[j] = Math.min(Math.min(previous[j] + 1, current[j - 1] + 1),
                        previous[j - 1] + (Objects.equals(a[i - 1], b[j - 1]) ? 0 : 1));
            }
            int[] temp = previous;
            previous = current;
            current = temp;
        }
        return previous[b.length];
    }

    private static void measure(String name, byte[] bytes) throws Exception {
        var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().threadId();
        long[] time = new long[20];
        long[] allocated = new long[time.length];
        for (int i = -5; i < time.length; i++) {
            long before = bean.getThreadAllocatedBytes(id);
            long start = System.nanoTime();
            PdfTextExtractor.extract(bytes);
            if (i >= 0) {
                time[i] = System.nanoTime() - start;
                allocated[i] = bean.getThreadAllocatedBytes(id) - before;
            }
        }
        Arrays.sort(time);
        Arrays.sort(allocated);
        System.out.printf("%s p50Ms=%.3f p95Ms=%.3f p50AllocatedBytes=%d%n", name,
                time[9] / 1e6, time[18] / 1e6, allocated[9]);
    }
}
