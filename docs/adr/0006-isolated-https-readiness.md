# ADR 0006 — Isolated HTTPS readiness listener

**Status** Implemented for Phase 9E.3. Physical acceptance is scheduled for Phase 10B.

Use JDK 25 `HttpsServer` and JSSE with one externally provisioned PKCS12 identity. The operator selects the private IPv4 interface, advertised DNS name or IP literal, and port. Startup checks the keystore MAC, private key, certificate chain dates and issuer signatures, leaf server authentication usage, and exact SAN. A failed configuration blocks startup. Clients validate the certificate chain and hostname through their usual trust settings. [JDK HTTPS configuration](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.httpserver/com/sun/net/httpserver/HttpsConfigurator.html) · [RFC 9525 service identity](https://www.rfc-editor.org/rfc/rfc9525)

Set `SSLParameters` to TLS 1.3 and TLS 1.2 and select AEAD suites from the JVM defaults. TLS 1.2 uses ephemeral ECDH with RSA or ECDSA authentication. Use the existing server lifecycle with a dedicated four-worker bounded queue. Handlers become available after all requested listeners start. [OWASP transport guidance](https://cheatsheetseries.owasp.org/cheatsheets/Transport_Layer_Security_Cheat_Sheet.html)

Register only `GET /ready` on the HTTPS listener. The handler has no reference to a search engine, collection, or account service. The existing loopback Manager and opt-in HTTP LAN reader retain their existing access checks. A subsequent stage must integrate application authentication and authorization on HTTPS.
