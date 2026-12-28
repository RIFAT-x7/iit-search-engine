package auth;

import java.io.Console;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.Arrays;

public final class AccountBootstrap {
    private AccountBootstrap() {}

    public static void main(String[] args) {
        Console console = System.console();
        if (args.length != 0 || console == null || !console.isTerminal()) {
            System.err.println("Run auth.AccountBootstrap without arguments in an interactive local terminal.");
            System.exit(1);
            return;
        }
        try {
            Path root = AccountStore.requireUninitialized(Path.of("."));
            String username = Usernames.normalize(console.readLine("Administrator username: "));
            char[] password = console.readPassword("Administrator password: ");
            char[] confirmation = null;
            try {
                confirmation = console.readPassword("Confirm administrator password: ");
                initialize(root, username, password, confirmation);
                console.printf("Administrator account initialized.%n");
            } finally {
                if (password != null) {
                    Arrays.fill(password, '\0');
                }
                if (confirmation != null) {
                    Arrays.fill(confirmation, '\0');
                }
            }
        } catch (FileAlreadyExistsException exists) {
            System.err.println("Account storage is already initialized or requires recovery.");
            System.exit(1);
        } catch (IllegalArgumentException invalid) {
            System.err.println(invalid.getMessage());
            System.exit(1);
        } catch (IOException | RuntimeException failure) {
            System.err.println("Account bootstrap failed. Check local storage and follow the recovery procedure.");
            System.exit(1);
        }
    }

    static void initialize(Path root, String username, char[] password, char[] confirmation) throws IOException {
        AccountStore.requireUninitialized(root);
        if (password == null || confirmation == null || !Arrays.equals(password, confirmation)) {
            throw new IllegalArgumentException("Password confirmation did not match.");
        }
        AccountStore.bootstrap(root, username, new PasswordHasher().hash(password));
    }
}
