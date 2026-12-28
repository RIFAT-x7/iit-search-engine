package auth;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class AccountManagementService {
    private final SessionService sessions;
    private final PasswordHasher passwords;

    public AccountManagementService(SessionService sessions, PasswordHasher passwords) {
        this.sessions = Objects.requireNonNull(sessions);
        this.passwords = Objects.requireNonNull(passwords);
    }

    public Optional<Account> find(String adminToken, UUID id) throws IOException {
        requireAdministrator(adminToken);
        return Optional.ofNullable(sessions.store().findById(Objects.requireNonNull(id)));
    }

    public Optional<Account> findByUsername(String adminToken, String username) throws IOException {
        requireAdministrator(adminToken);
        var found = sessions.store().findByName(Usernames.normalize(username));
        return found == null ? Optional.empty() : Optional.of(found.account());
    }

    public Account createReader(String adminToken, String username, char[] password) throws IOException {
        Account actor = requireAdministrator(adminToken);
        String normalized = Usernames.normalize(username);
        return sessions.store().createReader(actor, normalized, passwords.hash(password));
    }

    public Account setEnabled(String adminToken, Account expected, boolean enabled) throws IOException {
        Account actor = requireAdministrator(adminToken);
        Account updated = sessions.store().update(actor, expected, null, enabled, null, true);
        sessions.revokeThrough(expected.id(), expected.revision());
        return updated;
    }

    public Account resetPassword(String adminToken, Account expected, char[] password) throws IOException {
        Account actor = requireAdministrator(adminToken);
        Account updated = sessions.store().update(actor, expected, null, null, passwords.hash(password), true);
        sessions.revokeThrough(expected.id(), expected.revision());
        return updated;
    }

    public Account changeRole(String adminToken, Account expected, Account.Role role) throws IOException {
        Account actor = requireAdministrator(adminToken);
        Account updated = sessions.store().update(actor, expected, Objects.requireNonNull(role), null, null, true);
        sessions.revokeThrough(expected.id(), expected.revision());
        return updated;
    }

    private Account requireAdministrator(String token) throws IOException {
        return sessions.validate(token).filter(account -> account.role() == Account.Role.ADMINISTRATOR)
                .orElseThrow(() -> new IllegalStateException("Administrator authorization is required."));
    }
}
