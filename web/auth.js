"use strict";

window.IitAuth = (() => {
    let csrf = null;
    let pendingSession = null;

    function network(path, options = {}) {
        return fetch(path, { ...options, credentials: "same-origin", cache: "no-store", redirect: "error" });
    }

    async function discover() {
        const response = await network("/session");
        if (response.status === 401) {
            csrf = null;
            return null;
        }
        if (!response.ok) { throw new Error("Session unavailable."); }
        const identity = await response.json();
        if (typeof identity.username !== "string" || !["ADMINISTRATOR", "READER"].includes(identity.role)
                || !/^[A-Za-z0-9_-]{43}$/.test(identity.csrf)) { throw new Error("Invalid session response."); }
        csrf = identity.csrf;
        return identity;
    }

    async function request(path, options = {}) {
        if (!path.startsWith("/") || path.startsWith("//") || path.includes("\\")) {
            throw new Error("Invalid application route.");
        }
        const headers = new Headers(options.headers);
        headers.delete("Authorization");
        if (!["GET", "HEAD"].includes((options.method || "GET").toUpperCase())) {
            if (!csrf) {
                pendingSession ||= discover().finally(() => { pendingSession = null; });
                if (!await pendingSession) {
                    window.location.replace("/");
                    throw new Error("Sign in again.");
                }
            }
            headers.set("X-IIT-CSRF", csrf);
        }
        const response = await network(path, { ...options, headers });
        if (response.status === 401 || response.status === 403) {
            csrf = null;
            window.location.replace("/");
        }
        return response;
    }

    function conceal() {
        document.body.hidden = true;
    }

    // History can restore a document without contacting the server, even when network responses use no-store.
    window.addEventListener("pagehide", conceal);
    window.addEventListener("pageshow", event => {
        if (event.persisted) {
            conceal();
            csrf = null;
            window.location.reload();
        }
    });

    const form = document.getElementById("signin-form");
    if (!form) { return Object.freeze({ request }); }
    const username = document.getElementById("account-username");
    const password = document.getElementById("account-password");
    const status = document.getElementById("auth-status");
    const session = document.getElementById("account-session");
    const navigation = document.getElementById("administrator-navigation");
    const readerNavigation = document.getElementById("reader-navigation");
    const management = document.getElementById("account-management");
    const identityText = document.getElementById("session-identity");
    const signout = document.getElementById("signout");
    let busy = false;

    function render(identity, message = "") {
        globalThis.IitUi?.navigation(identity);
        form.hidden = Boolean(identity);
        session.hidden = !identity;
        navigation.hidden = identity?.role !== "ADMINISTRATOR";
        if (readerNavigation) { readerNavigation.hidden = identity?.role !== "READER" || identity.collectionAvailable !== true; }
        if (management) {
            management.hidden = identity?.role !== "ADMINISTRATOR";
            if (management.hidden) {
                document.getElementById("account-management-status").textContent = "";
                document.getElementById("managed-username").value = "";
                document.getElementById("managed-password").value = "";
            }
        }
        identityText.textContent = identity ? identity.username
            + (identity.role === "ADMINISTRATOR" ? " · Administrator" : " · Reader") : "";
        status.textContent = message;
    }

    async function refresh() {
        if (busy) { return; }
        busy = true;
        try {
            const identity = await discover();
            render(identity, !identity && !session.hidden ? "Session expired. Sign in again." : "");
        } catch {
            render(null, "Unable to check your session.");
        } finally {
            busy = false;
        }
    }

    form.addEventListener("submit", async event => {
        event.preventDefault();
        if (busy) { return; }
        busy = true;
        const body = new URLSearchParams({ username: username.value, password: password.value });
        password.value = "";
        try {
            const challenge = await network("/login/challenge", { method: "POST", headers: { "X-IIT-Login": "1" } });
            if (!challenge.ok) { throw new Error("Challenge unavailable."); }
            const proof = (await challenge.json()).csrf;
            const response = await network("/login", { method: "POST", headers: {
                "Content-Type": "application/x-www-form-urlencoded", "X-IIT-CSRF": proof
            }, body });
            if (!response.ok) { throw new Error("Sign-in failed."); }
            const identity = await discover();
            if (!identity) { throw new Error("Session unavailable."); }
            render(identity);
        } catch {
            render(null, "Sign-in failed. Check your credentials and try again.");
        } finally {
            body.delete("password");
            busy = false;
        }
    });

    signout.addEventListener("click", async () => {
        if (busy || !csrf) { return; }
        busy = true;
        try {
            const response = await network("/logout", { method: "POST", headers: { "X-IIT-CSRF": csrf } });
            if (!response.ok && response.status !== 401) { throw new Error("Sign-out failed."); }
            csrf = null;
            render(null, response.status === 401 ? "Session expired. Sign in again." : "Signed out.");
        } catch {
            status.textContent = "Unable to confirm sign-out. Try again.";
        } finally {
            busy = false;
        }
    });

    if (management) {
        const accountForm = document.getElementById("account-management-form");
        const action = document.getElementById("account-action");
        const target = document.getElementById("managed-username");
        const newPassword = document.getElementById("managed-password");
        const role = document.getElementById("managed-role");
        const feedback = document.getElementById("account-management-status");
        const passwordField = document.getElementById("managed-password-field");
        const roleField = document.getElementById("managed-role-field");
        action.addEventListener("change", () => {
            passwordField.hidden = !["create", "reset"].includes(action.value);
            newPassword.required = !passwordField.hidden;
            newPassword.value = "";
            roleField.hidden = action.value !== "role";
        });
        accountForm.addEventListener("submit", async event => {
            event.preventDefault();
            if (busy) { return; }
            busy = true;
            const body = new URLSearchParams({ username: target.value });
            try {
                let response;
                if (action.value === "inspect") {
                    response = await request("/admin/accounts?" + body);
                } else {
                    body.set("action", action.value);
                    if (action.value === "role") { body.set("role", role.value); }
                    if (!passwordField.hidden) { body.set("password", newPassword.value); }
                    newPassword.value = "";
                    response = await request("/admin/accounts", { method: "POST",
                        headers: { "Content-Type": "application/x-www-form-urlencoded" }, body });
                }
                if (!response.ok) {
                    feedback.textContent = "Account request rejected. Check the account and try again.";
                    return;
                }
                const account = await response.json();
                feedback.textContent = account.username + " · " + account.role + (account.enabled ? " · Enabled" : " · Disabled");
            } catch {
                feedback.textContent = "Unable to confirm the account request.";
            } finally {
                newPassword.value = "";
                body.delete("password");
                busy = false;
            }
        });
    }

    document.addEventListener("visibilitychange", () => { if (!document.hidden) { void refresh(); } });
    void refresh();
    return Object.freeze({ request });
})();
