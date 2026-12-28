package auth;

import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

import static auth.Account.Role.ADMINISTRATOR;
import static auth.Account.Role.READER;

public final class AccountStore {
    static final String DIRECTORY = ".iit-auth";
    static final String MARKER = ".iit-auth-initialized";
    static final String DATABASE = "accounts.sqlite";
    static final int SCHEMA_VERSION = 2;
    private static final int APPLICATION_ID = 0x49495441;
    private static final int MAX_ACCOUNTS = 4096;
    private static final long MAX_DATABASE_BYTES = 16L * 1024 * 1024;
    private static final String COLUMNS = "id, username, role, enabled, revision, password_hash";
    private final Path root;
    private final Path directory;
    private final Path database;
    private final UUID installation;

    private AccountStore(Path root, UUID installation) {
        this.root = root;
        this.directory = root.resolve(DIRECTORY);
        this.database = directory.resolve(DATABASE);
        this.installation = installation;
    }

    public static AccountStore open(Path installationRoot) throws IOException {
        Path root = checkedRoot(installationRoot);
        AccountStore store = new AccountStore(root, readMarker(root));
        store.transaction(connection -> {
            store.requireIdentity(connection);
            int version = number(connection, "PRAGMA user_version");
            if (version == 1) {
                migrateToVersion2(connection);
            } else if (version != SCHEMA_VERSION) {
                throw recoveryRequired();
            }
            store.validate(connection);
            return null;
        });
        return store;
    }

    public static void validateIfPresent(Path installationRoot) throws IOException {
        Path root = checkedRoot(installationRoot);
        if (exists(root.resolve(MARKER)) || exists(root.resolve(DIRECTORY))) {
            open(root);
        }
    }

    static Path requireUninitialized(Path installationRoot) throws IOException {
        Path root = checkedRoot(installationRoot);
        if (exists(root.resolve(MARKER)) || exists(root.resolve(DIRECTORY))) {
            throw new FileAlreadyExistsException("Account storage is already initialized or requires recovery.");
        }
        return root;
    }

