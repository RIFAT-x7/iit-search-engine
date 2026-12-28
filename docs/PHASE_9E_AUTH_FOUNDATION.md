# Phase 9E — Authentication foundation and verified HTTPS transport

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

## Phase 9E.1 and 9E.2 verification

`auth.AuthenticationFoundationTests` uses disposable database directories and an injected clock. It covers bootstrap refusal, rollbacks, persistence, account permissions, expiry and revocation, throttling and concurrent writers. It also invokes the real managed startup entry point against a missing initialized database. The full offline regression includes this suite.

The focused suite passed 132 checks. On the Windows x64 AMD Ryzen 7 5700G with Temurin 25.0.5.1, the focused benchmark used five warmup pairs and 15 measured calls per operation. Hashing measured 21.87 ms median and 23.33 ms at p95. Verification measured 21.28 ms median and 24.00 ms at p95. These are single-threaded local timings.

The final offline regression exited 0 in 85.55 seconds. It reported 1,379 passes, including all 1,247 legacy checks and all 132 foundation checks. The legacy count includes 31 LAN HTTP checks. There were zero failures and three Windows symlink privilege skips. Managed test processes exited, port 8080 was free and the test fixture directory was empty. This is automated evidence. Interactive bootstrap and physical-device LAN acceptance were outside this run.

Maven packaging produced the application JAR and inspection confirmed that it contains the foundation classes. The separate packaging invocation skipped Surefire because the project's assertion suites ran through the full regression script.

## Phase 9E.3 transport and provisioning

`HttpsTransport` owns the HTTPS configuration and exact readiness handler. `TlsIdentity` loads the operator's PKCS12 file and checks integrity, dates, the associated signing key, issuer signatures, leaf usage and SAN. `SearchServer` owns binding, rollback and shutdown for all listeners. HTTPS uses separate workers and enables TLS 1.3 and TLS 1.2 with JVM-enabled AES-GCM or ChaCha20-Poly1305 suites. TLS 1.2 uses ECDHE. Clients must validate the server's certificate and identity. The listener uses server authentication. [HTTPS architecture decision](adr/0006-isolated-https-readiness.md)

1. Have an authorized CA issue a server leaf for the exact name clients use. Use an IP SAN for the selected private IPv4 address or a DNS SAN for the advertised DNS name. Include `serverAuth` extended key usage and `digitalSignature` key usage. Use RSA of at least 2048 bits or a supported EC key of at least 256 bits, such as P-256. Arrange for the advertised DNS name to resolve to the selected address on authorized clients. Wildcard SAN matching and Common Name fallback are excluded.
2. Put the certificate, its matching private key, and the issuer chain in one password-protected PKCS12 file with MAC integrity. Keep the chain in leaf-to-issuer order and include the chain needed by clients. With authorized PEM material and OpenSSL, the following prompts for the export password. Use an operator-controlled directory outside the repository and collection directories. [OpenSSL PKCS12 documentation](https://docs.openssl.org/3.6/man1/openssl-pkcs12/)

   ```powershell
   openssl pkcs12 -export -in 'C:\IIT-private\server.crt' -inkey 'C:\IIT-private\server.key' -certfile 'C:\IIT-private\issuer-chain.pem' -out 'C:\IIT-private\server.p12'
   ```

3. Keep the credential directory and files accessible only to the service operator and authorized administrators. On Windows use an installation-owned directory with restricted ACLs. On POSIX systems the keystore and optional password file must be owner-only. Share only public CA certificates with clients. Use their approved trust configuration and verify the issuer before trusting a private CA. For a disposable lab a self-signed leaf can be explicitly trusted by a test client. A CA-issued identity is the intended multi-device setup. [JSSE trust and endpoint identity](https://docs.oracle.com/en/java/javase/25/security/java-secure-socket-extension-jsse-reference-guide.html)
4. Start the normal server from the installation root with the settings below. Use the actual IPv4 address on an active, on-link RFC 1918 interface. The HTTPS port may be 443 or 1024–65535 except 8080 and must differ from the plain LAN listener port on the same address. All four settings are required to enable HTTPS. The keystore password defaults to a no-echo prompt in a real local terminal.

   ```powershell
   $env:IIT_HTTPS_BIND = '192.168.0.107'
   $env:IIT_HTTPS_PORT = '8443'
   $env:IIT_HTTPS_HOST = '192.168.0.107'
   $env:IIT_HTTPS_KEYSTORE = 'C:\IIT-private\server.p12'
   $runtime = (Get-Content -Raw .\target\runtime-classpath.txt).Trim()
   java --enable-native-access=ALL-UNNAMED -cp "target\classes;$runtime" SearchServer
   ```

   Use the existing managed launch option and bearer-token setup if running a managed collection. For unattended startup set `IIT_HTTPS_PASSWORD_FILE` to the absolute path of an owner-restricted UTF-8 file containing a single password, with an optional terminal newline. Store it outside source control and pass only its path. Remove all `IIT_HTTPS_*` settings from the process environment to disable HTTPS. Partial or unsupported settings stop startup.
5. Using the normal trust store or an independently verified private CA, request `https://192.168.0.107:8443/ready`. Expect HTTP 200 with `OK`. The server checks the on-link source and the advertised Host and Origin. Query variants and other paths return an empty error response. For renewal, stage a fresh keystore in the restricted directory, update the configured path if needed, and restart. Repeat the verified request with the new material.

The startup certificate checks assess the configured files. Client trust and revocation policy remain the responsibility of each verifying client. The server does not watch for certificate replacement. Existing HTTP requests stay on their original listeners. HTTPS carries readiness only, and the opt-in plain HTTP reader still carries its existing collection routes. Keep that reader disabled for demonstrations that require an HTTPS-only collection boundary.

## Phase 9E.3 verification and handoff

The pre-implementation review covered the six account and authentication classes and ADRs 0004–0005. The focused authentication baseline passed 132 checks. No critical issue blocked the readiness-only transport. The Java account interfaces remain dormant at the network boundary. Before connecting them to HTTP, review source-aware throttling, error mapping and session authorization at every endpoint.

Set `IIT_LAN_TEST_ADDRESS` to the selected private IPv4 address before running `tests/RunFullRegression.ps1 -Offline` to include the HTTPS and plain LAN suites. The HTTPS suite generates and deletes disposable certificates, uses temporary ports for both LAN listeners, and starts the loopback server on 8080 against a separate synthetic installation. Client checks use their own trust configuration for the test CA and verify the SAN.

The focused HTTPS suite passed **89 checks**. The full offline regression exited **0** in **104.37 seconds** with **1,468 passes**, including the complete **1,379-check** foundation baseline and all **89** HTTPS checks. The baseline includes **31** plain LAN HTTP checks. There were zero failures and three Windows symlink privilege skips. The runner reported that the owned test processes exited. The fixture directory was empty and port 8080 was free afterward. These checks were automated on one Windows host with Temurin JDK 25.0.5.1.

The next stage is Phase 9E.4. Agree on the HTTPS-only session boundary before wiring routes. Define secure cookie transport, rotation and revocation, exact Origin and CSRF checks, and generic login failures with bounded throttling. Review authorization for every reader and administrator route before exposing any collection data. Physical, multi-device certificate trust and network acceptance remain pending in Phase 10B.
