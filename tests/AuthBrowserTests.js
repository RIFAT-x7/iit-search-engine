"use strict";

const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");

const script = fs.readFileSync("web/auth.js", "utf8");
const csrf = "A".repeat(43);
const fixturePassword = "synthetic browser password";
let passed = 0;

function check(condition, label) {
    assert.ok(condition, label);
    passed++;
}

function model({ page = true, identity = null } = {}) {
    const ids = ["signin-form", "account-username", "account-password", "auth-status", "account-session",
        "administrator-navigation", "reader-navigation", "session-identity", "signout", "account-management",
        "account-management-form", "account-action", "managed-username", "managed-password", "managed-role",
        "account-management-status", "managed-password-field", "managed-role-field"];
    const elements = Object.fromEntries(ids.map(id => [id, {
        hidden: true, value: "", textContent: "", listeners: {},
        addEventListener(type, listener) { this.listeners[type] = listener; }
    }]));
    const document = {
        body: { hidden: false },
        hidden: false, events: {},
        getElementById(id) { return page ? elements[id] : null; },
        addEventListener(type, listener) { this.events[type] = listener; }
    };
    let user = identity;
    let allowLogin = true;
    const calls = [];
    const redirects = [];
    const events = {};
    let reloads = 0;
    const window = {
        addEventListener(type, listener) { events[type] = listener; },
        location: { replace(path) { redirects.push(path); }, reload() { reloads++; } }
    };
    vm.runInNewContext(script, {
        document, window, Headers, URLSearchParams, fetch: async (path, options) => {
            calls.push({ path, ...options, body: options.body?.toString() });
            const respond = (status, data) => ({ ok: status >= 200 && status < 300, status, json: async () => data });
            if (path === "/session") { return user ? respond(200, { ...user, csrf }) : respond(401, {}); }
            if (path === "/login/challenge") { return respond(200, { csrf }); }
            if (path === "/login") {
                if (!allowLogin) { return respond(401, {}); }
                user = { username: "fixture-admin", role: "ADMINISTRATOR" };
                return respond(200, {});
            }
            if (path === "/logout") {
                if (!user) { return respond(401, {}); }
                user = null;
                return respond(200, {});
            }
            if (path.startsWith("/admin/accounts")) {
                if (options.method === "POST") {
                    const actual = new Request("https://fixture.invalid" + path, options);
                    const type = actual.headers.get("content-type");
                    if (!/^application\/x-www-form-urlencoded(?:; charset=UTF-8)?$/i.test(type || "")) {
                        return respond(415, {});
                    }
                }
                return respond(200, { username: "fixture-reader", role: "READER", enabled: true });
            }
            return user ? respond(200, {}) : respond(401, {});
        },
        get sessionStorage() { throw new Error("Unexpected sessionStorage access"); },
        get localStorage() { throw new Error("Unexpected localStorage access"); }
    });
    return {
        elements, document, window, calls, redirects, events,
        reloads: () => reloads,
        rejectLogin() { allowLogin = false; },
        expire() { user = null; }
    };
}

const settle = () => new Promise(resolve => setImmediate(resolve));

