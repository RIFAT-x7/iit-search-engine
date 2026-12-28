# ADR 0007 — HTTPS session authorization

**Status** Implemented through Phase 9E.6. Physical acceptance remains pending.

Select the protected deployment with `IIT_HTTPS_AUTH=enabled` and a complete verified TLS configuration. Require an initialized account store and a supported managed launch mode. The process opens only the authenticated HTTPS listener. It refuses the legacy LAN mode and leaves loopback HTTP closed. Omitting the flag preserves the separate readiness-only and legacy deployment options. [HTTPS transport decision](0006-isolated-https-readiness.md)

Use one exact path and method registry. Assign access before dispatching and obtain a principal from the session verifier and current SQLite account revision. Phase 9E.4 makes collection routes administrator-only. Phase 9E.5 authorizes reader collection routes against a separate reader view after explicit migration. Inventory and all administrative mutations remain administrator-only. [Document visibility](0008-document-visibility-and-retrieval.md)

Use a host-only `__Host-IITSESSION` cookie with `Secure`, `HttpOnly`, `Path=/`, and `SameSite=Strict`. Successful credential verification issues a fresh token and revokes the previous browser token. Only its verifier is retained. In-memory sessions expire at the idle or absolute deadline, and changes to the account revision revoke earlier sessions.

Require the exact configured Origin and a session-bound synchronizer token for unsafe authenticated requests. Use a separate short-lived, single-use, cookie-bound challenge to authorize a login attempt. Reject cross-origin Fetch Metadata when present. GET and HEAD do not change accounts or collections. The browser keeps CSRF data in memory and leaves session cookies to the browser. [OWASP CSRF guidance](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html) · [Cookie attributes](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Set-Cookie)

Bound outstanding challenges to 16 per direct TLS peer and 512 globally, with a 120-second lifetime. Bind challenge consumption and replacement to the direct peer and ignore forwarded addresses. Keep credential verification throttling independent. Conceal protected page content when leaving the page and reload on a cached history restore so the server reapplies authorization before displaying refreshed data. [Phase 9E.6 evidence](../PHASE_9E_SECURITY_ACCEPTANCE.md)
