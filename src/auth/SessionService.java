package auth;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class SessionService {
    public record Policy(Duration idle, Duration absolute, int perAccount, int total) {
        public static final Policy DEFAULT = new Policy(Duration.ofMinutes(30), Duration.ofHours(8), 5, 1024);

        public Policy {
            Objects.requireNonNull(idle);
            Objects.requireNonNull(absolute);
            if (idle.isZero() || idle.isNegative() || absolute.compareTo(idle) < 0
                    || absolute.compareTo(Duration.ofDays(7)) > 0 || perAccount < 1
                    || perAccount > total || total > 65_536) {
                throw new IllegalArgumentException("Invalid session policy.");
            }
        }
    }

    private record Session(UUID accountId, long revision, Instant created, Instant lastUsed, String csrf) {}
    private record NewToken(String value, String verifier) {}
    public record SessionView(Account account, String csrf, boolean csrfAccepted) {
        @Override public String toString() { return "SessionView[account=" + account + "]"; }
    }

    private static final int TOKEN_BYTES = 32;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private final AccountStore store;
    private final Clock clock;
    private final Policy policy;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new HashMap<>();
    private Instant lastObserved = Instant.MIN;

    public SessionService(AccountStore store, Clock clock, Policy policy) {
        this.store = Objects.requireNonNull(store);
        this.clock = Objects.requireNonNull(clock);
        this.policy = Objects.requireNonNull(policy);
    }

    AccountStore store() {
        return store;
    }

    synchronized Optional<String> issue(Account authenticated) throws IOException {
        return issue(authenticated, null);
    }

    synchronized Optional<String> issue(Account authenticated, String replacedToken) throws IOException {
        Instant now = now();
        sweep(now);
        Account current = store.findById(authenticated.id());
        if (current == null || !current.enabled() || current.revision() != authenticated.revision()) {
            return Optional.empty();
        }
        sessions.values().removeIf(session -> session.accountId().equals(current.id())
                && session.revision() != current.revision());
        String replaced = verifier(replacedToken);
        Session previous = sessions.get(replaced);
        long occupied = sessions.values().stream().filter(session -> session.accountId().equals(current.id())).count();
        if (previous != null && previous.accountId().equals(current.id())) { occupied--; }
        if (sessions.size() - (previous == null ? 0 : 1) >= policy.total() || occupied >= policy.perAccount()) {
            return Optional.empty();
        }
        NewToken token = newToken();
        sessions.remove(replaced);
        sessions.put(token.verifier(), new Session(current.id(), current.revision(), now, now, csrfToken()));
        return Optional.of(token.value());
    }

    public Optional<Account> validate(String token) throws IOException {
        return inspect(token, null, false).map(SessionView::account);
    }

    public synchronized Optional<SessionView> inspect(String token, String csrf, boolean csrfRequired) throws IOException {
        String verifier = verifier(token);
        Instant now = now();
        Account account = verify(verifier, now);
        if (account == null) { return Optional.empty(); }
        Session session = sessions.get(verifier);
        boolean csrfAccepted = !csrfRequired || matchesCsrf(session.csrf(), csrf);
        if (csrfAccepted) {
            sessions.put(verifier, new Session(session.accountId(), session.revision(), session.created(), now, session.csrf()));
        }
        return Optional.of(new SessionView(account, session.csrf(), csrfAccepted));
    }

    public long absoluteSeconds() { return policy.absolute().toSeconds(); }

    public static boolean matchesCsrf(String expected, String supplied) {
        return supplied != null && supplied.matches("[A-Za-z0-9_-]{43}")
                && MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        supplied.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    private String csrfToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }

    public synchronized Optional<String> rotate(String token) throws IOException {
        String verifier = verifier(token);
        Instant now = now();
        if (verify(verifier, now) == null) {
            return Optional.empty();
        }
        NewToken next = newToken();
        Session previous = sessions.remove(verifier);
        sessions.put(next.verifier(), new Session(previous.accountId(), previous.revision(), previous.created(), now, csrfToken()));
        return Optional.of(next.value());
    }

    public synchronized void logout(String token) {
        sessions.remove(verifier(token));
    }

    public synchronized boolean logoutAll(String token) throws IOException {
        Account account = verify(verifier(token), now());
        if (account == null) {
            return false;
        }
        revokeThrough(account.id(), account.revision());
        return true;
    }

    synchronized void revokeThrough(UUID id, long revision) {
        sessions.values().removeIf(session -> session.accountId().equals(id) && session.revision() <= revision);
    }

    private Account verify(String verifier, Instant now) throws IOException {
        Session session = sessions.get(verifier);
        if (session == null) {
            return null;
        }
        if (!expired(session, now)) {
            Account account = store.findById(session.accountId());
            if (account != null && account.enabled() && account.revision() == session.revision()) {
                return account;
            }
        }
        sessions.remove(verifier);
        return null;
    }

    private Instant now() {
        Instant current = clock.instant();
        if (current.isAfter(lastObserved)) {
            lastObserved = current;
        }
        return lastObserved;
    }

    private void sweep(Instant now) {
        sessions.values().removeIf(session -> expired(session, now));
    }

    private boolean expired(Session session, Instant now) {
        return Duration.between(session.lastUsed(), now).compareTo(policy.idle()) >= 0
                || Duration.between(session.created(), now).compareTo(policy.absolute()) >= 0;
    }

    private NewToken newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        try {
            String verifier;
            do {
                random.nextBytes(bytes);
                verifier = digest(bytes);
            } while (sessions.containsKey(verifier));
            return new NewToken(ENCODER.encodeToString(bytes), verifier);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static String verifier(String token) {
        if (token == null || token.length() != 43) {
            return null;
        }
        byte[] bytes;
        try {
            bytes = DECODER.decode(token);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        try {
            return bytes.length == TOKEN_BYTES && ENCODER.encodeToString(bytes).equals(token) ? digest(bytes) : null;
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static String digest(byte[] token) {
        try {
            return ENCODER.encodeToString(MessageDigest.getInstance("SHA-256").digest(token));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable.", impossible);
        }
    }
}