async function run() {
    const anonymous = model();
    await settle();
    const ui = anonymous.elements;
    check(!ui["signin-form"].hidden && ui["account-session"].hidden, "anonymous session discovery shows login");
    ui["account-username"].value = "fixture-admin";
    ui["account-password"].value = fixturePassword;
    const enter = ui["signin-form"].listeners.submit({ preventDefault() {} });
    check(ui["account-password"].value === "", "password field clears before waiting for HTTPS");
    await enter;
    check(anonymous.calls.map(call => call.path).join(",") === "/session,/login/challenge,/login,/session", "login and session discovery order");
    const challenge = anonymous.calls[1];
    check(challenge.method === "POST" && challenge.headers["X-IIT-Login"] === "1", "challenge requires POST and custom header");
    const login = anonymous.calls[2];
    check(login.headers["X-IIT-CSRF"] === csrf && login.credentials === "same-origin", "browser sends login proof to its own origin");
    check(!login.path.includes(fixturePassword) && new URLSearchParams(login.body).get("password") === fixturePassword,
        "password is sent in the request body only");
    check(!ui["administrator-navigation"].hidden && ui["signin-form"].hidden, "administrator sees role-aware navigation");
    await ui.signout.listeners.click();
    check(anonymous.calls.at(-1).method === "POST" && anonymous.calls.at(-1).headers["X-IIT-CSRF"] === csrf,
        "logout sends the session CSRF");
    check(!ui["signin-form"].hidden && ui["account-session"].hidden, "logout restores login");

    anonymous.rejectLogin();
    ui["account-password"].value = fixturePassword;
    await ui["signin-form"].listeners.submit({ preventDefault() {} });
    check(ui["auth-status"].textContent === "Sign-in failed. Check your credentials and try again."
        && ui["account-password"].value === "", "failed login displays one generic response and clears the field");

    const reader = model({ identity: { username: "fixture-reader", role: "READER" } });
    await settle();
    check(!reader.elements["account-session"].hidden && reader.elements["administrator-navigation"].hidden,
        "reader sees session identity without collection navigation");
    check(reader.elements["reader-navigation"].hidden && reader.elements["account-management"].hidden,
        "unmigrated reader has neither search nor account-management navigation");
    const published = model({ identity: { username: "fixture-reader", role: "READER", collectionAvailable: true } });
    await settle();
    check(!published.elements["reader-navigation"].hidden && published.elements["administrator-navigation"].hidden
        && published.elements["account-management"].hidden, "migrated reader sees only the reader navigation");
    reader.expire();
    reader.document.events.visibilitychange();
    await settle();
    check(reader.elements["auth-status"].textContent === "Session expired. Sign in again."
        && !reader.elements["signin-form"].hidden, "revisited sign-in page detects expiry");

    const protectedPage = model({ page: false, identity: { username: "fixture-admin", role: "ADMINISTRATOR" } });
    protectedPage.events.pageshow({ persisted: false });
    check(!protectedPage.document.body.hidden && protectedPage.reloads() === 0, "fresh protected load stays visible");
    protectedPage.events.pagehide({});
    check(protectedPage.document.body.hidden, "protected page is concealed before entering history");
    protectedPage.events.pageshow({ persisted: true });
    check(protectedPage.document.body.hidden && protectedPage.reloads() === 1,
        "restored protected DOM stays hidden until a fresh authorized request");
    const request = protectedPage.window.IitAuth.request;
    await request("/admin/documents?name=fixture.txt", { method: "DELETE", headers: { Authorization: "Bearer fixture" } });
    const mutation = protectedPage.calls.at(-1);
    check(mutation.headers.get("X-IIT-CSRF") === csrf && !mutation.headers.has("Authorization"),
        "protected manager sends CSRF and browser cookies only");
    await request("/categories");
    check(!protectedPage.calls.at(-1).headers.has("X-IIT-CSRF"), "safe reads do not attach CSRF");
    protectedPage.expire();
    await request("/categories");
    check(protectedPage.redirects[0] === "/", "expired protected fetch returns the browser to sign-in");
    await assert.rejects(request("//another-origin.example/login"));
    check(true, "session adapter rejects external URLs");
    check(!script.includes("innerHTML") && !script.includes("document.cookie"), "sign-in uses safe rendering and browser-owned cookies");
    const manager = model({ identity: { username: "fixture-admin", role: "ADMINISTRATOR" } });
    await settle();
    const management = manager.elements;
    check(!management["account-management"].hidden, "administrator receives browser account controls");
    management["managed-username"].value = "fixture-reader";
    management["account-action"].value = "create";
    management["account-action"].listeners.change();
    management["managed-password"].value = fixturePassword;
    await management["account-management-form"].listeners.submit({ preventDefault() {} });
    const create = manager.calls.at(-1);
    check(create.path === "/admin/accounts" && create.method === "POST" && create.headers.get("X-IIT-CSRF") === csrf
        && new URLSearchParams(create.body).get("password") === fixturePassword && management["managed-password"].value === "",
        "account provisioning sends the password in the protected body and clears the field");
    check(management["account-management-status"].textContent.includes("fixture-reader"),
        "browser form encoding is accepted for account creation");
    for (const action of ["reset", "disable", "enable", "role"]) {
        management["account-action"].value = action;
        management["account-action"].listeners.change();
        management["managed-password"].value = fixturePassword;
        management["managed-role"].value = "READER";
        await management["account-management-form"].listeners.submit({ preventDefault() {} });
        check(management["account-management-status"].textContent.includes("fixture-reader"),
            action + " account request uses an accepted media type");
    }
    manager.events.pagehide({});
    manager.events.pageshow({ persisted: true });
    check(manager.document.body.hidden && manager.reloads() === 1, "restored account controls are also concealed");
    console.log("Authentication browser: total passed: " + passed + "; total failed: 0");
}

run().catch(error => { console.error(error.message); process.exitCode = 1; });
