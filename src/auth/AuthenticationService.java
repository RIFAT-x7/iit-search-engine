package auth;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

public final class AuthenticationService {
    public static final String FAILURE_MESSAGE = "Authentication failed.";

    public record AttemptPolicy(Duration window, int perUsername, int total) {
        public static final AttemptPolicy DEFAULT = new AttemptPolicy(Duration.ofMinutes(1), 5, 120);

        public AttemptPolicy {
            Objects.requireNonNull(window);
            if (window.isNegative() || window.isZero() || window.compareTo(Duration.ofHours(1)) > 0
                    || perUsername < 1 || perUsername > total || total > 10_000) {
                throw new IllegalArgumentException("Invalid login-attempt policy.");
            }
        }
    }

    private final SessionService sessions;
    private final PasswordHasher passwords;
    private final LoginThrottle throttle;
    private final String dummyHash;

    public AuthenticationService(SessionService sessions, PasswordHasher passwords, Clock clock, AttemptPolicy policy) {
        this.sessions = Objects.requireNonNull(sessions);
        this.passwords = Objects.requireNonNull(passwords);
        this.throttle = new LoginThrottle(clock, policy);
        char[] dummy = new char[12];
        try {
            this.dummyHash = passwords.hash(dummy);
        } finally {
            Arrays.fill(dummy, '\0');
        }
    }

    /** The caller owns the password buffer and should clear it when finished. */
    public Optional<String> login(String username, char[] password) throws IOException {
        return loginReplacing(username, password, null);
    }

    public Optional<String> loginReplacing(String username, char[] password, String previousSession) throws IOException {
        String normalized;
        try {
            normalized = Usernames.normalize(username);
        } catch (IllegalArgumentException malformed) {
            normalized = "";
        }
        if (!throttle.allow(normalized)) {
            return Optional.empty();
        }
        AccountStore.Credentials stored = sessions.store().findByName(normalized);
        try {
            if (!PasswordHasher.valid(password)) {
                return Optional.empty();
            }
            String hash = stored != null && stored.account().enabled() ? stored.hash() : dummyHash;
            boolean verified = passwords.verify(password, hash);
            return verified && stored != null && stored.account().enabled()
                    ? sessions.issue(stored.account(), previousSession) : Optional.empty();
        } catch (PasswordHasher.BusyException busy) {
            return Optional.empty();
        }
    }

    public boolean changePassword(String token, char[] currentPassword, char[] newPassword) throws IOException {
        Account account = sessions.validate(token).orElse(null);
        if (account == null || !throttle.allow(account.username())) {
            return false;
        }
        AccountStore.Credentials stored = sessions.store().findByName(account.username());
        if (stored == null || stored.account().revision() != account.revision()
                || !stored.account().id().equals(account.id())) {
            return false;
        }
        try {
            if (!passwords.verify(currentPassword, stored.hash())) {
                return false;
            }
            sessions.store().update(account, account, null, null, passwords.hash(newPassword), false);
        } catch (PasswordHasher.BusyException busy) {
            return false;
        }
        sessions.revokeThrough(account.id(), account.revision());
        return true;
    }
}
