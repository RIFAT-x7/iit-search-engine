# Phase 9E.1 and 9E.2 — Authentication foundation

The student approved SQLite, Argon2id and the Java account and authentication foundation. Work branched from `3819830aecfc49c5635e90caee6d5122a77b7fbb` on `feature/phase-9d-document-organization`. Overall Phase 9E remains in progress. [Account ADR](adr/0004-local-account-store.md) · [Password ADR](adr/0005-argon2id-password-storage.md)

## Accounts and persistence

- `auth.AccountStore` owns the SQLite schema and transactions. Schema v1 assigns an application ID and creates strict `installation` and `accounts` tables. The installation row holds a UUID that matches the separate marker. Each account has a stable UUID, unique normalized username, constrained role and enabled state, positive revision and bounded PHC string. Usernames contain 3–32 ASCII letters, digits, dots, underscores or hyphens, start with a letter or digit, and are lowercased using `Locale.ROOT`.
- The transactional v1-to-v2 migration adds a partial index for enabled administrators and triggers guarding removal of the last one through an update or delete. Bootstrap sets up both versions in one transaction. Unsupported versions, missing schema elements and invalid account data stop an initialized store from opening.
- SQLite uses the DELETE rollback journal, `synchronous=FULL`, foreign-key enforcement and a two-second busy timeout. Data access uses prepared statements. Write transactions acquire their lock before checking actor and target revisions. The store caps accounts at 4,096 and rejects database files over 16 MiB. SQL rollback, uniqueness and revision checks protect competing updates.
- `auth.AccountManagementService` requires an enabled administrator session to provision readers, enable or disable accounts, reset passwords and explicitly change roles. Authority is rechecked within every write transaction. Changes increment the affected account revision. `auth.AuthenticationService` supports self-service password changes after verifying the current password.

## Passwords and sessions

- `auth.PasswordHasher` uses Bouncy Castle's pure Java Argon2id with version 1.3, 19,456 KiB, two iterations and one lane. It uses fresh 128-bit salts, 256-bit derived outputs, bounded canonical PHC records and constant-time digest comparison. Callers own and clear password character arrays. The bootstrap CLI clears both input arrays. Up to four Argon2 calls can run concurrently in a JVM.
- Login failures share an empty result and the message constant `Authentication failed.` For valid-size password guesses, unknown and disabled accounts use a dummy Argon2 verification at the same work factor. Configurable fixed throttle windows default to one minute, with five attempts per normalized username and 120 across the service per window. Budgets include successful attempts. Deploy one service instance per installation JVM when integrating HTTP. Source-aware controls and distributed throttling are future integration work.
- `auth.SessionService` issues 256-bit random opaque tokens via `SecureRandom`. It keeps SHA-256 token verifiers and account metadata in a bounded in-memory table. Defaults are 30 minutes idle, eight hours absolute, five sessions per account and 1,024 sessions per service. The clock and policy are injectable. At capacity the service refuses new sessions until capacity is freed.
- Token rotation replaces the previous token and preserves the original absolute deadline. Logout revokes a token or all tokens for its account. Every validation checks enabled state and the current SQLite revision. Disablement, resets and role changes therefore invalidate older sessions across store instances. Process restart clears every session.

## Bootstrap

Use PowerShell in a real local terminal with Temurin JDK 25, from the installation root where you launch `SearchServer`. Build the project and runtime classpath first, for example with the existing full regression runner. Stop managed servers while initializing or restoring the installation. Use a directory and Windows ACL controlled by the installation operator. On POSIX file systems bootstrap requests owner-only permissions for the storage directory, marker and database.

```powershell
$runtime = (Get-Content -Raw .\target\runtime-classpath.txt).Trim()
java --enable-native-access=ALL-UNNAMED -cp "target\classes;$runtime" auth.AccountBootstrap
```

