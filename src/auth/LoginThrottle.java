package auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

final class LoginThrottle {
    private final Clock clock;
    private final AuthenticationService.AttemptPolicy policy;
    private final Map<String, Integer> usernameAttempts = new HashMap<>();
    private Instant start;
    private int attempts;

    LoginThrottle(Clock clock, AuthenticationService.AttemptPolicy policy) {
        this.clock = Objects.requireNonNull(clock);
        this.policy = Objects.requireNonNull(policy);
    }

    synchronized boolean allow(String username) {
        Instant now = clock.instant();
        if (start == null || Duration.between(start, now).compareTo(policy.window()) >= 0) {
            start = now;
            usernameAttempts.clear();
            attempts = 0;
        }
        int used = usernameAttempts.getOrDefault(username, 0);
        if (attempts >= policy.total() || used >= policy.perUsername()) {
            return false;
        }
        usernameAttempts.put(username, used + 1);
        attempts++;
        return true;
    }
}