    static void bootstrap(Path installationRoot, String username, String hash) throws IOException {
        String normalized = Usernames.normalize(username);
        requireHash(hash);
        Path root = requireUninitialized(installationRoot);
        UUID installation = UUID.randomUUID();
        AccountStore store = new AccountStore(root, installation);
        // Claim this installation before creating the database. A partial bootstrap
        // deliberately leaves evidence and can never be retried automatically.
        try (FileChannel marker = FileChannel.open(root.resolve(MARKER),
                java.util.Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), permissions(root, "rw-------"))) {
            ByteBuffer bytes = StandardCharsets.US_ASCII.encode(installation.toString());
            while (bytes.hasRemaining()) {
                marker.write(bytes);
            }
            marker.force(true);
        }
        Files.createDirectory(store.directory, permissions(root, "rwx------"));
        Files.createFile(store.database, permissions(root, "rw-------"));
        store.transaction(connection -> {
            execute(connection, "PRAGMA application_id = " + APPLICATION_ID);
            execute(connection, """
                    CREATE TABLE installation (
                        singleton INTEGER PRIMARY KEY CHECK (singleton = 1),
                        id TEXT NOT NULL CHECK (length(id) = 36)
                    ) STRICT
                    """);
            try (var statement = connection.prepareStatement("INSERT INTO installation VALUES (1, ?)")) {
                statement.setString(1, installation.toString());
                statement.executeUpdate();
            }
            execute(connection, """
                    CREATE TABLE accounts (
                        id TEXT PRIMARY KEY NOT NULL CHECK (length(id) = 36),
                        username TEXT NOT NULL UNIQUE CHECK (
                            length(username) BETWEEN 3 AND 32
                            AND username GLOB '[a-z0-9]*' AND username NOT GLOB '*[^a-z0-9._-]*'),
                        role TEXT NOT NULL CHECK (role IN ('ADMINISTRATOR', 'READER')),
                        enabled INTEGER NOT NULL CHECK (enabled IN (0, 1)),
                        revision INTEGER NOT NULL CHECK (revision >= 1),
                        password_hash TEXT NOT NULL CHECK (length(password_hash) BETWEEN 1 AND 128)
                    ) STRICT
                    """);
            execute(connection, "PRAGMA user_version = 1");
            insert(connection, normalized, ADMINISTRATOR, hash);
            migrateToVersion2(connection);
            store.validate(connection);
            return null;
        });
    }

    private static void migrateToVersion2(Connection connection) throws SQLException {
        execute(connection, "CREATE INDEX enabled_administrators ON accounts(id) WHERE enabled=1 AND role='ADMINISTRATOR'");
        execute(connection, """
                CREATE TRIGGER protect_last_admin_update BEFORE UPDATE OF role, enabled ON accounts
                WHEN OLD.enabled=1 AND OLD.role='ADMINISTRATOR' AND (NEW.enabled=0 OR NEW.role<>'ADMINISTRATOR')
                    AND NOT EXISTS (SELECT 1 FROM accounts
                        WHERE enabled=1 AND role='ADMINISTRATOR' AND id<>OLD.id)
                BEGIN SELECT RAISE(ABORT, 'last enabled administrator'); END
                """);
        execute(connection, """
                CREATE TRIGGER protect_last_admin_delete BEFORE DELETE ON accounts
                WHEN OLD.enabled=1 AND OLD.role='ADMINISTRATOR'
                    AND NOT EXISTS (SELECT 1 FROM accounts
                        WHERE enabled=1 AND role='ADMINISTRATOR' AND id<>OLD.id)
                BEGIN SELECT RAISE(ABORT, 'last enabled administrator'); END
                """);
        execute(connection, "PRAGMA user_version = 2");
    }

    record Credentials(Account account, String hash) {
        @Override public String toString() { return "Credentials[account=" + account + "]"; }
    }

    Credentials findByName(String normalized) throws IOException {
        try (Connection connection = connect()) {
            requireCurrent(connection);
            return find(connection, "SELECT " + COLUMNS + " FROM accounts WHERE username=?", normalized);
        } catch (SQLException failure) {
            throw storageFailure(failure);
        }
    }

    Account findById(UUID id) throws IOException {
        try (Connection connection = connect()) {
            requireCurrent(connection);
            Credentials result = findById(connection, id);
            return result == null ? null : result.account();
        } catch (SQLException failure) {
            throw storageFailure(failure);
        }
    }

    Account createReader(Account administrator, String username, String hash) throws IOException {
        String normalized = Usernames.normalize(username);
        requireHash(hash);
        return transaction(connection -> {
            requireCurrent(connection);
            requireActor(connection, administrator, true);
            if (find(connection, "SELECT " + COLUMNS + " FROM accounts WHERE username=?", normalized) != null) {
                throw new IllegalStateException("Username is already in use.");
            }
            if (number(connection, "SELECT count(*) FROM accounts") >= MAX_ACCOUNTS) {
                throw new IllegalStateException("Account capacity has been reached.");
            }
            return insert(connection, normalized, READER, hash);
        });
    }

    Account update(Account actor, Account expected, Account.Role role, Boolean enabled, String hash,
                   boolean administratorRequired) throws IOException {
        Objects.requireNonNull(expected);
        if (hash != null) {
            requireHash(hash);
        }
        if (!administratorRequired && (!expected.id().equals(actor.id()) || role != null
                || enabled != null || hash == null)) {
            throw new IllegalArgumentException("Self-service updates may only change the current account's password.");
        }
        return transaction(connection -> {
            requireCurrent(connection);
            requireActor(connection, actor, administratorRequired);
            Credentials target = findById(connection, expected.id());
            if (target == null || target.account().revision() != expected.revision()) {
                throw new IllegalStateException("Account changed. Refresh before retrying.");
            }
            Account current = target.account();
            Account.Role nextRole = role == null ? current.role() : role;
            boolean nextEnabled = enabled == null ? current.enabled() : enabled;
            if (current.role() == ADMINISTRATOR && current.enabled() && (nextRole != ADMINISTRATOR || !nextEnabled)
                    && number(connection, "SELECT count(*) FROM accounts WHERE role='ADMINISTRATOR' AND enabled=1") <= 1) {
                throw new IllegalStateException("At least one enabled administrator is required.");
            }
            long revision = Math.addExact(current.revision(), 1L);
            try (var statement = connection.prepareStatement(
                    "UPDATE accounts SET role=?, enabled=?, password_hash=?, revision=? WHERE id=? AND revision=?")) {
                statement.setString(1, nextRole.name());
                statement.setInt(2, nextEnabled ? 1 : 0);
                statement.setString(3, hash == null ? target.hash() : hash);
                statement.setLong(4, revision);
                statement.setString(5, current.id().toString());
                statement.setLong(6, current.revision());
                if (statement.executeUpdate() != 1) {
                    throw new IllegalStateException("Account changed. Refresh before retrying.");
                }
            }
            return new Account(current.id(), current.username(), nextRole, nextEnabled, revision);
        });
    }

    private static void requireActor(Connection connection, Account actor, boolean admin) throws SQLException {
        Credentials found = findById(connection, actor.id());
        if (found == null || !found.account().enabled() || found.account().revision() != actor.revision()
                || (admin && found.account().role() != ADMINISTRATOR)) {
            throw new IllegalStateException("Account is no longer authorized.");
        }
    }

    private static Account insert(Connection connection, String username, Account.Role role, String hash)
            throws SQLException {
        UUID id = UUID.randomUUID();
        try (var statement = connection.prepareStatement(
                "INSERT INTO accounts (" + COLUMNS + ") VALUES (?, ?, ?, 1, 1, ?)")) {
            statement.setString(1, id.toString());
            statement.setString(2, username);
            statement.setString(3, role.name());
            statement.setString(4, hash);
            statement.executeUpdate();
        }
        return new Account(id, username, role, true, 1);
    }

    private static Credentials findById(Connection connection, UUID id) throws SQLException {
        return find(connection, "SELECT " + COLUMNS + " FROM accounts WHERE id=?", id.toString());
    }

    private static Credentials find(Connection connection, String sql, String key) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, key);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? readAccount(rows) : null;
            }
        }
    }

    private static Credentials readAccount(ResultSet row) throws SQLException {
        try {
            String id = row.getString("id");
            String username = row.getString("username");
            Account.Role role = Account.Role.valueOf(row.getString("role"));
            int enabled = row.getInt("enabled");
            long revision = row.getLong("revision");
            String hash = row.getString("password_hash");
            if (!id.equals(UUID.fromString(id).toString()) || !username.equals(Usernames.normalize(username))
                    || enabled < 0 || enabled > 1 || revision < 1 || !PasswordHasher.supported(hash)) {
                throw new IllegalArgumentException();
            }
            return new Credentials(new Account(UUID.fromString(id), username, role, enabled == 1, revision), hash);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new SQLException("Invalid stored account.");
        }
    }

    private void validate(Connection connection) throws SQLException, IOException {
        try (var statement = connection.prepareStatement("PRAGMA integrity_check(1)");
             var rows = statement.executeQuery()) {
            if (!rows.next() || !"ok".equals(rows.getString(1)) || rows.next()) {
                throw recoveryRequired();
            }
        }
        if (number(connection, """
                SELECT count(*) FROM sqlite_schema WHERE tbl_name='accounts' AND (
                    (type='index' AND name='enabled_administrators') OR
                    (type='trigger' AND name IN ('protect_last_admin_update', 'protect_last_admin_delete')))
                """) != 3 || number(connection, "SELECT count(*) FROM accounts") > MAX_ACCOUNTS
                || number(connection, "SELECT count(*) FROM accounts WHERE role='ADMINISTRATOR' AND enabled=1") < 1) {
            throw recoveryRequired();
        }
        try (var statement = connection.prepareStatement("SELECT " + COLUMNS + " FROM accounts");
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                readAccount(rows);
            }
        }
    }

    private void requireIdentity(Connection connection) throws SQLException, IOException {
        if (number(connection, "PRAGMA application_id") != APPLICATION_ID) {
            throw recoveryRequired();
        }
        try (var statement = connection.prepareStatement("SELECT id FROM installation WHERE singleton=1");
             var rows = statement.executeQuery()) {
            if (!rows.next() || !installation.toString().equals(rows.getString(1))) {
                throw recoveryRequired();
            }
        }
    }

    private void requireCurrent(Connection connection) throws SQLException, IOException {
        requireIdentity(connection);
        if (number(connection, "PRAGMA user_version") != SCHEMA_VERSION) {
            throw recoveryRequired();
        }
    }

    private Connection connect() throws IOException, SQLException {
        if (!readMarker(root).equals(installation) || !directory.equals(checkedRoot(directory))) {
            throw recoveryRequired();
        }
        checkFile(database);
        Path journal = directory.resolve(DATABASE + "-journal");
        if (exists(journal)) {
            try {
                checkFile(journal);
            } catch (NoSuchFileException removedByAnotherConnection) {
                // A competing transaction completed after the presence check.
            }
        }
        if (exists(directory.resolve(DATABASE + "-wal")) || exists(directory.resolve(DATABASE + "-shm"))) {
            throw recoveryRequired();
        }
        SQLiteConfig configuration = new SQLiteConfig();
        configuration.resetOpenMode(SQLiteOpenMode.CREATE);
        configuration.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        configuration.setBusyTimeout(2_000);
        configuration.enforceForeignKeys(true);
        configuration.setSynchronous(SQLiteConfig.SynchronousMode.FULL);
        Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.toUri().toASCIIString(), configuration.toProperties());
        try (var statement = connection.prepareStatement("PRAGMA journal_mode"); var rows = statement.executeQuery()) {
            if (!rows.next() || !"delete".equalsIgnoreCase(rows.getString(1))) {
                throw recoveryRequired();
            }
            return connection;
        } catch (SQLException | IOException | RuntimeException failure) {
            try {
                connection.close();
            } catch (SQLException close) {
                failure.addSuppressed(close);
            }
            throw failure;
        }
    }

    @FunctionalInterface
    private interface Transaction<T> {
        T run(Connection connection) throws SQLException, IOException;
    }

    private <T> T transaction(Transaction<T> action) throws IOException {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                T result = action.run(connection);
                // Use explicit COMMIT. Xerial's Connection.commit() immediately starts another
                // IMMEDIATE transaction, which could fail after the first one already committed.
                execute(connection, "COMMIT");
                return result;
            } catch (SQLException | IOException | RuntimeException failure) {
                try {
                    execute(connection, "ROLLBACK");
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        } catch (SQLException failure) {
            throw storageFailure(failure);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private static int number(Connection connection, String sql) throws SQLException {
        try (var statement = connection.prepareStatement(sql); var rows = statement.executeQuery()) {
            if (!rows.next()) {
                throw new SQLException("Missing account database result.");
            }
            return rows.getInt(1);
        }
    }

    private static void requireHash(String hash) {
        if (!PasswordHasher.supported(hash)) {
            throw new IllegalArgumentException("Unsupported password hash.");
        }
    }

    private static UUID readMarker(Path root) throws IOException {
        Path marker = root.resolve(MARKER);
        if (checkFile(marker).size() != 36) {
            throw recoveryRequired();
        }
        try (InputStream input = Files.newInputStream(marker, LinkOption.NOFOLLOW_LINKS)) {
            String value = new String(input.readNBytes(37), StandardCharsets.US_ASCII);
            UUID id = UUID.fromString(value);
            if (!id.toString().equals(value)) {
                throw recoveryRequired();
            }
            return id;
        } catch (IllegalArgumentException invalid) {
            throw recoveryRequired();
        }
    }

    private static Path checkedRoot(Path root) throws IOException {
        Path absolute = root.toAbsolutePath().normalize();
        for (Path current = absolute; current != null; current = current.getParent()) {
            var attributes = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
                throw recoveryRequired();
            }
        }
        return absolute;
    }

    private static FileAttribute<?>[] permissions(Path root, String mode) {
        return root.getFileSystem().supportedFileAttributeViews().contains("posix")
                ? new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode))}
                : new FileAttribute<?>[0];
    }

    private static BasicFileAttributes checkFile(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() > MAX_DATABASE_BYTES) {
            throw recoveryRequired();
        }
        return attributes;
    }

    private static boolean exists(Path path) throws IOException {
        try {
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return true;
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    private static IOException storageFailure(SQLException failure) {
        return new IOException("Account database operation failed. Check storage, permissions and recovery state.", failure);
    }

    private static IOException recoveryRequired() {
        return new IOException("Account storage is inconsistent. Restore a verified backup before proceeding.");
    }
}