Enter the administrator username, password and confirmation when prompted. The terminal suppresses password echo. The command accepts no arguments and requires a terminal. It creates `.iit-auth-initialized` and `.iit-auth/accounts.sqlite` only once. Both paths are ignored by Git. A partial bootstrap preserves its marker or directory and blocks retries until an operator intervenes.

Managed startup permits installations with no account storage yet. If either account artifact is present, startup opens and validates the store before binding listeners. On JDK 25 use `--enable-native-access=ALL-UNNAMED` for managed launches that open initialized storage. Account login, HTTP sessions and account management endpoints are pending. The loopback Manager still requires its existing bearer token, and its Host and Origin checks and LAN listener isolation still apply. The LAN reader still uses plain HTTP. Per-document visibility and all HTTP role enforcement remain pending.

## Backup and recovery

1. Stop all processes using the account database. After a clean shutdown, copy the marker and whole `.iit-auth` directory as one restricted backup. Record which installation and application version produced it. Treat it as credential material and keep separate backups of managed document collections and private manifests.
2. Check the backup and exercise its restoration in a disposable installation. Restore both artifacts in their original relative locations and start managed mode from that installation root. The integrity checks, matching UUID and enabled administrator are checked before any managed listener binds.
3. If storage is missing, corrupt or inconsistent in service, stop all account writers and preserve the current artifacts and any SQLite journal for diagnosis. Restore a verified matching backup while offline. SQLite can recover an intact hot rollback journal alongside its original database. Do not remove a journal as a recovery shortcut. A recovery rolls account changes back to the backup point and requires a process restart, which clears in-memory sessions.
4. If no verified backup exists, the owner must decide how to recover or replace the installation. There is no automatic recovery administrator. Loss of both the external marker and entire account directory while stopped leaves the installation indistinguishable from one that was never initialized. The marker and SQLite checks address accidental loss and corruption. The host ACL protects against deliberate local changes.

## Dependency packaging and limitations

Maven resolved `org.xerial:sqlite-jdbc:3.55.0.0` (Apache-2.0) and `org.bouncycastle:bcprov-jdk18on:1.87` (MIT) as direct dependencies with no added transitive runtime dependencies. The inspected JARs include the Windows x64 SQLite native library and the pure Java Argon2 class respectively, together with license notices. The launcher uses the existing application-plus-dependencies classpath. SQLite storage is protected by filesystem permissions and backup controls. SQLite native extraction and execution were exercised on Windows x64. [Xerial release](https://github.com/xerial/sqlite-jdbc/releases) · [Bouncy Castle license](https://www.bouncycastle.org/about/license/)

## Verification and next stage

`auth.AuthenticationFoundationTests` uses disposable database directories and an injected clock. It covers bootstrap refusal, rollbacks, persistence, account permissions, expiry and revocation, throttling and concurrent writers. It also invokes the real managed startup entry point against a missing initialized database. The full offline regression includes this suite.

The focused suite passed 132 checks. On the Windows x64 AMD Ryzen 7 5700G with Temurin 25.0.5.1, the focused benchmark used five warmup pairs and 15 measured calls per operation. Hashing measured 21.87 ms median and 23.33 ms at p95. Verification measured 21.28 ms median and 24.00 ms at p95. These are single-threaded local timings.

The final offline regression exited 0 in 85.55 seconds. It reported 1,379 passes, including all 1,247 legacy checks and all 132 foundation checks. The legacy count includes 31 LAN HTTP checks. There were zero failures and three Windows symlink privilege skips. Managed test processes exited, port 8080 was free and the test fixture directory was empty. This is automated evidence. Interactive bootstrap and physical-device LAN acceptance were outside this run.

Maven packaging produced the application JAR and inspection confirmed that it contains the foundation classes. The separate packaging invocation skipped Surefire because the project's assertion suites ran through the full regression script.

Phase 9E.3 should establish verified HTTPS listener and certificate handling. Keep application authentication off plain HTTP, and review secure HTTP session transport and endpoint authorization before enabling browser sign-in or changing document visibility.
