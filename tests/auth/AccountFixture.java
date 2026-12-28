package auth;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

/** Bootstraps only the disposable installation created by the HTTPS integration suite. */
public final class AccountFixture {
    private AccountFixture() {}

    public static void initialize(Path fixture, char[] password) throws IOException {
        try { AccountBootstrap.initialize(fixture, "fixture-admin", password, password); }
        finally { Arrays.fill(password, '\0'); }
    }
}
