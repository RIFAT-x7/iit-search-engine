package auth;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class AuthenticationFoundationTests {
    private static final String ADMIN_PASSWORD = "fixture administrator 01";
    private static final String READER_PASSWORD = "fixture পাঠক password 🔑";
    private static final String RESET_PASSWORD = "fixture reset password 02";
    private static final PasswordHasher PASSWORDS = new PasswordHasher();
    private static final AuthenticationService.AttemptPolicy NORMAL_ATTEMPTS =
            new AuthenticationService.AttemptPolicy(Duration.ofMinutes(1), 80, 150);
    private static int passed;

    private AuthenticationFoundationTests() {}

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("iit auth # ");
        try {
            fixtureCleanup();
            passwords();
            bootstrapAndMigration(root);
            storageFailures(root);
            accountLifecycle(root);
            sessionLifecycle(root);
            throttling(root);
            concurrentState(root);
            benchmark();
            System.out.println("Authentication foundation tests passed: " + passed);
        } finally {
            OwnedFixtureCleanup.delete(root);
        }
    }

    private static void fixtureCleanup() throws IOException {
        Path fixture = Files.createTempDirectory("iit-cleanup-check-");
        Path child = Files.writeString(fixture.resolve("fixture.txt"), "fixture");
        var childDos = Files.getFileAttributeView(child, java.nio.file.attribute.DosFileAttributeView.class);
        var rootDos = Files.getFileAttributeView(fixture, java.nio.file.attribute.DosFileAttributeView.class);
        if (childDos != null && rootDos != null) {
            childDos.setReadOnly(true);
            rootDos.setReadOnly(true);
        }
        OwnedFixtureCleanup.delete(fixture);
        check(!Files.exists(fixture), "owned fixture cleanup removes read-only files and directory");
    }

    private static void passwords() throws Exception {
        String first = hash(READER_PASSWORD);
        String second = hash(READER_PASSWORD);
        check(first.startsWith("$argon2id$v=19$m=19456,t=2,p=1$"), "Argon2id 1.3 PHC parameters");
        String[] parts = first.split("\\$");
        check(Base64.getDecoder().decode(parts[4]).length == 16, "128-bit salt");
        check(Base64.getDecoder().decode(parts[5]).length == 32, "256-bit hash");
        check(!parts[4].equals(second.split("\\$")[4]), "independent random salts");
        check(verify(READER_PASSWORD, first), "Unicode password verifies");
        check(!verify(ADMIN_PASSWORD, first), "incorrect password is rejected");
        check(!verify(READER_PASSWORD, first.replace("m=19456", "m=99999999")), "unbounded PHC work is rejected");
        check(!verify(READER_PASSWORD, first + "="), "padded PHC is rejected");
        check(!verify(READER_PASSWORD, first.replace("v=19", "v=16")), "wrong Argon2 version is rejected");
        expect(IllegalArgumentException.class, () -> hash("short"), "short password rejected");
        expect(IllegalArgumentException.class, () -> hash("a".repeat(257)), "oversized password rejected");
        expect(IllegalArgumentException.class, () -> hash("a".repeat(12) + '\uD800'), "ill-formed Unicode rejected");
        String limit = "a".repeat(256);
        check(verify(limit, hash(limit)), "maximum password length supported");
    }

    private static void bootstrapAndMigration(Path parent) throws Exception {
        Path root = Files.createDirectory(parent.resolve("bootstrap"));
        AccountStore.validateIfPresent(root);
        try (var contents = Files.list(root)) {
            check(contents.findAny().isEmpty(), "startup guard does not initialize storage");
        }
        expect(IOException.class, () -> AccountStore.open(root), "authenticated store cannot open before bootstrap");
        expect(IllegalArgumentException.class,
                () -> AccountBootstrap.initialize(root, "admin", ADMIN_PASSWORD.toCharArray(), RESET_PASSWORD.toCharArray()),
                "confirmation mismatch fails before initialization");
        check(!Files.exists(root.resolve(AccountStore.MARKER)), "mismatch leaves no initialization marker");
        check(child(root, "auth.AccountBootstrap").exit() == 1, "CLI rejects redirected input");
        check(child(root, "auth.AccountBootstrap", "unexpected-argument").exit() == 1, "CLI rejects arguments");
        AccountStore store = bootstrap(root);
        Account original = store.findByName("admin").account();
        check(original.enabled() && original.role() == Account.Role.ADMINISTRATOR && original.revision() == 1,
                "bootstrap administrator is enabled at revision one");
        AccountStore.validateIfPresent(root);
        check(AccountStore.open(root).findByName("admin").account().equals(original),
                "account UUID and state persist on reopen");
        check(!new String(Files.readAllBytes(db(root)), java.nio.charset.StandardCharsets.ISO_8859_1)
                .contains(ADMIN_PASSWORD), "database does not contain fixture plaintext");
        expect(FileAlreadyExistsException.class, () -> bootstrap(root), "repeat bootstrap is prohibited");
        try (var connection = raw(root)) {
            check(scalar(connection, "PRAGMA user_version") == 2, "new database has schema v2");
            execute(connection, "DROP TRIGGER protect_last_admin_update");
            execute(connection, "DROP TRIGGER protect_last_admin_delete");
            execute(connection, "DROP INDEX enabled_administrators");
            execute(connection, "PRAGMA user_version=1");
            execute(connection, "CREATE TRIGGER protect_last_admin_delete AFTER DELETE ON accounts BEGIN SELECT 1; END");
        }
        expect(IOException.class, () -> AccountStore.open(root), "conflicting migration fails");
        try (var connection = raw(root)) {
            check(scalar(connection, "PRAGMA user_version") == 1, "failed migration leaves old schema version");
            check(scalar(connection, "SELECT count(*) FROM sqlite_schema WHERE name='enabled_administrators'") == 0,
                    "failed migration rolls back index creation");
            check(scalar(connection, "SELECT count(*) FROM sqlite_schema WHERE name='protect_last_admin_update'") == 0,
                    "failed migration rolls back trigger creation");
            execute(connection, "DROP TRIGGER protect_last_admin_delete");
        }
        check(AccountStore.open(root).findByName("admin").account().equals(original),
                "v1 migration preserves original account identity");
        try (var connection = raw(root)) {
            check(scalar(connection, "PRAGMA user_version") == 2, "v1 migration commits v2");
            expect(SQLException.class, () -> execute(connection, "DELETE FROM accounts"), "schema protects last admin deletion");
            expect(SQLException.class, () -> execute(connection, "UPDATE accounts SET enabled=0"),
                    "schema protects last admin update");
        }
    }

    private static void storageFailures(Path parent) throws Exception {
        Path missing = Files.createDirectory(parent.resolve("missing"));
        AccountStore store = bootstrap(missing);
        Files.delete(db(missing));
        expect(IOException.class, () -> store.findByName("admin"), "open service rejects lost database");
        expect(IOException.class, () -> AccountStore.validateIfPresent(missing), "startup guard rejects lost database");
        check(!Files.exists(db(missing)), "database is never silently recreated");
        expect(FileAlreadyExistsException.class, () -> bootstrap(missing), "lost database cannot be bootstrapped over");
        Child startup = child(missing, "SearchServer", "--managed");
        check(startup.exit() == 1 && startup.output().contains("Account storage validation failed.")
                && !startup.output().contains("Listening on"), "actual managed startup fails before binding on missing storage");

        Path corrupt = Files.createDirectory(parent.resolve("corrupt"));
        bootstrap(corrupt);
        Files.writeString(db(corrupt), "not a SQLite database");
        expect(IOException.class, () -> AccountStore.validateIfPresent(corrupt), "corrupt database rejected");
        expect(FileAlreadyExistsException.class, () -> bootstrap(corrupt), "corrupt database is preserved");

        Path partial = Files.createDirectory(parent.resolve("partial"));
        Files.writeString(partial.resolve(AccountStore.MARKER), "interrupted");
        expect(IOException.class, () -> AccountStore.validateIfPresent(partial), "partial bootstrap rejected");
        expect(FileAlreadyExistsException.class, () -> bootstrap(partial), "partial bootstrap cannot be retried blindly");

        Path swapped = Files.createDirectory(parent.resolve("swapped"));
        bootstrap(swapped);
        Files.copy(db(parent.resolve("bootstrap")), db(swapped), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        expect(IOException.class, () -> AccountStore.open(swapped), "different installation database rejected");
        Files.delete(swapped.resolve(AccountStore.MARKER));
        expect(IOException.class, () -> AccountStore.validateIfPresent(swapped), "database without marker rejected");
        Path future = Files.createDirectory(parent.resolve("future"));
        bootstrap(future);
        try (var connection = raw(future)) {
            execute(connection, "PRAGMA user_version=99");
        }
        expect(IOException.class, () -> AccountStore.open(future), "newer database version is refused");
        try (var connection = raw(future)) {
            check(scalar(connection, "PRAGMA user_version") == 99, "unknown version remains intact");
        }
    }

    private static void accountLifecycle(Path parent) throws Exception {
        Services services = services(parent, "accounts", SessionService.Policy.DEFAULT, NORMAL_ATTEMPTS);
        String admin = login(services, "ADMIN", ADMIN_PASSWORD);
        Account reader = create(services, admin, "Alice", READER_PASSWORD);
        check(reader.username().equals("alice") && reader.role() == Account.Role.READER, "reader normalized and provisioned");
        expect(IllegalStateException.class, () -> create(services, admin, "aLICE", READER_PASSWORD), "case duplicate refused");
        for (String malformed : List.of("ab", " alice", "alice ", "a/b", "বাংলা", "_alice", "aa' OR 1=1", "a".repeat(33))) {
            expect(IllegalArgumentException.class, () -> create(services, admin, malformed, READER_PASSWORD),
                    "malformed username rejected");
        }
        check(failsLogin(services, "alice", "incorrect password"), "wrong password uses empty failure");
        check(failsLogin(services, "missing-user", READER_PASSWORD), "unknown user uses same empty failure");
        String readerToken = login(services, "ALICE", READER_PASSWORD);
        expect(IllegalStateException.class, () -> create(services, readerToken, "reader02", READER_PASSWORD),
                "reader cannot provision accounts");
        expect(IllegalStateException.class,
                () -> services.management().changeRole(readerToken, reader, Account.Role.ADMINISTRATOR),
                "reader cannot elevate own privileges");
        Account disabled = services.management().setEnabled(admin, reader, false);
        check(!disabled.enabled() && disabled.revision() == reader.revision() + 1, "disable increments revision");
        check(services.sessions().validate(readerToken).isEmpty(), "disable invalidates sessions immediately");
        check(failsLogin(services, "alice", READER_PASSWORD), "disabled user receives generic failure");
        Account enabled = services.management().setEnabled(admin, disabled, true);
        String old = login(services, "alice", READER_PASSWORD);
        Account reset = services.management().resetPassword(admin, enabled, RESET_PASSWORD.toCharArray());
        check(failsLogin(services, "alice", READER_PASSWORD), "old password fails after reset");
        check(services.sessions().validate(old).isEmpty(), "reset invalidates existing session");
        String current = login(services, "alice", RESET_PASSWORD);
        check(!services.auth().changePassword(current, READER_PASSWORD.toCharArray(), ADMIN_PASSWORD.toCharArray()),
                "self-change rejects wrong current password");
        check(services.auth().changePassword(current, RESET_PASSWORD.toCharArray(), READER_PASSWORD.toCharArray()),
                "self-change verifies current password");
        check(services.sessions().validate(current).isEmpty(), "self-change revokes session");
        String restored = login(services, "alice", READER_PASSWORD);
        Account refreshed = services.sessions().validate(restored).orElseThrow();
        check(refreshed.revision() == reset.revision() + 1, "password change persists one revision");
        check(AccountStore.open(services.root()).findByName("alice").account().equals(refreshed),
                "reader state and revision persist");
        Account administrator = services.sessions().validate(admin).orElseThrow();
        expect(IllegalStateException.class, () -> services.management().setEnabled(admin, administrator, false),
                "service protects last administrator from disablement");
        expect(IllegalStateException.class, () -> services.management().changeRole(admin, administrator, Account.Role.READER),
                "service protects last administrator from demotion");
        Account promoted = services.management().changeRole(admin, refreshed, Account.Role.ADMINISTRATOR);
        check(services.sessions().validate(restored).isEmpty(), "role change invalidates session");
        check(promoted.role() == Account.Role.ADMINISTRATOR, "explicit administrator operation changes role");
        expect(IllegalStateException.class, () -> services.management().setEnabled(admin, refreshed, false),
                "stale revision cannot overwrite a role change");
        check(services.management().find(admin, promoted.id()).orElseThrow().equals(promoted), "failed update leaves state intact");
    }

    private static void sessionLifecycle(Path parent) throws Exception {
        Services services = services(parent, "sessions", SessionService.Policy.DEFAULT, NORMAL_ATTEMPTS);
        String initial = login(services, "admin", ADMIN_PASSWORD);
        check(Base64.getUrlDecoder().decode(initial).length == 32, "session token has 256 bits");
        check(services.sessions().validate(initial + "=").isEmpty(), "malformed token rejected");
        services.clock().advance(Duration.ofMinutes(29));
        check(services.sessions().validate(initial).isPresent(), "idle expiry is refreshed by validation");
        services.clock().advance(Duration.ofMinutes(30));
        check(services.sessions().validate(initial).isEmpty(), "session expires exactly on idle boundary");
        String original = login(services, "admin", ADMIN_PASSWORD);
        services.clock().advance(Duration.ofMinutes(20));
        String rotated = services.sessions().rotate(original).orElseThrow();
        check(!original.equals(rotated) && services.sessions().validate(original).isEmpty(), "rotation replaces the old token");
        for (int i = 0; i < 22; i++) {
            services.clock().advance(Duration.ofMinutes(20));
            check(services.sessions().validate(rotated).isPresent(), "active session before absolute boundary");
        }
        services.clock().advance(Duration.ofMinutes(20));
        check(services.sessions().validate(rotated).isEmpty(), "rotation preserves absolute expiration");
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            tokens.add(login(services, "admin", ADMIN_PASSWORD));
        }
        check(tokens.stream().distinct().count() == 5, "concurrent tokens are unique");
        check(failsLogin(services, "admin", ADMIN_PASSWORD), "sixth session refused");
        services.sessions().logout(tokens.getFirst());
        check(services.sessions().validate(tokens.getFirst()).isEmpty(), "logout revokes a single session");
        String replacement = login(services, "admin", ADMIN_PASSWORD);
        check(new SessionService(AccountStore.open(services.root()), services.clock(), SessionService.Policy.DEFAULT)
                .validate(replacement).isEmpty(), "session restart invalidates tokens");
        check(services.sessions().logoutAll(replacement), "account-wide logout succeeds");
        check(services.sessions().validate(tokens.getLast()).isEmpty(), "account-wide logout revokes other sessions");

        Services limited = services(parent, "session-capacity",
                new SessionService.Policy(Duration.ofMinutes(1), Duration.ofMinutes(2), 1, 1), NORMAL_ATTEMPTS);
        String sole = login(limited, "admin", ADMIN_PASSWORD);
        create(limited, sole, "reader", READER_PASSWORD);
        check(failsLogin(limited, "reader", READER_PASSWORD), "installation session bound applies across accounts");
        limited.clock().advance(Duration.ofMinutes(1));
        check(login(limited, "reader", READER_PASSWORD) != null, "expired sessions release global capacity");
    }

    private static void throttling(Path parent) throws Exception {
        var policy = new AuthenticationService.AttemptPolicy(Duration.ofMinutes(1), 2, 4);
        Services services = services(parent, "throttle", SessionService.Policy.DEFAULT, policy);
        String admin = login(services, "admin", ADMIN_PASSWORD);
        create(services, admin, "reader", READER_PASSWORD);
        services.clock().advance(Duration.ofMinutes(1));
        check(failsLogin(services, "ADMIN", "wrong password 1"), "first failed login");
        check(failsLogin(services, "admin", "wrong password 2"), "second failed login");
        check(failsLogin(services, "AdMiN", ADMIN_PASSWORD), "normalized identifier shares throttle");
        check(failsLogin(services, "absent-a", ADMIN_PASSWORD), "unknown user consumes global allowance");
        check(failsLogin(services, "absent-b", ADMIN_PASSWORD), "distinct unknown consumes global allowance");
        check(failsLogin(services, "reader", READER_PASSWORD), "global rate limit rejects a fresh valid identifier");
        services.clock().advance(Duration.ofMinutes(1));
        check(login(services, "admin", ADMIN_PASSWORD) != null, "login recovers at throttle window boundary");
        LoginThrottle throttle = new LoginThrottle(services.clock(), policy);
        var sequence = new java.util.concurrent.atomic.AtomicInteger();
        var attempts = race(() -> throttle.allow("user-" + sequence.incrementAndGet()), 12);
        check(attempts.stream().filter(Boolean::booleanValue).count() == 4, "concurrent attempts respect global budget");
    }

    private static void concurrentState(Path parent) throws Exception {
        Path race = Files.createDirectory(parent.resolve("bootstrap-race"));
        List<Boolean> claims = race(() -> {
            try {
                bootstrap(race);
                return true;
            } catch (FileAlreadyExistsException lost) {
                return false;
            }
        }, 2);
        check(claims.stream().filter(Boolean::booleanValue).count() == 1, "concurrent bootstrap has one winner");
        AccountStore store = AccountStore.open(race);
        check(store.findByName("admin") != null, "bootstrap winner is durable");
        Account admin = store.findByName("admin").account();
        String hash = hash(READER_PASSWORD);
        var creates = race(() -> {
            try {
                store.createReader(admin, "dupe", hash);
                return true;
            } catch (IllegalStateException duplicate) {
                return false;
            }
        }, 4);
        check(creates.stream().filter(Boolean::booleanValue).count() == 1, "concurrent normalized insert has one winner");
        Account reader = store.findByName("dupe").account();
        var changes = race(() -> {
            try {
                store.update(admin, reader, null, false, null, true);
                return true;
            } catch (IllegalStateException stale) {
                return false;
            }
        }, 4);
        check(changes.stream().filter(Boolean::booleanValue).count() == 1, "revision check prevents lost concurrent updates");
        Account after = store.findById(reader.id());
        check(after.revision() == reader.revision() + 1 && !after.enabled(), "concurrent update persists exactly once");
        Account second = store.update(admin, after, Account.Role.ADMINISTRATOR, true, null, true);
        List<Account> admins = List.of(admin, second);
        var completed = new java.util.concurrent.atomic.AtomicInteger();
        var disable = race(() -> {
            Account actor = admins.get(completed.getAndIncrement());
            try {
                store.update(actor, actor, null, false, null, true);
                return true;
            } catch (IllegalStateException last) {
                return false;
            }
        }, 2);
        check(disable.stream().filter(Boolean::booleanValue).count() == 1, "competing admin disables leave one enabled");
        Account remaining = store.findById(admin.id());
        if (!remaining.enabled()) {
            remaining = store.findById(second.id());
        }
        Account active = remaining;
        MutableClock clock = new MutableClock();
        SessionService sessions = new SessionService(store, clock, SessionService.Policy.DEFAULT);
        var sessionsCreated = race(() -> sessions.issue(active), 12);
        check(sessionsCreated.stream().filter(java.util.Optional::isPresent).count() == 5,
                "concurrent issuance respects per-account cap");
        String token = sessionsCreated.stream().flatMap(java.util.Optional::stream).findFirst().orElseThrow();
        var rotations = race(() -> sessions.rotate(token), 4);
        check(rotations.stream().filter(java.util.Optional::isPresent).count() == 1, "concurrent rotation has one winner");
        String winner = rotations.stream().flatMap(java.util.Optional::stream).findFirst().orElseThrow();
        check(sessions.validate(winner).isPresent() && sessions.validate(token).isEmpty(), "only rotated token remains valid");
        AccountStore.open(race).update(active, active, null, null, hash(RESET_PASSWORD), false);
        check(sessions.validate(winner).isEmpty(), "revision check invalidates across store instances");
        try (var blocker = raw(race)) {
            execute(blocker, "BEGIN IMMEDIATE");
            long start = System.nanoTime();
            Account current = store.findById(active.id());
            expect(IOException.class, () -> store.createReader(current, "locked", hash), "busy writer fails safely");
            check(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(6)) < 0,
                    "SQLite wait is bounded");
            execute(blocker, "ROLLBACK");
            check(store.findByName("locked") == null, "busy operation leaves no partial insert");
        }
    }

    private static void benchmark() {
        char[] input = READER_PASSWORD.toCharArray();
        try {
            String encoded = PASSWORDS.hash(input);
            for (int i = 0; i < 5; i++) {
                PASSWORDS.hash(input);
                PASSWORDS.verify(input, encoded);
            }
            long[] hashNanos = new long[15];
            long[] verifyNanos = new long[15];
            for (int i = 0; i < hashNanos.length; i++) {
                long start = System.nanoTime();
                PASSWORDS.hash(input);
                hashNanos[i] = System.nanoTime() - start;
                start = System.nanoTime();
                if (!PASSWORDS.verify(input, encoded)) {
                    throw new AssertionError("Benchmark verification failed");
                }
                verifyNanos[i] = System.nanoTime() - start;
            }
            Arrays.sort(hashNanos);
            Arrays.sort(verifyNanos);
            System.out.printf(java.util.Locale.ROOT,
                    "Argon2id benchmark (15 samples, ms): hash median %.2f p95 %.2f, verify median %.2f p95 %.2f%n",
                    hashNanos[7] / 1e6, hashNanos[14] / 1e6, verifyNanos[7] / 1e6, verifyNanos[14] / 1e6);
        } finally {
            Arrays.fill(input, '\0');
        }
    }

    private static AccountStore bootstrap(Path root) throws IOException {
        AccountBootstrap.initialize(root, "Admin", ADMIN_PASSWORD.toCharArray(), ADMIN_PASSWORD.toCharArray());
        return AccountStore.open(root);
    }

    private record Services(Path root, MutableClock clock, SessionService sessions,
                            AuthenticationService auth, AccountManagementService management) {}

    private static Services services(Path parent, String name, SessionService.Policy policy,
                                     AuthenticationService.AttemptPolicy attempts) throws IOException {
        Path root = Files.createDirectory(parent.resolve(name));
        AccountStore store = bootstrap(root);
        MutableClock clock = new MutableClock();
        SessionService sessions = new SessionService(store, clock, policy);
        return new Services(root, clock, sessions, new AuthenticationService(sessions, PASSWORDS, clock, attempts),
                new AccountManagementService(sessions, PASSWORDS));
    }

    private static Account create(Services services, String admin, String name, String password) throws IOException {
        return services.management().createReader(admin, name, password.toCharArray());
    }

    private static String login(Services services, String username, String password) throws IOException {
        return services.auth().login(username, password.toCharArray()).orElseThrow();
    }

    private static boolean failsLogin(Services services, String username, String password) throws IOException {
        return services.auth().login(username, password.toCharArray()).isEmpty();
    }

    private static String hash(String password) {
        return PASSWORDS.hash(password.toCharArray());
    }

    private static boolean verify(String password, String hash) {
        return PASSWORDS.verify(password.toCharArray(), hash);
    }

    private static Path db(Path root) {
        return root.resolve(AccountStore.DIRECTORY).resolve(AccountStore.DATABASE);
    }

    private static Connection raw(Path root) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + db(root).toUri().toASCIIString() + "?mode=rw");
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private static int scalar(Connection connection, String sql) throws SQLException {
        try (var statement = connection.prepareStatement(sql); var rows = statement.executeQuery()) {
            if (!rows.next()) {
                throw new AssertionError("Missing fixture SQL result");
            }
            return rows.getInt(1);
        }
    }

    private record Child(int exit, String output) {}

    private static Child child(Path root, String main, String... args) throws Exception {
        Path executable = Path.of(System.getProperty("java.home"), "bin", "java");
        String separator = System.getProperty("path.separator");
        String classpath = Arrays.stream(System.getProperty("java.class.path").split(Pattern.quote(separator)))
                .map(entry -> Path.of(entry).toAbsolutePath().toString()).collect(java.util.stream.Collectors.joining(separator));
        List<String> command = new ArrayList<>(List.of(executable.toString(), "--enable-native-access=ALL-UNNAMED",
                "-cp", classpath, main));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        builder.environment().put("IIT_SEARCH_ADMIN_TOKEN", "test-only-fixture-token-0123456789abcdef");
        Process child = builder.start();
        try {
            child.getOutputStream().close();
            if (!child.waitFor(10, TimeUnit.SECONDS)) {
                throw new AssertionError(main + " did not exit");
            }
            return new Child(child.exitValue(), new String(child.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static <T> List<T> race(Callable<T> action, int count) throws Exception {
        var ready = new CountDownLatch(count);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(count)) {
            var results = new ArrayList<java.util.concurrent.Future<T>>();
            for (int i = 0; i < count; i++) {
                results.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("Race start timed out");
                    }
                    return action.call();
                }));
            }
            if (!ready.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Race workers did not start");
            }
            start.countDown();
            var values = new ArrayList<T>();
            for (var result : results) {
                values.add(result.get(10, TimeUnit.SECONDS));
            }
            return values;
        }
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError(description);
        }
        passed++;
    }

    private static void expect(Class<? extends Exception> type, Callable<?> action, String description) throws Exception {
        try {
            action.call();
            throw new AssertionError(description + " did not fail");
        } catch (Exception failure) {
            check(type.isInstance(failure), description + " threw " + failure);
        }
    }

    private static void expect(Class<? extends Exception> type, CheckedRunnable action, String description) throws Exception {
        expect(type, () -> {
            action.run();
            return null;
        }, description);
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration elapsed) { now = now.plus(elapsed); }
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }
}
