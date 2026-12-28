import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Checks challenge isolation and quotas without opening network listeners. */
public final class LoginChallengeTests {
    private static int passed;

    public static void main(String[] args) throws Exception {
        var clock = new MutableClock();
        var challenges = new LoginChallenge(clock);
        InetAddress first = InetAddress.getByAddress(new byte[]{10, 0, 0, 2});
        InetAddress second = InetAddress.getByAddress(new byte[]{10, 0, 0, 3});
        var repeated = challenges.issue(first, null);
        for (int i = 1; i < LoginChallenge.MAX_PER_PEER; i++) {
            if (challenges.issue(first, null) == null) { throw new AssertionError("Premature peer limit"); }
        }
        check(challenges.issue(first, null) == null, "one peer cannot claim more than its quota");
        var independent = challenges.issue(second, null);
        check(independent != null, "another peer retains challenge capacity");
        check(!challenges.consume(second, repeated.cookie(), repeated.csrf()), "challenge is bound to the actual peer");
        check(!challenges.consume(first, repeated.cookie(), independent.csrf()), "challenge remains bound to its CSRF token");
        check(challenges.issue(second, repeated.cookie()) != null && challenges.issue(first, null) == null,
                "a different peer cannot free or replace the first peer's pending challenge");
        var replacement = challenges.issue(first, repeated.cookie());
        check(replacement != null && !challenges.consume(first, repeated.cookie(), repeated.csrf()),
                "replacing a same-peer challenge is possible at quota and revokes the old proof");
        check(challenges.consume(first, replacement.cookie(), replacement.csrf())
                        && !challenges.consume(first, replacement.cookie(), replacement.csrf()),
                "challenge remains single use");
        check(challenges.issue(first, null) != null, "consumption releases a peer slot");
        clock.now = clock.now.plusSeconds(LoginChallenge.SECONDS);
        check(!challenges.consume(second, independent.cookie(), independent.csrf()),
                "bound challenge expires at its deadline");
        check(challenges.issue(first, null) != null, "expired challenges release allocation capacity");
        System.out.println("Login challenges: total passed: " + passed + "; total failed: 0");
    }

    private static void check(boolean condition, String title) {
        if (!condition) { throw new AssertionError(title); }
        passed++;
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
