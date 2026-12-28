# ADR 0005 — Argon2id password storage

**Status** Approved by the student for Phase 9E.2.

Use Argon2id version 1.3 through Bouncy Castle `org.bouncycastle:bcprov-jdk18on:1.87`. Its lightweight API is pure Java and was exercised on Temurin JDK 25. The MIT-licensed JAR supplies its license notice. Maven resolved the provider as a direct dependency with no additional application runtime dependencies. [Bouncy Castle distribution](https://www.bouncycastle.org/download/bouncy-castle-java/) · [Bouncy Castle license](https://www.bouncycastle.org/about/license/)

Use 19,456 KiB of memory, two iterations and one lane. This meets the current OWASP baseline and bounds simultaneous Argon2 work to four calls per JVM. Use a fresh 16-byte random salt and 32-byte derived output with canonical PHC encoding and constant-time digest comparison. Validate the PHC profile before deriving a hash, and bound password input to 12–256 UTF-16 code units with well-formed Unicode. [OWASP Password Storage Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html)

A change to the supported hash profiles needs its own compatibility and migration review. The implementation record captures timing on the current machine. [Phase 9E.2 record](../PHASE_9E_AUTH_FOUNDATION.md)
