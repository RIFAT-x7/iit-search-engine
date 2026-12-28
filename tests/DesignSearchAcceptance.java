import auth.AccountFixture;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Starts the regular authenticated server against a new, fictional installation. */
public final class DesignSearchAcceptance {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("serve")) {
            try (var server = SearchServer.start(new String[]{"--managed"})) {
                System.out.println("Design fixture ready");
                System.in.read();
            }
            return;
        }
        String bind = HttpsTransportTests.testAddress();
        int port = HttpsTransportTests.freePort(bind);
        Path fixture = Files.createTempDirectory("iit-design-search-").toAbsolutePath();
        try {
            Path keys = Files.createDirectory(fixture.resolve("keys"));
            Path password = HttpsTransportTests.secret(keys.resolve("password.txt"), UUID.randomUUID().toString());
            Path store = HttpsTransportTests.signedIdentity(keys, password, bind);
            String adminPassword = UUID.randomUUID().toString();
            HttpsTransportTests.secret(keys.resolve("admin-password.txt"), adminPassword);
            AccountFixture.initialize(fixture, adminPassword.toCharArray());
            Path web = Files.createDirectory(fixture.resolve("web"));
            try (var assets = Files.list(Path.of("web"))) {
                for (Path asset : assets.filter(Files::isRegularFile).toList()) {
                    Files.copy(asset, web.resolve(asset.getFileName()));
                }
            }
            Path originals = Files.createDirectories(fixture.resolve("data/managed"));
            Files.writeString(originals.resolve("প্রাতিষ্ঠানিক গবেষণা ও পাঠাগার.txt"),
                    "গবেষণা ও পাঠাগার\nবাংলা নথি অনুসন্ধান ও সংরক্ষণ।\nThe library supports data science research.");
            Files.writeString(originals.resolve("Academic-library.txt"),
                    "The library preserves research records. Students use the library to find data science documents.");
            Files.writeString(originals.resolve("Research-index-and-document-collection-guidelines-for-English-and-Bangla.txt"),
                    "The library indexes original documents. বাংলা ও English একসঙ্গে অনুসন্ধান করা যায়।");
            String classPath = String.join(java.io.File.pathSeparator,
                    List.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator)).stream()
                            .map(entry -> Path.of(entry).toAbsolutePath().toString()).toList());
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                    "--enable-native-access=ALL-UNNAMED", "-cp", classPath, "DesignSearchAcceptance", "serve");
            builder.directory(fixture.toFile()).inheritIO().redirectInput(ProcessBuilder.Redirect.PIPE);
            builder.environment().keySet().removeIf(name -> name.startsWith("IIT_HTTPS_"));
            builder.environment().putAll(HttpsTransportTests.configuration(bind, port, bind,
                    new HttpsTransportTests.Credentials(store, password)));
            builder.environment().put("IIT_HTTPS_AUTH", "enabled");
            Process server = builder.start();
            try {
                System.out.println("Fixture: " + fixture);
                System.out.println("URL: https://" + bind + ":" + port + "/");
                System.out.println("Temporary issuer certificate: " + keys.resolve("issuer.cer"));
                System.out.println("User: fixture-admin. Password file: " + keys.resolve("admin-password.txt"));
                System.out.println("When finished, press Enter to stop and delete the disposable installation.");
                try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                    input.readLine();
                }
            } finally {
                server.getOutputStream().close();
                if (!server.waitFor(15, TimeUnit.SECONDS)) {
                    server.destroyForcibly();
                    server.waitFor(10, TimeUnit.SECONDS);
                    throw new IllegalStateException("Fixture server needed forced shutdown.");
                }
                if (server.exitValue() != 0) { throw new IllegalStateException("Fixture server failed."); }
            }
        } finally {
            try (var files = Files.walk(fixture)) {
                for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) { Files.delete(file); }
            }
        }
    }
}
