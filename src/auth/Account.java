package auth;

import java.util.UUID;

public record Account(UUID id, String username, Role role, boolean enabled, long revision) {
    public enum Role { ADMINISTRATOR, READER }
}
