# ADR 0004 — Local SQLite account storage

**Status** Approved by the student for Phase 9E.1.

Use one SQLite database per installation. Resolve `.iit-auth/accounts.sqlite` and the independent `.iit-auth-initialized` marker relative to the directory from which the managed server and bootstrap CLI are launched. This keeps identities out of the document trees and the organization manifest. The marker and database share an installation UUID, so a database copied from another installation is rejected.

Xerial `org.xerial:sqlite-jdbc:3.55.0.0` uses an Apache-2.0-licensed driver and bundles native SQLite libraries. The default Maven JAR supplies the JDBC service and the Windows x64 library verified in this checkout. Preserve bundled license notices when distributing dependencies. [Maven artifact](https://central.sonatype.com/artifact/org.xerial/sqlite-jdbc) · [Xerial releases](https://github.com/xerial/sqlite-jdbc/releases)

Use prepared statements, a bounded rollback-journal database, foreign keys enabled per connection, full synchronization, a two-second SQLite busy timeout and immediate write transactions. Use a versioned schema and account revisions to reject stale writes and sessions. An installation marker, transactionally stamped schema, database integrity checks and administrator invariants gate startup.

An operator bootstraps explicitly in an interactive local terminal. On a storage fault, stop the installation and restore the matching marker and database together. Keep this installation directory under an owner-controlled ACL. [Operations and recovery](../PHASE_9E_AUTH_FOUNDATION.md)

Phase 9E.4 requires the initialized store before binding authenticated HTTPS. Account changes still use the existing transaction and last-administrator rules. [HTTPS session authorization](0007-https-session-authorization.md)
