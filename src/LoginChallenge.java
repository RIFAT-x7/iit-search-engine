import auth.SessionService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** One-time, short-lived challenges bound to an HttpOnly pre-login cookie. */
final class LoginChallenge {
    static final long SECONDS = 120;
    private static final int MAX_PENDING = 512;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    record Issued(String cookie, String csrf) {
        @Override public String toString() { return "LoginChallenge.Issued"; }
    }
    private record Pending(String csrf, Instant expiry) {}
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Pending> pending = new HashMap<>();
    private Instant observed = Instant.MIN;

    LoginChallenge(Clock clock) { this.clock = clock; }

    synchronized Issued issue(String replacedCookie) {
        Instant now = now();
        pending.values().removeIf(item -> !now.isBefore(item.expiry()));
        if (replacedCookie != null) { pending.remove(digest(replacedCookie)); }
        if (pending.size() >= MAX_PENDING) { return null; }
        String cookie = token();
        String csrf = token();
        pending.put(digest(cookie), new Pending(csrf, now.plusSeconds(SECONDS)));
        return new Issued(cookie, csrf);
    }

    synchronized boolean consume(String cookie, String csrf) {
        if (cookie == null) { return false; }
        String key = digest(cookie);
        Pending entry = pending.get(key);
        if (entry == null || !now().isBefore(entry.expiry()) || !SessionService.matchesCsrf(entry.csrf(), csrf)) {
            return false;
        }
        pending.remove(key);
        return true;
    }

    private Instant now() {
        Instant current = clock.instant();
        if (current.isAfter(observed)) { observed = current; }
        return observed;
    }

    private String token() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }

    private static String digest(String token) {
        try {
            return ENCODER.encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable.", impossible);
        }
    }
}
