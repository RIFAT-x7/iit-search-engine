import auth.AccountFixture;
import auth.SessionService;

import javax.net.ssl.SSLContext;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class HttpsAuthorizationTests {
    private static final String ADMIN_PASSWORD = "fixture admin secret 01";
    private static final String READER_PASSWORD = "fixture বাংলা + reader 02 🔑";
    private static final String NEW_PASSWORD = "fixture reader reset 03";
    private static final String FIXTURE_TEXT = "protected fixture evidence";
    private static final String SESSION = "__Host-IITSESSION";
    private static final String PRELOGIN = "__Host-IITLOGIN";
    private static final String FORM = "Content-Type: application/x-www-form-urlencoded\r\n";
    private static int passed;

    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            childMain(args);
            return;
        }
        Path root = Files.createTempDirectory("iit-https-auth-").toAbsolutePath();
        try {
            String bind = HttpsTransportTests.testAddress();
            int port = HttpsTransportTests.freePort(bind);
            Path keys = Files.createDirectory(root.resolve("keys"));
            Path pass = HttpsTransportTests.secret(keys.resolve("password.txt"), UUID.randomUUID().toString());
            Path store = HttpsTransportTests.signedIdentity(keys, pass, bind);
            var config = new HashMap<>(HttpsTransportTests.configuration(bind, port, bind,
                    new HttpsTransportTests.Credentials(store, pass)));
            config.put("IIT_HTTPS_AUTH", "enabled");

            Path installation = Files.createDirectory(root.resolve("installation"));
            Path web = Files.createDirectory(installation.resolve("web"));
            try (var assets = Files.list(Path.of("web"))) {
                for (Path asset : assets.filter(Files::isRegularFile).toList()) {
                    Files.copy(asset, web.resolve(asset.getFileName()));
                }
            }
            Path originals = Files.createDirectories(installation.resolve("data/managed"));
            Files.writeString(originals.resolve("fixture.txt"), FIXTURE_TEXT);
            Path log = installation.resolve("run.log");
            Process uninitialized = child(installation, log, config, "uninitialized");
            check(finish(uninitialized) == 0 && Files.readString(log).contains("Uninitialized storage refused"),
                    "authenticated deployment refuses a missing account store");
            check(!Files.exists(installation.resolve(".iit-auth")), "server does not implicitly bootstrap accounts");
            free(new InetSocketAddress(bind, port), "HTTPS remains closed with no account store");
            AccountFixture.initialize(installation, ADMIN_PASSWORD.toCharArray());
            int lanPort;
            try (var reserved = HttpsTransportTests.listening(new InetSocketAddress(bind, port))) {
                lanPort = HttpsTransportTests.freePort(bind);
            }
            Process refused = child(installation, log, config, "lan-refused", bind, Integer.toString(lanPort));
            check(finish(refused) == 0 && Files.readString(log).contains("Legacy LAN refused"),
                    "authenticated deployment refuses the legacy LAN mode");
            free(new InetSocketAddress(bind, lanPort), "legacy LAN port stays closed");
            free(new InetSocketAddress("127.0.0.1", 8080), "legacy loopback port stays closed");

            SSLContext trust = HttpsTransportTests.trust(keys.resolve("issuer.p12"), pass, "issuer");
            var client = new Client(trust, bind, port);
            Process running = child(installation, log, config, "serve");
            try {
                await(running, log, "Authenticated fixture ready");
                boundary(client);
                loginAndAuthorization(client, running, log);
                visibility(client, running, log);
            } finally {
                check(finish(running) == 0 && Files.readString(log).contains("Authenticated fixture stopped"),
                        "authenticated server exits through its normal lifecycle");
            }
            free(new InetSocketAddress(bind, port), "authenticated HTTPS port is released");
            free(new InetSocketAddress("127.0.0.1", 8080), "loopback port remains unused after HTTPS shutdown");
            var legacy = new HashMap<>(config);
            legacy.keySet().removeIf(key -> key.startsWith("IIT_HTTPS_"));
            legacy.put("IIT_SEARCH_ADMIN_TOKEN", UUID.randomUUID().toString());
            Process downgraded = child(installation, log, legacy, "protected-refusal");
            check(finish(downgraded) == 0 && Files.readString(log).contains("Protected legacy launch refused"),
                    "missing HTTPS settings cannot reopen migrated collection with legacy bearer mode");
            free(new InetSocketAddress("127.0.0.1", 8080), "downgrade attempt did not open loopback HTTP");
            var readinessOnly = new HashMap<>(config);
            readinessOnly.remove("IIT_HTTPS_AUTH");
            readinessOnly.put("IIT_SEARCH_ADMIN_TOKEN", UUID.randomUUID().toString());
            Process readinessDowngrade = child(installation, log, readinessOnly, "protected-refusal");
            check(finish(readinessDowngrade) == 0 && Files.readString(log).contains("Protected legacy launch refused"),
                    "verified TLS in readiness-only mode does not authorize a migrated collection");
            free(new InetSocketAddress(bind, port), "refused readiness-only deployment never binds HTTPS");
            Path privateDirectory = originals.resolve(".iit-store");
            Path retainedDirectory = Files.move(privateDirectory, installation.resolve("retained-private-fixture"));
            try {
                Process lostMetadata = child(installation, log, legacy, "protected-refusal");
                check(finish(lostMetadata) == 0 && Files.readString(log).contains("Protected legacy launch refused"),
                        "losing the private directory does not allow a witnessed collection to reopen through HTTP");
                check(Files.notExists(privateDirectory), "refused HTTP startup leaves missing metadata untouched");
                free(new InetSocketAddress("127.0.0.1", 8080), "refused legacy startup leaves its listener closed");
            } finally {
                Files.move(retainedDirectory, privateDirectory);
            }
            Process restarted = child(installation, log, config, "serve");
            try {
                await(restarted, log, "Authenticated fixture ready");
                String reader = checkedCookie(client.login("fixture-reader", NEW_PASSWORD, ""), SESSION, 28800);
                check(client.get("/document/text?name=fixture.txt", reader).body().equals(FIXTURE_TEXT),
                        "reader grant persists across actual server restart");
                check(client.get("/document/download?name=restricted.txt", reader).status() == 404,
                        "new hidden upload remains private after restart");
            } finally {
                check(finish(restarted) == 0, "restarted authenticated server exits");
            }
            free(new InetSocketAddress(bind, port), "restarted HTTPS listener releases its port");
            check(Files.readString(originals.resolve("fixture.txt")).equals(FIXTURE_TEXT),
                    "original fixture survives tests");
            admissionBoundary(root, bind, trust, new HttpsTransportTests.Credentials(store, pass));
            System.out.println("HTTPS authorization tests passed: " + passed);
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) { Files.delete(path); }
            }
        }
    }

    private static void visibility(Client c, Process running, Path log) throws Exception {
        advance(running, log, 61);
        String admin = checkedCookie(c.login("fixture-admin", ADMIN_PASSWORD, ""), SESSION, 28800);
        String proof = csrf(c.get("/session", admin));
        check(c.post("/admin/accounts", admin, proof, "action=enable&username=fixture-reader").status() == 200,
                "reader enabled for visibility fixtures");
        String reader = checkedCookie(c.login("fixture-reader", NEW_PASSWORD, ""), SESSION, 28800);
        String readerProof = csrf(c.get("/session", reader));
        check(c.get("/session", reader).body().contains("\"collectionAvailable\":false"),
                "reader navigation unavailable before migration");
        check(c.post("/admin/organization", admin, proof, "action=enable-visibility&confirm=no").status() == 400,
                "migration requires explicit confirmation");
        check(c.post("/admin/organization", reader, readerProof,
                "action=enable-visibility&confirm=publish-existing").status() == 403, "reader cannot migrate collection");
        check(c.post("/admin/organization", admin, proof,
                "action=enable-visibility&confirm=publish-existing").status() == 200, "administrator explicitly enables reader visibility");
        check(c.get("/session", reader).body().contains("\"collectionAvailable\":true"), "reader sees available navigation after migration");
        for (String route : List.of("/search.html", "/reader.html?name=fixture.txt", "/app.js", "/reader.js",
                "/highlight.js", "/document-ui.js", "/categories")) {
            check(c.get(route, "").status() == 401 && c.get(route, reader).status() == 200
                    && c.get(route, admin).status() == 200, "authenticated reader surface " + route);
        }
        check(c.get("/search.html", reader).body().contains("data-reader-view=\"true\""), "reader HTML has reader navigation role");
        check(c.get("/document/text?name=fixture.txt", reader).body().equals(FIXTURE_TEXT), "reader can open canonical text");
        check(c.get("/document/view?name=fixture.txt", reader).body().equals(FIXTURE_TEXT), "reader can view allowed original");
        check(c.get("/document/download?name=fixture.txt", reader).body().equals(FIXTURE_TEXT), "reader can download allowed original");
        List<String> queries = List.of("/search?q=fixture&mode=keyword&k=1", "/search?q=protected+fixture&mode=phrase",
                "/search?q=protected+AND+fixture&mode=boolean", "/search?q=fixtura&mode=fuzzy&k=1",
                "/search?q=fix&mode=prefix&k=1", "/search?q=ixt&mode=substring&k=1");
        var before = new ArrayList<String>();
        for (String query : queries) {
            var response = c.get(query, reader);
            check(response.status() == 200 && response.body().contains("fixture.txt"), "reader search succeeds " + query);
            before.add(response.body());
        }
        String categories = c.get("/categories", reader).body();
        check(categories.contains("\"count\":1"), "public categories include only accessible counts");
        check(c.send("POST", "/admin/documents?name=restricted.txt", admin, proof,
                c.origin() + "Content-Type: text/plain\r\n", "fixture protected private marker").status() == 201,
                "post-migration upload is accepted");
        check(c.post("/admin/organization", admin, proof,
                "action=create-category&label=Restricted").status() == 200, "administrator can organize the hidden document");
        var match = Pattern.compile("\"id\":\"([^\"]+)\",\"name\":\"Restricted\"")
                .matcher(c.get("/categories", admin).body());
        if (!match.find()) { throw new AssertionError("Hidden category fixture unavailable"); }
        String restricted = match.group(1);
        check(c.post("/admin/organization", admin, proof,
                "action=assign&name=restricted.txt&category=" + restricted + "&tag=do-not-share").status() == 200,
                "private categories and tags are present in the complete corpus");
        check(c.get("/categories", reader).body().equals(categories), "hidden category does not change reader choices or counts");
        for (int i = 0; i < queries.size(); i++) {
            check(c.get(queries.get(i), reader).body().equals(before.get(i)),
                    "private document does not affect reader scores, snippets or matched terms");
        }
        for (String endpoint : List.of("text", "view", "download")) {
            var hidden = c.get("/document/" + endpoint + "?name=restricted.txt", reader);
            var absent = c.get("/document/" + endpoint + "?name=absent.txt", reader);
            check(hidden.status() == 404 && absent.status() == 404 && hidden.body().equals(absent.body())
                    && !hidden.headers().toLowerCase(java.util.Locale.ROOT).contains("content-disposition:"),
                    "hidden and absent documents are indistinguishable on " + endpoint);
            check(c.get("/document/" + endpoint + "?name=restricted.txt", admin).status() == 200,
                    "administrator can read the private original " + endpoint);
        }
        var inaccessibleCategory = c.get("/search?q=fixture&category=" + restricted, reader);
        var nonexistentCategory = c.get("/search?q=fixture&category=absent", reader);
        check(inaccessibleCategory.status() == 400 && inaccessibleCategory.body().equals(nonexistentCategory.body()),
                "hidden category ID cannot be distinguished from an unknown category");
        check(c.get("/admin/documents?organization=1", reader).status() == 403, "reader cannot retrieve administrative metadata");
        check(c.post("/admin/organization", reader, readerProof,
                "action=set-visibility&name=restricted.txt&visibility=READER_VISIBLE").status() == 403,
                "reader cannot publish documents");

        String publish = "action=set-visibility&name=restricted.txt&visibility=";
        check(c.post("/admin/organization", admin, proof, publish + "READER_VISIBLE").status() == 200
                && c.get("/document/download?name=restricted.txt", reader).status() == 200,
                "publication updates direct URLs and the reader view");
        try (var operations = Executors.newFixedThreadPool(4)) {
            var inFlight = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 8; i++) {
                inFlight.add(operations.submit(() -> c.get("/document/download?name=restricted.txt", reader).status()));
            }
            check(c.post("/admin/organization", admin, proof, publish + "ADMIN_ONLY").status() == 200,
                    "administrator revokes visibility during concurrent reads");
            for (var operation : inFlight) {
                if (!List.of(200, 404, 409).contains(operation.get(10, TimeUnit.SECONDS))) {
                    throw new AssertionError("Unexpected visibility race response");
                }
            }
            check(c.get("/document/download?name=restricted.txt", reader).status() == 404
                    && c.get("/categories", reader).body().equals(categories),
                    "requests after revocation observe only the new reader generation");
        }
        String alternate = checkedCookie(c.login("fixture-admin", ADMIN_PASSWORD, ""), SESSION, 28800);
        String otherProof = csrf(c.get("/session", alternate));
        var reservation = c.post("/admin/bijoy/reservation", admin, proof, null);
        var id = Pattern.compile("[0-9a-f]{64}").matcher(reservation.body());
        if (reservation.status() != 200 || !id.find()) { throw new AssertionError("Could not reserve Bijoy review"); }
        String cancel = "session=" + id.group();
        check(c.send("DELETE", "/admin/bijoy/discovery", alternate, otherProof, c.origin() + FORM, cancel).status() == 409,
                "another administrator session cannot use the review capability");
        check(c.send("DELETE", "/admin/bijoy/discovery", admin, proof, c.origin() + FORM, cancel).status() == 200,
                "owning administrator session can release the review");
        endpointMatrix(c, admin, proof, reader, readerProof);
    }

    private static void endpointMatrix(Client c, String admin, String adminCsrf, String reader, String readerCsrf)
            throws IOException {
        for (String path : List.of("/", "/auth.js", "/styles.css", "/ui.js", "/ready")) {
            check(c.get(path, "").status() == 200 && c.get(path, reader).status() == 200
                    && c.get(path, admin).status() == 200, "public GET matrix " + path);
        }
        for (String token : List.of("", reader, admin)) {
            Challenge challenge = c.challenge();
            check(c.login(challenge, "unassigned-fixture", "disposable non-matching phrase", token, challenge.csrf())
                    .status() == 401, "public challenge and generic login behavior with each session state");
        }
        for (String path : List.of("/session", "/search.html", "/reader.html?name=fixture.txt", "/app.js",
                "/reader.js", "/highlight.js", "/document-ui.js", "/search?q=fixture", "/categories",
                "/document/text?name=fixture.txt", "/document/view?name=fixture.txt", "/document/download?name=fixture.txt")) {
            check(c.get(path, "").status() == 401 && c.get(path, reader).status() == 200
                    && c.get(path, admin).status() == 200, "session GET matrix " + path);
        }
        for (String path : List.of("/admin.html", "/admin.js", "/admin.css", "/admin/documents?organization=1",
                "/admin/accounts?username=fixture-reader")) {
            check(c.get(path, "").status() == 401 && c.get(path, reader).status() == 403
                    && c.get(path, admin).status() == 200, "administrator GET matrix " + path);
        }
        for (String rule : List.of("POST /admin/documents", "PUT /admin/documents", "DELETE /admin/documents",
                "POST /admin/organization", "POST /admin/accounts", "POST /admin/bijoy/reservation",
                "POST /admin/bijoy/discover", "POST /admin/bijoy/preview", "POST /admin/bijoy/commit",
                "DELETE /admin/bijoy/discovery", "DELETE /admin/bijoy/session")) {
            String[] route = rule.split(" ", 2);
            String headers = c.origin() + FORM;
            String invalid = "unrecognized=fixture";
            check(c.send(route[0], route[1], "", "", headers, invalid).status() == 401
                    && c.send(route[0], route[1], reader, readerCsrf, headers, invalid).status() == 403
                    && c.send(route[0], route[1], admin, adminCsrf, headers, invalid).status() == 400,
                    "administrator mutation matrix reaches input checks only for the administrator " + rule);
        }
        for (String path : List.of("/search/", "/%73earch", "/document/%74ext", "/admin/documents/", "/admin//accounts",
                "/admin/./accounts", "/health", "/%75i.js", "/ui.js/")) {
            check(c.get(path, "").status() == 404 && c.get(path, reader).status() == 404
                    && c.get(path, admin).status() == 404, "unregistered route spelling remains closed " + path);
        }
        check(c.get("/reader.html?name=fixture.txt", reader).body().contains("data-reader-view=\"true\"")
                && !c.get("/reader.html?name=fixture.txt", admin).body().contains("data-reader-view=\"true\""),
                "reader shell receives only its navigation hint");
        check(c.send("HEAD", "/session", reader, "", "", null).status() == 405,
                "unsupported read method does not return authenticated session data");
        check(c.send("OPTIONS", "/admin/accounts", admin, adminCsrf, c.origin(), null).status() == 405,
                "unexpected administrative method is not registered");
        check(c.send("POST", "/logout", "", "", c.origin(), null).status() == 401,
                "anonymous client cannot log out an account");
        check(c.post("/logout", reader, readerCsrf, null).status() == 200 && c.get("/session", reader).status() == 401,
                "reader logout revokes the active session");
        check(c.post("/logout", admin, adminCsrf, null).status() == 200 && c.get("/session", admin).status() == 401,
                "administrator logout revokes the active session");
    }

    private static void admissionBoundary(Path root, String bind, SSLContext trust, HttpsTransportTests.Credentials credentials)
            throws Exception {
        Path installation = Files.createDirectory(root.resolve("admission"));
        AccountFixture.initialize(installation, ADMIN_PASSWORD.toCharArray());
        Path corpus = Files.createDirectory(installation.resolve("collection"));
        Files.writeString(corpus.resolve("notice.txt"), FIXTURE_TEXT);
        int port = HttpsTransportTests.freePort(bind);
        var settings = new HashMap<>(HttpsTransportTests.configuration(bind, port, bind, credentials));
        settings.put("IIT_HTTPS_AUTH", "enabled");
        var transport = HttpsTransport.configure(settings);
        var clock = Clock.systemUTC();
        var accountStore = auth.AccountStore.open(installation);
        var sessions = new SessionService(accountStore, clock, SessionService.Policy.DEFAULT);
        var passwords = new auth.PasswordHasher();
        var authService = new auth.AuthenticationService(sessions, passwords, clock,
                auth.AuthenticationService.AttemptPolicy.DEFAULT);
        var management = new auth.AccountManagementService(sessions, passwords);
        String admin = authService.login("fixture-admin", ADMIN_PASSWORD.toCharArray()).orElseThrow();
        var readerAccount = management.createReader(admin, "boundary-reader", READER_PASSWORD.toCharArray());
        String reader = authService.login("boundary-reader", READER_PASSWORD.toCharArray()).orElseThrow();
        try (var store = DocumentStore.openAuthenticated(corpus, false, null, null);
             var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            store.enableVisibility();
            var stage = new AtomicReference<AdmissionPause>();
            var router = new AuthorizationHttp(transport, authService, sessions, management, clock, store,
                    (exchange, view, readerView, guard) -> {
                        var pause = stage.getAndSet(null);
                        var item = view.find("notice.txt");
                        if (pause != null && !pause.afterAdmission()) { pause.hold(); }
                        if (!guard.allowed()) { return; }
                        if (pause != null && pause.afterAdmission()) { pause.hold(); }
                        if (item == null) { SearchServer.sendJson(exchange, 404, "{\"error\":\"Document not found.\"}"); }
                        else { SearchServer.sendBytes(exchange, item.copyOriginalBytes(), "text/plain"); }
                    }, null);
            var listener = SearchServer.Listener.prepare(transport.prepare(() -> true, router));
            try {
                listener.start(transport.socket());
                var client = new Client(trust, bind, port);
                String url = "/document/text?name=notice.txt";
                var awaiting = new AdmissionPause(false);
                stage.set(awaiting);
                var before = pool.submit(() -> client.get(url, reader));
                try {
                    awaiting.await();
                    store.setVisibility("notice.txt", DocumentOrganization.Visibility.ADMIN_ONLY);
                } finally {
                    awaiting.resume().countDown();
                }
                var rejected = before.get(10, TimeUnit.SECONDS);
                check(rejected.status() == 409 && !rejected.body().contains(FIXTURE_TEXT),
                        "revoked captured generation cannot disclose bytes before admission");
                check(client.get(url, reader).status() == 404, "next request sees the authorized view");

                store.setVisibility("notice.txt", DocumentOrganization.Visibility.READER_VISIBLE);
                var admitted = new AdmissionPause(true);
                stage.set(admitted);
                var alreadyAuthorized = pool.submit(() -> client.get(url, reader));
                try {
                    admitted.await();
                    store.setVisibility("notice.txt", DocumentOrganization.Visibility.ADMIN_ONLY);
                } finally {
                    admitted.resume().countDown();
                }
                var completed = alreadyAuthorized.get(10, TimeUnit.SECONDS);
                check(completed.status() == 200 && completed.body().equals(FIXTURE_TEXT),
                        "a response admitted before revocation may finish coherently");
                check(client.get(url, reader).status() == 404, "prior admission does not extend to later requests");

                store.setVisibility("notice.txt", DocumentOrganization.Visibility.READER_VISIBLE);
                var disabling = new AdmissionPause(false);
                stage.set(disabling);
                var oldSession = pool.submit(() -> client.get(url, reader));
                try {
                    disabling.await();
                    management.setEnabled(admin, readerAccount, false);
                } finally {
                    disabling.resume().countDown();
                }
                check(oldSession.get(10, TimeUnit.SECONDS).status() == 401,
                        "account disablement between capture and admission revokes the pending response");
            } finally {
                listener.stop();
                listener.awaitTermination();
            }
        }
        free(transport.socket(), "admission fixture releases its temporary HTTPS listener");
    }

    private record AdmissionPause(boolean afterAdmission, java.util.concurrent.CountDownLatch entered,
                                  java.util.concurrent.CountDownLatch resume) {
        AdmissionPause(boolean afterAdmission) {
            this(afterAdmission, new java.util.concurrent.CountDownLatch(1), new java.util.concurrent.CountDownLatch(1));
        }
        void await() throws InterruptedException {
            if (!entered.await(5, TimeUnit.SECONDS)) { throw new AssertionError("Admission checkpoint was not reached"); }
        }
        void hold() throws IOException {
            entered.countDown();
            try {
                if (!resume.await(5, TimeUnit.SECONDS)) { throw new IOException("Admission fixture timed out"); }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Admission fixture interrupted", interrupted);
            }
        }
    }

    private static void boundary(Client c) throws Exception {
        check(c.get("/ready", "").status() == 200, "readiness remains public");
        check(c.get("/", "").body().contains("signin-form"), "public sign-in document");
        check(c.get("/auth.js", "").status() == 200, "public sign-in script");
        check(c.get("/session", "").status() == 401, "session discovery requires authentication");
        check(c.get("/unknown", "").status() == 404 && c.get("/health", "").status() == 404, "unregistered routes closed");
        check(c.send("POST", "/login/challenge", "", "", "X-IIT-Login: 1\r\n", null).status() == 403,
                "login challenge rejects missing Origin");
        check(c.send("POST", "/login/challenge", "", "", c.origin() + "Sec-Fetch-Site: cross-site\r\nX-IIT-Login: 1\r\n", null)
                .status() == 403, "cross-site Fetch Metadata is refused");
        check(c.send("POST", "/login/challenge", "", "", c.origin(), null).status() == 403, "login challenge requires custom header");
        check(c.send("POST", "/login", "", "", c.origin() + FORM, credentials("fixture-admin", ADMIN_PASSWORD)).status() == 403,
                "login requires a pre-authentication challenge");
        check(c.get("/login/challenge", "").status() == 405, "GET cannot allocate a login challenge");
        check(c.send("HEAD", "/login/challenge", "", "", "", null).status() == 405, "HEAD cannot allocate a login challenge");
        check(c.get("/login?username=fixture-admin", "").status() == 405, "login rejects GET credentials");
        check(c.send("GET", "/search?q=fixture", "", "", "X-Role: ADMINISTRATOR\r\nAuthorization: Bearer fixture\r\n", null)
                .status() == 401, "untrusted headers do not confer identity");
        var foreign = c.send("POST", "/login/challenge", "", "",
                "Origin: https://unexpected.example\r\nX-Forwarded-Proto: https\r\nX-IIT-Login: 1\r\n", null);
        check(foreign.status() == 403 && foreign.body().equals("{\"error\":\"Request forbidden.\"}"),
                "foreign Origin receives a generic JSON denial regardless of forwarded headers");
        expectConnectionRefused(() -> HttpsTransportTests.request(null, "127.0.0.1", 8080,
                "127.0.0.1", null, "GET", "/search?q=fixture", "127.0.0.1:8080", ""));
        try {
            var plain = HttpsTransportTests.request(null, c.bind(), c.port(), c.bind(), null,
                    "POST", "/login", c.authority(), FORM, credentials("fixture-admin", ADMIN_PASSWORD));
            check(plain.status() >= 400 && !plain.headers().contains("Set-Cookie"), "plain requests cannot authenticate");
        } catch (IOException disconnected) {
            check(true, "TLS socket rejects plaintext");
        }
    }

    private static void loginAndAuthorization(Client c, Process running, Path log) throws Exception {
        Challenge proof = c.challenge();
        check(c.login(proof, "fixture-admin", ADMIN_PASSWORD, "", "wrong").status() == 403, "bad pre-login CSRF rejected");
        Challenge other = c.challenge();
        check(c.login(proof, "fixture-admin", ADMIN_PASSWORD, "", other.csrf()).status() == 403, "pre-login token bound to cookie");
        var failure = c.login(proof, "fixture-admin", "incorrect password 00", "", proof.csrf());
        check(failure.status() == 401 && setting(failure, SESSION) == null, "incorrect password does not set a session");
        check(c.login(proof, "fixture-admin", ADMIN_PASSWORD, "", proof.csrf()).status() == 403, "login challenge is single use");
        check(c.login("missing-user", ADMIN_PASSWORD, "").body().equals(failure.body()), "unknown username uses generic failure");
        Challenge malformed = c.challenge();
        var oversized = c.login(malformed, "fixture-admin", "a".repeat(9000), "", malformed.csrf());
        check(oversized.status() == 413, "login request body is bounded");

        var login = c.login("fixture-admin", ADMIN_PASSWORD, "");
        String admin = checkedCookie(login, SESSION, 28800);
        check(!login.body().contains(admin) && !login.headers().contains("Location:"), "session credential appears only in Set-Cookie");
        var discover = c.get("/session", admin);
        check(discover.body().contains("\"username\":\"fixture-admin\"") && discover.body().contains("ADMINISTRATOR")
                && !discover.body().contains("revision") && !discover.body().contains("password") && !discover.body().contains(admin),
                "session identity omits internal account and token data");
        String csrf = csrf(discover);
        check(c.get("/session", admin).body().equals(discover.body()), "session-bound CSRF is stable for this sign-in");
        check(c.send("GET", "/session", admin, "", "Cookie: " + SESSION + "=" + admin + "\r\n", null)
                .status() == 401, "duplicate session cookies are rejected");
        String replaced = checkedCookie(c.login("fixture-admin", ADMIN_PASSWORD, admin), SESSION, 28800);
        check(!admin.equals(replaced) && c.get("/session", admin).status() == 401, "fresh login replaces and revokes prior session");
        admin = replaced;
        String newerCsrf = csrf(c.get("/session", admin));
        check(!newerCsrf.equals(csrf), "session replacement rotates CSRF");
        csrf = newerCsrf;

        String create = "action=create&" + credentials("fixture-reader", READER_PASSWORD);
        check(c.post("/admin/accounts", admin, "", create).status() == 403, "administrative mutation requires CSRF");
        check(c.send("POST", "/admin/accounts", admin, csrf, FORM, create).status() == 403, "administrative mutation requires Origin");
        check(c.post("/admin/accounts", admin, csrf, create).status() == 201, "administrator provisions a reader");
        String reader = checkedCookie(c.login("fixture-reader", READER_PASSWORD, ""), SESSION, 28800);
        String readerProof = csrf(c.get("/session", reader));
        check(c.get("/session", reader).body().contains("READER"), "reader discovers their own identity");

        for (String route : List.of("/search.html", "/reader.html?name=fixture.txt", "/admin.html", "/categories",
                "/document/text?name=fixture.txt", "/document/view?name=fixture.txt", "/document/download?name=fixture.txt",
                "/admin/documents?organization=1", "/admin/accounts?username=fixture-admin", "/app.js", "/admin.js",
                "/search?q=fixture&mode=keyword", "/search?q=fixture&mode=phrase", "/search?q=fixture&mode=boolean",
                "/search?q=fixture&mode=fuzzy", "/search?q=fixture&mode=prefix", "/search?q=fixture&mode=substring")) {
            check(c.get(route, "").status() == 401, "anonymous route denied " + route);
            var denied = c.get(route, reader);
            check(denied.status() == 403 && !denied.body().contains(FIXTURE_TEXT), "reader route denied " + route);
            check(c.get(route, admin).status() == 200, "administrator route permitted " + route);
        }
        check(c.get("/document/download?name=fixture.txt", admin).body().equals(FIXTURE_TEXT), "original download retains bytes");
        check(c.get("/document/download?name=absent.txt", reader).body().equals(c.get("/document/download?name=fixture.txt", reader).body()),
                "reader denial does not reveal file existence");
        check(c.get("/search.html", admin).body().contains("data-https-auth=\"true\""), "HTTPS HTML installs browser session adapter");
        check(c.get("/unknown", admin).status() == 404, "administrator cannot access unknown routes");
        for (String endpoint : List.of("reservation", "discover", "preview", "commit", "discovery", "session")) {
            String method = List.of("discovery", "session").contains(endpoint) ? "DELETE" : "POST";
            check(c.send(method, "/admin/bijoy/" + endpoint, reader, readerProof, c.origin(), null)
                    .status() == 403, "reader denied in existing Bijoy route " + endpoint);
        }
        check(c.post("/admin/accounts", admin, readerProof, "action=disable&username=fixture-reader").status() == 403,
                "reader CSRF does not authorize admin session");
        check(c.post("/admin/accounts", reader, readerProof, create).status() == 403, "reader cannot manage accounts");
        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            check(c.send(method, "/admin/documents?name=second.txt", admin, "", c.origin(), null).status() == 403,
                    "unsafe document method requires CSRF " + method);
        }
        check(c.send("PATCH", "/admin/documents?name=second.txt", admin, csrf, c.origin(), null).status() == 405,
                "unregistered PATCH rejected with valid CSRF");
        check(c.send("POST", "/admin/documents?name=second.txt", admin, csrf,
                c.origin() + "Content-Type: text/plain; charset=utf-8\r\n", "fixture addition").status() == 201,
                "HTTPS manager uses existing document upload");
        check(c.post("/admin/organization", admin, csrf, "action=create-category&label=Fixture").status() == 200,
                "HTTPS manager uses existing organization operation");
        check(c.get("/categories", admin).body().contains("Fixture"), "organization mutation appears in protected read");
        check(c.send("DELETE", "/admin/documents?name=second.txt", admin, csrf, c.origin(), null).status() == 200,
                "administrator removes only the disposable added document");
        check(c.post("/admin/accounts", admin, csrf, "action=disable&username=fixture-admin").status() == 409,
                "last administrator protection survives HTTP integration");

        concurrentRequests(c, admin, reader);
        check(c.post("/admin/accounts", admin, csrf, "action=reset&" + credentials("fixture-reader", NEW_PASSWORD)).status() == 200,
                "administrator resets reader password");
        check(c.get("/session", reader).status() == 401, "revision change revokes reader session");
        reader = checkedCookie(c.login("fixture-reader", NEW_PASSWORD, ""), SESSION, 28800);
        check(c.post("/admin/accounts", admin, csrf, "action=role&username=fixture-reader&role=ADMINISTRATOR").status() == 200,
                "explicit account role change is available to administrators");
        check(c.get("/session", reader).status() == 401, "promotion invalidates prior reader credentials");
        String promoted = checkedCookie(c.login("fixture-reader", NEW_PASSWORD, ""), SESSION, 28800);
        check(c.get("/search?q=fixture", promoted).status() == 200, "new sign-in acquires the current administrator role");
        check(c.post("/admin/accounts", admin, csrf, "action=role&username=fixture-reader&role=READER").status() == 200
                && c.get("/search?q=fixture", promoted).status() == 401, "demotion revokes existing administrator access");
        reader = checkedCookie(c.login("fixture-reader", NEW_PASSWORD, ""), SESSION, 28800);
        check(c.post("/admin/accounts", admin, csrf, "action=disable&username=fixture-reader").status() == 200,
                "administrator disables reader");
        check(c.get("/session", reader).status() == 401, "disable revokes the active cookie");
        check(c.login("fixture-reader", NEW_PASSWORD, "").body().equals(failure.body()), "disabled account uses generic failure");

        check(c.send("POST", "/logout", admin, csrf, "", null).status() == 403, "logout requires Origin");
        check(c.post("/logout", admin, "", null).status() == 403, "logout requires CSRF");
        check(c.get("/logout", admin).status() == 405 && c.get("/session", admin).status() == 200, "GET cannot sign out");
        var logout = c.post("/logout", admin, csrf, null);
        check(checkedCookie(logout, SESSION, 0).isEmpty(), "logout clears cookie with matching attributes");
        check(c.get("/session", admin).status() == 401, "logged-out cookie cannot be replayed");
        check(!Files.readString(log).contains(admin), "runtime output does not contain the session token");

        advance(running, log, 61);
        for (int i = 0; i < 5; i++) {
            check(c.login("fixture-admin", "wrong fixture password", "").status() == 401, "rejected login attempt " + (i + 1));
        }
        check(c.login("fixture-admin", ADMIN_PASSWORD, "").body().equals(failure.body()),
                "throttle returns generic failure even for a correct credential");
        advance(running, log, 61);
        admin = checkedCookie(c.login("fixture-admin", ADMIN_PASSWORD, ""), SESSION, 28800);
        Challenge expired = c.challenge();
        advance(running, log, 1800);
        check(c.get("/session", admin).status() == 401 && c.get("/search?q=fixture", admin).status() == 401, "idle expiry denies both session and data");
        check(c.login(expired, "fixture-admin", ADMIN_PASSWORD, "", expired.csrf()).status() == 403, "pre-login challenge expires");
        admin = checkedCookie(c.login("fixture-admin", ADMIN_PASSWORD, ""), SESSION, 28800);
        for (int i = 0; i < 23; i++) {
            advance(running, log, 1200);
            if (c.get("/session", admin).status() != 200) { throw new AssertionError("Active session expired early"); }
        }
        advance(running, log, 1200);
        check(c.get("/session", admin).status() == 401, "absolute expiry prevails despite activity");
    }

    private static void concurrentRequests(Client c, String admin, String reader) throws Exception {
        try (var executor = Executors.newFixedThreadPool(6)) {
            var calls = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 12; i++) {
                boolean allowed = i % 2 == 0;
                calls.add(executor.submit(() -> c.get("/document/text?name=fixture.txt", allowed ? admin : reader).status()
                        == (allowed ? 200 : 403)));
            }
            for (var result : calls) {
                if (!result.get(10, TimeUnit.SECONDS)) { throw new AssertionError("Concurrent request crossed its role boundary"); }
            }
            check(true, "concurrent admin and reader requests remain isolated");
        }
    }

    private static String credentials(String user, String password) {
        return "username=" + user + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8);
    }

    private record Challenge(String cookie, String csrf) {}
    private record Client(SSLContext trust, String bind, int port) {
        String authority() { return bind + ":" + port; }
        String origin() { return "Origin: https://" + authority() + "\r\n"; }
        HttpsTransportTests.Response get(String route, String session) throws IOException {
            return send("GET", route, session, "", "", null);
        }
        HttpsTransportTests.Response post(String route, String session, String csrf, String body) throws IOException {
            return send("POST", route, session, csrf, origin() + (body == null ? "" : FORM), body);
        }
        Challenge challenge() throws IOException {
            var response = send("POST", "/login/challenge", "", "", origin() + "X-IIT-Login: 1\r\n", null);
            return new Challenge(checkedCookie(response, PRELOGIN, 120), csrf(response));
        }
        HttpsTransportTests.Response login(String user, String password, String session) throws IOException {
            Challenge challenge = challenge();
            return login(challenge, user, password, session, challenge.csrf());
        }
        HttpsTransportTests.Response login(Challenge challenge, String user, String password, String session, String proof)
                throws IOException {
            String cookies = "Cookie: " + PRELOGIN + "=" + challenge.cookie()
                    + (session.isEmpty() ? "" : "; " + SESSION + "=" + session) + "\r\n";
            return send("POST", "/login", "", proof, origin() + FORM + cookies, credentials(user, password));
        }
        HttpsTransportTests.Response send(String method, String route, String session, String csrf, String headers, String body)
                throws IOException {
            return HttpsTransportTests.request(trust, bind, port, bind, "TLSv1.3", method, route, authority(), headers
                    + (session.isEmpty() ? "" : "Cookie: " + SESSION + "=" + session + "\r\n")
                    + (csrf.isEmpty() ? "" : "X-IIT-CSRF: " + csrf + "\r\n"), body);
        }
    }

    private static String csrf(HttpsTransportTests.Response response) {
        var match = Pattern.compile("\"csrf\":\"([A-Za-z0-9_-]{43})\"").matcher(response.body());
        if (!match.find()) { throw new AssertionError("Response did not carry a CSRF token"); }
        return match.group(1);
    }

    private static String setting(HttpsTransportTests.Response response, String name) {
        return response.headers().lines().filter(line -> line.regionMatches(true, 0, "Set-Cookie: ", 0, 12))
                .map(line -> line.substring(12)).filter(line -> line.startsWith(name + "=")).findFirst().orElse(null);
    }

    private static String checkedCookie(HttpsTransportTests.Response response, String name, int age) {
        String header = setting(response, name);
        if (header == null || response.status() != 200 || !header.matches(Pattern.quote(name) + "="
                + (age == 0 ? "" : "[A-Za-z0-9_-]{43}")
                + Pattern.quote("; Secure; HttpOnly; Path=/; SameSite=Strict; Max-Age=" + age))) {
            throw new AssertionError("Missing or unexpected secure cookie settings, HTTP " + response.status());
        }
        return header.substring(name.length() + 1, header.indexOf(';'));
    }

    private static Process child(Path directory, Path log, Map<String, String> config, String... arguments) throws IOException {
        String separator = System.getProperty("path.separator");
        String classpath = Arrays.stream(System.getProperty("java.class.path").split(Pattern.quote(separator)))
                .map(entry -> Path.of(entry).toAbsolutePath().toString()).collect(Collectors.joining(separator));
        String sqliteTemp = Path.of(System.getProperty("org.sqlite.tmpdir", System.getProperty("java.io.tmpdir")))
                .toAbsolutePath().toString();
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED", "-Dorg.sqlite.tmpdir=" + sqliteTemp,
                "-cp", classpath, HttpsAuthorizationTests.class.getName()));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().keySet().removeIf(key -> key.startsWith("IIT_"));
        builder.environment().putAll(config);
        return builder.start();
    }

    private static void childMain(String[] args) throws Exception {
        if (args[0].equals("uninitialized")) {
            try (var unused = SearchServer.start(new String[]{"--managed"})) {
                throw new AssertionError("Uninitialized installation started");
            } catch (IOException refused) {
                if (!refused.getClass().getSimpleName().equals("AccountStorageStartupException")) { throw refused; }
                System.out.println("Uninitialized storage refused");
            }
        } else if (args[0].equals("lan-refused")) {
            try (var unused = SearchServer.start(new String[]{"--managed-lan", args[1], args[2]})) {
                throw new AssertionError("Legacy LAN started in authenticated mode");
            } catch (IllegalArgumentException refused) {
                if (!refused.getMessage().contains("without legacy LAN HTTP")) { throw refused; }
                System.out.println("Legacy LAN refused");
            }
        } else if (args[0].equals("protected-refusal")) {
            try (var unused = SearchServer.start(new String[]{"--managed"})) {
                throw new AssertionError("Protected collection was served over legacy HTTP");
            } catch (OrganizationManifest.RecoveryException refused) {
                System.out.println("Protected legacy launch refused");
            }
        } else {
            AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
            Clock clock = new Clock() {
                public Instant instant() { return now.get(); }
                public ZoneId getZone() { return ZoneOffset.UTC; }
                public Clock withZone(ZoneId zone) { return Clock.fixed(now.get(), zone); }
            };
            try (var server = SearchServer.start(new String[]{"--managed"}, null, clock, SessionService.Policy.DEFAULT)) {
                System.out.println("Authenticated fixture ready");
                var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                for (String line; (line = input.readLine()) != null;) {
                    String[] parts = line.split(" ", 2);
                    now.updateAndGet(value -> value.plusSeconds(Long.parseLong(parts[1])));
                    System.out.println("Clock advanced " + parts[0]);
                }
            }
            System.out.println("Authenticated fixture stopped");
        }
    }

    private static int changeSequence;
    private static void advance(Process process, Path log, int seconds) throws Exception {
        int change = ++changeSequence;
        process.getOutputStream().write((change + " " + seconds + "\n").getBytes(StandardCharsets.US_ASCII));
        process.getOutputStream().flush();
        await(process, log, "Clock advanced " + change);
    }

    private static void await(Process process, Path log, String message) throws Exception {
        for (int i = 0; i < 120 && process.isAlive(); i++) {
            if (Files.readAllLines(log).contains(message)) { return; }
            Thread.sleep(50);
        }
        throw new AssertionError("Fixture did not report " + message + "\n" + Files.readString(log));
    }

    private static int finish(Process process) throws Exception {
        process.getOutputStream().close();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            throw new AssertionError("Owned HTTPS integration process did not exit");
        }
        return process.exitValue();
    }

    private static void free(InetSocketAddress address, String description) throws IOException {
        try (var socket = HttpsTransportTests.listening(address)) { check(socket.isBound(), description); }
    }

    private static void expectConnectionRefused(IoRequest action) throws IOException {
        try {
            action.run();
            throw new AssertionError("HTTP collection listener is open");
        } catch (java.net.ConnectException refused) {
            check(true, "loopback HTTP collection requests cannot connect");
        }
    }

    @FunctionalInterface private interface IoRequest { void run() throws IOException; }

    private static void check(boolean condition, String description) {
        if (!condition) { throw new AssertionError(description); }
        passed++;
    }
}
