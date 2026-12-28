// Dependency-free DOM/fetch model. Real browser acceptance is reported separately.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const vm = require("node:vm");
const source = fs.readFileSync("web/admin.js", "utf8");
const html = fs.readFileSync("web/admin.html", "utf8");
const css = fs.readFileSync("web/admin.css", "utf8");
const TOKEN = "disposable_model_token_" + "x".repeat(32);
let passed = 0;
const tick = () => new Promise(resolve => setImmediate(resolve));
const file = (name = "notice.txt", size = 40) => ({ name, size });

function client(mode = "managed", authenticated = false) {
    const limits = mode === "managed" ? "1048576,1048576,1048576,1048576" : "1048576,1048576,5242880,1048576";
    const document = { activeElement: null, body: { dataset: { collectionMode: mode,
        uploadLimits: limits + (mode?.endsWith("-ocr") ? ",1048576,1048576" : "") } } };
    if (authenticated) { document.body.dataset.httpsAuth = "true"; }
    function element(tag = "div") {
        return {
            tagName: tag, children: [], listeners: {}, attributes: {}, dataset: {}, hidden: false, disabled: false,
            files: [], _value: "", _text: "", parentElement: null,
            get value() { return this._value; },
            set value(value) { this._value = value; if (value === "") { this.files = []; } },
            get textContent() { return this._text + this.children.map(child => child.textContent).join(""); },
            set textContent(value) { this.replaceChildren(); this._text = String(value); },
            replaceChildren() { for (const child of this.children) { child.parentElement = null; } this.children = []; this._text = ""; },
            appendChild(child) { child.parentElement = this; this.children.push(child); return child; },
            append(...children) { for (const child of children) { this.appendChild(child); } },
            querySelectorAll(selector) {
                if (selector !== "input:checked" && selector !== "input") { throw new Error("Unexpected selector"); }
                return this.children.flatMap(child => child.children.filter(node => node.tagName === "input"
                    && (selector === "input" || node.checked)));
            },
            setAttribute(name, value) { this.attributes[name] = value; },
            addEventListener(type, listener) { this.listeners[type] = listener; },
            focus() { if (!this.disabled && !this.hidden) { document.activeElement = this; } },
            click() {
                for (let node = this; node; node = node.parentElement) { if (node.hidden || node.disabled) { return; } }
                return this.listeners.click?.();
            },
            set innerHTML(value) { throw new Error("Unsafe rendering"); }
        };
    }
    const elements = {};
    for (const match of html.matchAll(/<([a-z][a-z0-9-]*)\b[^>]*\bid="([^"]+)"[^>]*>/gi)) {
        const node = element(match[1]);
        node.hidden = /\shidden(?:\s|>)/.test(match[0]);
        node.disabled = /\sdisabled(?:\s|>)/.test(match[0]);
        elements[match[2]] = node;
    }
    const get = id => { assert.ok(elements[id], "Unknown HTML id: " + id); return elements[id]; };
    for (const [parent, child] of [["access-panel", "unlock-form"], ["unlock-form", "admin-token"], ["unlock-form", "unlock-admin"],
        ["manager-workspace", "upload-controls"], ["upload-controls", "upload-file"], ["manager-workspace", "document-inventory"],
        ["manager-workspace", "replacement-panel"], ["replacement-panel", "replace-controls"], ["replace-controls", "replacement-file"]]) {
        get(parent).appendChild(get(child));
    }
    document.getElementById = get;
    document.createElement = element;
    const requests = [], confirmations = [], timers = new Map(), events = {};
    let nextTimer = 0, confirmAnswer = true;
    const context = { document, URLSearchParams, AbortController,
        window: { confirm(text) { confirmations.push(text); return confirmAnswer; }, addEventListener(type, listener) { events[type] = listener; } },
        setTimeout(callback) { const id = ++nextTimer; timers.set(id, callback); return id; },
        clearTimeout(id) { timers.delete(id); },
        fetch(url, options) { return new Promise((resolve, reject) => requests.push({ url, options, resolve, reject })); }
    };
    if (authenticated) { context.window.IitAuth = { request: context.fetch }; }
    for (const forbidden of ["localStorage", "sessionStorage", "indexedDB", "console"]) {
        Object.defineProperty(context, forbidden, { get() { throw new Error("Forbidden credential sink: " + forbidden); } });
    }
    Object.defineProperty(document, "cookie", { get() { throw new Error("Cookie access"); }, set() { throw new Error("Cookie access"); } });
    vm.runInNewContext(fs.readFileSync("web/document-ui.js", "utf8") + "\n" + source, context);
    return {
        get, requests, confirmations, timers, events, document,
        submit(id) { return get(id).listeners.submit({ preventDefault() {} }); },
        respond(index, data, status = 200, type = "application/json; charset=utf-8", headers = {}) {
            requests[index].resolve({ status, ok: status >= 200 && status < 300,
                headers: { get(name) { return name === "Content-Type" ? type : headers[name] ?? null; } }, async json() { return data; } });
        },
        async unlock(names = [], token = TOKEN) {
            get("admin-token").value = token;
            const index = requests.length, pending = this.submit("unlock-form");
            this.respond(index, { documents: names });
            await pending;
        },
        choose(id, selected) { get(id).files = Array.isArray(selected) ? selected : selected ? [selected] : []; get(id).listeners.change(); },
        names() { return get("document-inventory").children.map(row => row.children[0].textContent); },
        button(row, action) { return get("document-inventory").children[row].children[1].children.find(node => node.textContent === action); },
        confirm(answer) { confirmAnswer = answer; },
        timeout() { for (const callback of timers.values()) { callback(); } }
    };
}
async function test(name, check) { await check(); passed++; console.log("PASS: " + name); }
async function completeChange(page, pending, index, method, name, names) {
    page.respond(index, { status: method === "POST" ? "created" : method === "PUT" ? "replaced" : "deleted", filename: name }, method === "POST" ? 201 : 200);
    await tick();
    assert.equal(page.requests[index + 1].options.method, "GET");
    page.respond(index + 1, { documents: names });
    await pending;
}

async function main() {
    await test("HTTPS visibility migration requires confirmation and refreshes the publication state", async () => {
        const page = client("managed", true);
        const inventory = { documents: ["notice.txt"], organization: {
            categories: [{ id: "uncategorized", name: "Uncategorized", count: 1 }],
            rows: [{ name: "notice.txt", category: "uncategorized", tags: [] }],
            total: 1, originalBytes: 40, formats: { TXT: 1 }, sources: { NATIVE: 1 }
        } };
        page.respond(0, inventory);
        await tick();
        assert.equal(page.get("visibility-panel").hidden, false);
        assert.match(page.get("visibility-status").textContent, /Back up/);
        page.confirm(false);
        page.get("enable-visibility").click();
        assert.equal(page.requests.length, 1);
        page.confirm(true);
        const migration = page.get("enable-visibility").click();
        const update = page.requests[1];
        assert.equal(update.url, "/admin/organization");
        assert.equal(update.options.body.get("confirm"), "publish-existing");
        assert.equal(update.options.body.get("action"), "enable-visibility");
        page.respond(1, { status: "saved" });
        await tick();
        inventory.organization.visibilityEnabled = true;
        inventory.organization.rows[0].visibility = "READER_VISIBLE";
        page.respond(2, inventory);
        await migration;
        assert.equal(page.get("enable-visibility").hidden, true);
        assert.equal(page.get("document-visibility").value, "READER_VISIBLE");
        assert.match(page.get("admin-status").textContent, /Reader access enabled/);
        page.get("document-visibility").value = "ADMIN_ONLY";
        const revoke = page.get("save-visibility").click();
        assert.equal(page.requests[3].options.body.get("visibility"), "ADMIN_ONLY");
        assert.equal(page.requests[3].options.body.get("name"), "notice.txt");
        page.respond(3, { status: "saved" });
        await tick();
        inventory.organization.rows[0].visibility = "ADMIN_ONLY";
        page.respond(4, inventory);
        await revoke;
        assert.match(page.get("document-inventory").textContent, /Administrators only/);
    });
    await test("Organization dashboard and editing use text content and the local bearer token", async () => {
        const page = client();
        page.get("admin-token").value = TOKEN;
        const unlocked = page.submit("unlock-form");
        const data = { documents: ["reading.txt"], organization: {
            categories: [{ id: "uncategorized", name: "Uncategorized", count: 0 },
                { id: "reading", name: "<Reading>", count: 1 }],
            rows: [{ name: "reading.txt", category: "reading", tags: ["<draft>", "বাংলা"] }],
            total: 1, originalBytes: 40, formats: { TXT: 1 }, sources: { NATIVE: 1 }
        } };
        page.respond(0, data);
        await unlocked;
        assert.equal(page.get("organization-panel").hidden, false);
        assert.match(page.get("organization-summary").textContent, /40 original bytes/);
        assert.match(page.get("category-summary").textContent, /<Reading> \(1\)/);
        assert.equal(page.get("document-tags").value, "<draft>\nবাংলা");
        assert.match(page.get("document-inventory").children[0].textContent, /<draft>/);
        page.get("inventory-category").value = "uncategorized";
        page.get("inventory-category").listeners.change();
        assert.deepEqual(page.names(), []);
        page.get("rename-target").value = "duplicate.txt";
        const rename = page.get("rename-document").click();
        const request = page.requests[1];
        assert.equal(request.url, "/admin/organization");
        assert.equal(request.options.headers.Authorization, "Bearer " + TOKEN);
        assert.equal(request.options.body.get("target"), "duplicate.txt");
        page.respond(1, { error: "Document name conflicts with an existing document." }, 409);
        await rename;
        assert.match(page.get("admin-status").textContent, /conflicts/);
        page.get("lock-admin").click();
        assert.equal(page.get("organization-panel").hidden, true);
        assert.equal(page.get("document-tags").value, "");
    });
    await test("Initial state locks management and sends no requests", async () => {
        const page = client();
        assert.equal(page.get("manager-workspace").hidden, true);
        assert.equal(page.get("access-panel").hidden, false);
        assert.equal(page.get("lock-admin").hidden, true);
        assert.equal(page.get("upload-controls").disabled, true);
        assert.equal(page.requests.length, 0);
    });
    await test("Unlock verifies the token before revealing controls and clears the input", async () => {
        const page = client();
        page.get("admin-token").value = TOKEN;
        const pending = page.submit("unlock-form");
        assert.equal(page.get("manager-workspace").hidden, true);
        assert.equal(page.get("admin-token").value, "");
        assert.equal(page.get("unlock-admin").disabled, true);
        page.respond(0, { documents: [] });
        await pending;
        assert.equal(page.get("manager-workspace").hidden, false);
        assert.equal(page.get("upload-controls").disabled, false);
        assert.equal(page.document.activeElement, page.get("refresh-documents"));
    });
    await test("Requests use exact bearer headers and same-origin URLs without credentials in URLs", async () => {
        const page = client(); await page.unlock();
        const request = page.requests[0];
        assert.equal(request.url, "/admin/documents?organization=1");
        assert.equal(request.options.headers.Authorization, "Bearer " + TOKEN);
        assert.equal(request.options.credentials, "omit");
        assert.equal(request.options.redirect, "error");
        assert.equal(request.options.cache, "no-store");
        assert.ok(!request.url.includes(TOKEN));
    });
    await test("Blank and malformed token formats fail locally without exposing input", async () => {
        for (const token of ["", " ", "short", "x".repeat(32) + "\r\nInjected: value"]) {
            const page = client(); page.get("admin-token").value = token;
            await page.submit("unlock-form");
            assert.equal(page.requests.length, 0);
            assert.equal(page.get("admin-token").value, "");
        }
    });
    await test("Wrong tokens keep controls hidden and do not echo server errors", async () => {
        const page = client(); page.get("admin-token").value = TOKEN;
        const pending = page.submit("unlock-form"); page.respond(0, { error: TOKEN }, 401); await pending;
        assert.equal(page.get("manager-workspace").hidden, true);
        assert.equal(page.get("admin-token").value, "");
        assert.ok(!page.get("admin-status").textContent.includes(TOKEN));
    });
    await test("Unlock network errors clear access state", async () => {
        const page = client(); page.get("admin-token").value = TOKEN;
        const pending = page.submit("unlock-form"); page.requests[0].reject(new Error(TOKEN)); await pending;
        assert.equal(page.get("lock-admin").hidden, true);
        assert.equal(page.get("manager-workspace").hidden, true);
        assert.ok(!page.get("admin-status").textContent.includes(TOKEN));
    });
    await test("No persistent storage or logging receives credentials", async () => {
        const page = client(); await page.unlock(); page.get("lock-admin").click();
        assert.doesNotMatch(source, /localStorage|sessionStorage|indexedDB|document\.cookie|console\.|innerHTML|eval\(/);
        const tokenTag = html.match(/<input[^>]*id="admin-token"[^>]*>/)[0];
        assert.match(tokenTag, /type="password"/); assert.match(tokenTag, /autocomplete="off"/);
        assert.doesNotMatch(tokenTag, /\sname=/);
        assert.doesNotMatch(html, /<script[^>]*>[^<]+/);
    });
    await test("Lock clears inventory, files, target and authorization for subsequent actions", async () => {
        const page = client(); await page.unlock(["a.txt"]);
        page.button(0, "Replace").click(); page.choose("replacement-file", file());
        page.get("lock-admin").click();
        assert.equal(page.get("manager-workspace").hidden, true);
        assert.deepEqual(page.names(), []);
        assert.equal(page.get("replacement-target").textContent, "");
        assert.equal(page.get("replacement-file").files.length, 0);
        await page.get("refresh-documents").click(); await page.submit("upload-form");
        assert.equal(page.requests.length, 1);
    });
    await test("Leaving the page locks access, including a browser back-cache restore", async () => {
        const page = client(); await page.unlock(["a.txt"]); page.events.pagehide();
        assert.equal(page.get("manager-workspace").hidden, true);
        assert.equal(page.get("lock-admin").hidden, true);
    });
    await test("Inventory sorts filenames and exposes only safely encoded text links", async () => {
        const page = client(); await page.unlock(["z.txt", "a & + %.txt"]);
        assert.deepEqual(page.names(), ["a & + %.txt", "z.txt"]);
        const link = page.button(0, "View text");
        assert.equal(new URL(link.href, "http://127.0.0.1:8080").searchParams.get("name"), "a & + %.txt");
        assert.equal(link.rel, "noopener");
        assert.match(page.get("inventory-count").textContent, /^2 managed/);
    });
    await test("Malicious-looking filenames remain text rather than HTML or code", async () => {
        const name = '<img src=x onerror="alert(1)">.txt';
        const page = client(); await page.unlock([name]);
        assert.deepEqual(page.names(), [name]);
        assert.equal(page.get("document-inventory").children[0].children[0].children.length, 0);
    });
    await test("Empty inventory has a clear state and zero count", async () => {
        const page = client(); await page.unlock();
        assert.equal(page.get("inventory-empty").hidden, false);
        assert.match(page.get("inventory-count").textContent, /^0 managed/);
    });
    await test("Upload requires a selected txt file within the byte limit", async () => {
        const page = client(); await page.unlock();
        for (const input of [null, file("x.pdf"), file("x.txt", 1048577)]) {
            page.choose("upload-file", input); await page.submit("upload-form");
            assert.equal(page.requests.length, 1);
            assert.equal(page.get("admin-status").dataset.state, "error");
        }
    });
    await test("File selection reports the exact filename and byte count as text", async () => {
        const page = client(); await page.unlock(); page.choose("upload-file", file("Bangla & notes.TXT", 234));
        assert.equal(page.get("upload-selection").textContent, "Bangla & notes.TXT · 234 bytes");
    });
    await test("Upload passes the original File object with explicit raw UTF-8 content type", async () => {
        const page = client(); await page.unlock(); const selected = file("notice & +.TXT");
        page.choose("upload-file", selected); const pending = page.submit("upload-form");
        assert.equal(page.requests[1].options.body, selected);
        assert.equal(page.requests[1].options.method, "POST");
        assert.equal(page.requests[1].options.headers["Content-Type"], "text/plain; charset=utf-8");
        assert.equal(new URL(page.requests[1].url, "http://localhost").searchParams.get("name"), selected.name);
        await completeChange(page, pending, 1, "POST", selected.name, [selected.name]);
        assert.match(page.get("admin-status").textContent, /now searchable/);
        assert.equal(page.get("upload-file").files.length, 0);
    });
    await test("Missing or unknown mode cannot unlock or issue administrative mutations", async () => {
        for (const mode of [null, "unconfigured", "default", "lan-read", "managed-mixed?enabled=true"]) {
            const page = client(mode);
            page.get("admin-token").value = TOKEN;
            await page.submit("unlock-form");
            await page.submit("upload-form");
            await page.submit("replace-form");
            assert.equal(page.requests.length, 0);
            assert.equal(page.get("unlock-admin").disabled, true);
            assert.equal(page.get("upload-controls").disabled, true);
            assert.equal(page.get("manager-workspace").hidden, true);
        }
    });
    await test("Mixed admits original file objects with extension-controlled MIME and picker settings", async () => {
        for (const mode of ["managed-mixed", "lan-admin"]) {
            for (const [name, type] of [
                ["a.TxT", "text/plain; charset=utf-8"], ["b.PdF", "application/pdf"],
                ["বাংলা.DoCX", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"]
            ]) {
                const page = client(mode);
                await page.unlock();
                assert.match(page.get("upload-file").accept, /\.txt.*\.pdf.*\.docx/);
                assert.match(page.get("upload-formats").textContent, /1 MiB/);
                const selected = { ...file(name, 1_048_576), type: "application/octet-stream" };
                page.choose("upload-file", selected);
                const pending = page.submit("upload-form");
                assert.equal(page.requests[1].options.body, selected);
                assert.equal(page.requests[1].options.headers["Content-Type"], type);
                assert.equal(new URL(page.requests[1].url, "http://localhost").searchParams.get("name"), name);
                await completeChange(page, pending, 1, "POST", name, [name]);
                assert.deepEqual(page.names(), [name]);
            }
        }
    });
    await test("Mixed inventory shows format and safe reader/download links with raw view limited to TXT", async () => {
        const page = client("managed-mixed");
        const names = ['<img onerror="x">.pdf', "a.txt", "বাংলা.docx"];
        await page.unlock(names);
        assert.deepEqual(page.names(), names);
        for (const [row, name] of names.entries()) {
            const links = ["Read text", "Download Original"];
            const expectedPaths = ["/reader.html", "/document/download"];
            for (const [i, label] of links.entries()) {
                const url = new URL(page.button(row, label).href, "http://localhost");
                assert.equal(url.pathname, expectedPaths[i]);
                assert.equal(url.searchParams.get("name"), name);
            }
            assert.equal(Boolean(page.button(row, "View text")), row === 1);
            assert.equal(page.get("document-inventory").children[row].children[1].children[0].textContent,
                ["PDF", "TXT", "DOCX"][row]);
        }
    });
    await test("Mixed replacement requires the same format and rejects DOC before confirmation", async () => {
        const page = client("managed-mixed");
        await page.unlock(["exact.PDF"]);
        page.button(0, "Replace").click();
        assert.equal(page.get("replacement-file").accept, ".pdf,application/pdf");
        page.choose("replacement-file", file("different.docx"));
        await page.submit("replace-form");
        page.choose("replacement-file", file("legacy.DOC"));
        await page.submit("replace-form");
        assert.equal(page.requests.length, 1);
        assert.equal(page.confirmations.length, 0);
        const replacement = file("new-local.pdf");
        page.choose("replacement-file", replacement);
        const pending = page.submit("replace-form");
        const request = page.requests[1];
        assert.equal(new URL(request.url, "http://localhost").searchParams.get("name"), "exact.PDF");
        assert.equal(request.options.body, replacement);
        assert.equal(request.options.headers["Content-Type"], "application/pdf");
        await completeChange(page, pending, 1, "PUT", "exact.PDF", ["exact.PDF"]);
    });
    await test("413 can describe a collection or extraction limit without entering recovery", async () => {
        const page = client("managed-mixed");
        await page.unlock();
        page.choose("upload-file", file("a.pdf"));
        const pending = page.submit("upload-form");
        page.respond(1, { error: "hidden internal detail" }, 413);
        await pending;
        assert.match(page.get("admin-status").textContent, /extraction limits and collection limits/);
        assert.equal(page.get("recovery-panel").hidden, true);
        assert.equal(page.get("upload-controls").disabled, false);
    });
    await test("Empty files and the inclusive 1 MiB client boundary are accepted", async () => {
        for (const size of [0, 1048576]) {
            const page = client(); await page.unlock(); page.choose("upload-file", file("a.txt", size));
            const pending = page.submit("upload-form");
            await completeChange(page, pending, 1, "POST", "a.txt", ["a.txt"]);
        }
    });
    await test("Busy state prevents duplicate upload, refresh and conflicting row actions", async () => {
        const page = client(); await page.unlock(["a.txt"]); page.choose("upload-file", file());
        const pending = page.submit("upload-form");
        assert.equal(page.get("manager-workspace").attributes["aria-busy"], "true");
        assert.equal(page.get("upload-controls").disabled, true);
        assert.equal(page.get("refresh-documents").disabled, true);
        assert.equal(page.get("lock-admin").disabled, false);
        await page.submit("upload-form"); page.button(0, "Delete").click(); await page.get("refresh-documents").click();
        assert.equal(page.requests.length, 2);
        await completeChange(page, pending, 1, "POST", "notice.txt", ["a.txt", "notice.txt"]);
        assert.equal(page.get("manager-workspace").attributes["aria-busy"], "false");
        assert.equal(page.timers.size, 0);
    });
    await test("A conflict requires a confirmed inventory refresh before another mutation", async () => {
        const page = client(); await page.unlock(["notice.txt"]); page.choose("upload-file", file());
        const pending = page.submit("upload-form"); page.respond(1, { error: "private path" }, 409); await pending;
        assert.match(page.get("admin-status").textContent, /conflicts/);
        assert.equal(page.get("upload-controls").disabled, true);
        const refreshed = page.get("refresh-documents").click(); page.respond(2, { documents: ["notice.txt"] }); await refreshed;
        assert.equal(page.get("upload-controls").disabled, false);
    });
    await test("Known validation rejections show safe specific feedback without retry", async () => {
        for (const code of [400, 404, 413, 415]) {
            const page = client(); await page.unlock(); page.choose("upload-file", file());
            const pending = page.submit("upload-form"); page.respond(1, { error: TOKEN + " stack trace" }, code); await pending;
            assert.equal(page.requests.length, 2);
            assert.equal(page.get("admin-status").dataset.state, "error");
            assert.ok(!page.get("admin-status").textContent.includes(TOKEN));
        }
    });
    await test("Replacement uses the selected existing target and requires an explicit file", async () => {
        const page = client(); await page.unlock(["existing.txt"]); page.button(0, "Replace").click();
        assert.equal(page.get("replacement-target").textContent, "existing.txt");
        assert.equal(page.get("replacement-panel").hidden, false);
        await page.submit("replace-form"); assert.equal(page.requests.length, 1);
        page.choose("replacement-file", file("new-local.txt")); page.confirm(false);
        await page.submit("replace-form"); assert.equal(page.requests.length, 1);
        assert.match(page.confirmations[0], /existing\.txt/); assert.match(page.confirmations[0], /new-local\.txt/);
    });
    await test("Confirmed replacement retains managed identity and refreshes inventory", async () => {
        const page = client(); await page.unlock(["existing.txt"]); page.button(0, "Replace").click();
        const selected = file("different.txt"); page.choose("replacement-file", selected);
        const pending = page.submit("replace-form"); const request = page.requests[1];
        assert.equal(request.options.method, "PUT"); assert.equal(request.options.body, selected);
        assert.equal(new URL(request.url, "http://localhost").searchParams.get("name"), "existing.txt");
        await completeChange(page, pending, 1, "PUT", "existing.txt", ["existing.txt"]);
        assert.match(page.get("admin-status").textContent, /replacement contents/);
        assert.equal(page.get("replacement-panel").hidden, true);
    });
    await test("Cancel replacement clears its file and target", async () => {
        const page = client(); await page.unlock(["a.txt"]); page.button(0, "Replace").click();
        page.choose("replacement-file", file()); page.get("cancel-replacement").click();
        assert.equal(page.get("replacement-panel").hidden, true);
        assert.equal(page.get("replacement-target").textContent, "");
        assert.equal(page.get("replacement-file").files.length, 0);
    });
    await test("Delete requires explicit confirmation and cancellation sends nothing", async () => {
        const page = client(); await page.unlock(["a & b.txt"]); page.confirm(false);
        await page.button(0, "Delete").click(); assert.equal(page.requests.length, 1);
        assert.match(page.confirmations[0], /a & b\.txt/);
    });
    await test("Confirmed deletion sends no body and removes the visible document", async () => {
        const page = client(); await page.unlock(["a.txt"]); const pending = page.button(0, "Delete").click();
        assert.equal(page.requests[1].options.method, "DELETE");
        assert.equal(page.requests[1].options.body, undefined);
        await completeChange(page, pending, 1, "DELETE", "a.txt", []);
        assert.deepEqual(page.names(), []); assert.match(page.get("admin-status").textContent, /no longer searchable/);
    });
    await test("Refresh renders only the latest confirmed inventory", async () => {
        const page = client(); await page.unlock(["old.txt"]); const pending = page.get("refresh-documents").click();
        page.respond(1, { documents: ["new.txt"] }); await pending;
        assert.deepEqual(page.names(), ["new.txt"]);
    });
    await test("Failed refresh retains labelled old inventory but disables mutations", async () => {
        const page = client(); await page.unlock(["a.txt"]); const pending = page.get("refresh-documents").click();
        page.requests[1].reject(new Error("offline")); await pending;
        assert.deepEqual(page.names(), ["a.txt"]); assert.equal(page.get("upload-controls").disabled, true);
        assert.match(page.get("admin-status").textContent, /last confirmed refresh/);
    });
    await test("Network loss after a mutation never retries or claims rollback", async () => {
        const page = client(); await page.unlock(); page.choose("upload-file", file());
        const pending = page.submit("upload-form"); page.requests[1].reject(new Error(TOKEN)); await pending;
        assert.equal(page.requests.length, 2);
        assert.match(page.get("admin-status").textContent, /completion is uncertain/);
        assert.equal(page.get("recovery-panel").hidden, false);
        assert.equal(page.get("upload-controls").disabled, true);
        assert.ok(!page.get("admin-status").textContent.includes(TOKEN));
    });
    await test("Uncertain replacement requires refresh and a human content check", async () => {
        const page = client(); await page.unlock(["a.txt"]); page.button(0, "Replace").click(); page.choose("replacement-file", file());
        const pending = page.submit("replace-form"); page.requests[1].reject(new Error("lost response")); await pending;
        page.get("acknowledge-recovery").click(); assert.equal(page.get("upload-controls").disabled, true);
        const refreshed = page.get("refresh-documents").click(); page.respond(2, { documents: ["a.txt"] }); await refreshed;
        assert.equal(page.get("upload-controls").disabled, true);
        assert.match(page.get("admin-status").textContent, /Check document contents/);
        page.get("acknowledge-recovery").click(); assert.equal(page.get("upload-controls").disabled, false);
        assert.match(page.get("admin-status").textContent, /No success or rollback was inferred/);
        assert.match(html, /Filenames alone cannot confirm replacement content/);
    });
    await test("Storage errors and overload responses are treated as uncertain writes", async () => {
        for (const code of [500, 503, 429]) {
            const page = client(); await page.unlock(); page.choose("upload-file", file());
            const pending = page.submit("upload-form"); page.respond(1, {}, code); await pending;
            assert.equal(page.get("recovery-panel").hidden, false); assert.equal(page.requests.length, 2);
        }
    });
    await test("Unexpected successful status, JSON shape and content type cannot claim success", async () => {
        for (const [data, code, type] of [[{}, 201, "application/json"], [{ status: "created", filename: "wrong.txt" }, 201, "application/json"],
            [{ status: "created", filename: "notice.txt" }, 200, "application/json"], [null, 201, "text/html"]]) {
            const page = client(); await page.unlock(); page.choose("upload-file", file());
            const pending = page.submit("upload-form"); page.respond(1, data, code, type); await pending;
            assert.equal(page.get("recovery-panel").hidden, false);
            assert.equal(page.requests.length, 2);
        }
    });
    await test("Malformed JSON after a possibly completed write remains uncertain", async () => {
        const page = client(); await page.unlock(); page.choose("upload-file", file()); const pending = page.submit("upload-form");
        page.requests[1].resolve({ status: 201, ok: true, headers: { get: () => "application/json" }, json: async () => { throw new SyntaxError("bad JSON"); } });
        await pending; assert.equal(page.get("recovery-panel").hidden, false);
    });
    await test("Confirmed mutation followed by refresh failure keeps its confirmed outcome", async () => {
        const page = client(); await page.unlock(); page.choose("upload-file", file()); const pending = page.submit("upload-form");
        page.respond(1, { status: "created", filename: "notice.txt" }, 201); await tick();
        page.requests[2].reject(new Error("offline")); await pending;
        assert.match(page.get("admin-status").textContent, /Document uploaded/);
        assert.match(page.get("admin-status").textContent, /Inventory could not be refreshed/);
        assert.equal(page.get("recovery-panel").hidden, true);
    });
    await test("Authorization rejection on any operation locks without claiming an uncertain write", async () => {
        for (const code of [401, 403]) {
            const page = client(); await page.unlock(); page.choose("upload-file", file()); const pending = page.submit("upload-form");
            page.respond(1, { error: TOKEN }, code); await pending;
            assert.equal(page.get("manager-workspace").hidden, true);
            await page.unlock(); assert.equal(page.get("recovery-panel").hidden, true);
        }
    });
    await test("Invalid inventory payloads fail closed rather than rendering partial data", async () => {
        for (const data of [{}, { documents: ["a.txt", 4] }, { documents: ["a.txt", "a.txt"] }, { documents: [""] }]) {
            const page = client(); page.get("admin-token").value = TOKEN; const pending = page.submit("unlock-form");
            page.respond(0, data); await pending;
            assert.equal(page.get("manager-workspace").hidden, true);
        }
    });
    await test("Old refresh responses cannot overwrite a newly unlocked session", async () => {
        const page = client(); await page.unlock(["old.txt"]); const pending = page.get("refresh-documents").click();
        page.get("lock-admin").click(); await page.unlock(["fresh.txt"]);
        page.respond(1, { documents: ["stale.txt"] }); await pending;
        assert.deepEqual(page.names(), ["fresh.txt"]);
    });
    await test("Cancelled unlock responses cannot reveal management controls", async () => {
        const page = client(); page.get("admin-token").value = TOKEN; const pending = page.submit("unlock-form");
        page.get("lock-admin").click(); page.respond(0, { documents: ["secret.txt"] }); await pending;
        assert.equal(page.get("manager-workspace").hidden, true); assert.deepEqual(page.names(), []);
        assert.equal(page.requests[0].options.signal.aborted, true);
    });
    const canonical = text => ({ previewId: "11111111-2222-4333-8444-555555555555", complete: true, text });
    async function discoverReview(page, groups, replacement = false) {
        const input = replacement ? "replacement-file" : "upload-file";
        page.choose(input, file("legacy.docx"));
        page.get(replacement ? "replacement-bijoy" : "upload-bijoy").checked = true;
        const index = page.requests.length;
        const pending = page.submit(replacement ? "replace-form" : "upload-form");
        page.respond(index, { operation: "f".repeat(64) }); await tick();
        page.respond(index + 1, { session: "a".repeat(64), format: "DOCX", groups }); await tick();
        return { pending, previewIndex: index + 2 };
    }
    const candidates = count => Array.from({ length: count }, (_, id) => ({ id, text: "<script>" + id }));
    const previewForm = (page, index) => new URLSearchParams(page.requests[index].options.body);
    await test("Simple Bijoy review automatically previews all groups as plain canonical text", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(3));
        assert.equal(page.get("bijoy-panel").hidden, false);
        assert.equal(page.get("bijoy-advanced").hidden, true);
        assert.equal(page.get("bijoy-groups").children.length, 0);
        assert.match(page.get("bijoy-description").textContent, /legacy\.docx.*DOCX.*40 bytes/);
        assert.equal(page.get("bijoy-count").textContent, "3 of 3 selected");
        assert.equal(page.get("bijoy-save").disabled, true);
        assert.equal(previewForm(page, previewIndex).get("view"), "canonical");
        assert.equal(previewForm(page, previewIndex).get("session"), "a".repeat(64));
        assert.deepEqual(previewForm(page, previewIndex).getAll("group"), ["0", "1", "2"]);
        const original = "<script>\nবাংলা English";
        page.respond(previewIndex, canonical(original)); await pending;
        assert.equal(page.get("bijoy-canonical").textContent, original);
        assert.equal(page.get("bijoy-canonical").children.length, 0);
        assert.equal(page.get("bijoy-save").disabled, false);
        assert.equal(page.requests.length, previewIndex + 1);
    });
    await test("Conversion review switches directly and restores all groups with fresh previews", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(3));
        page.respond(previewIndex, canonical("Converted")); await pending;
        const toggle = page.get("bijoy-save-unchanged");
        assert.equal(toggle.textContent, "Review without conversion");
        const ordinary = toggle.click();
        assert.equal(toggle.textContent, "Review with conversion");
        assert.equal(page.get("bijoy-save").disabled, true);
        assert.equal(page.get("bijoy-canonical").textContent, "");
        assert.equal(previewForm(page, 4).has("group"), false);
        page.respond(4, canonical("Ordinary")); await ordinary;
        const converted = toggle.click();
        assert.equal(page.get("bijoy-advanced").hidden, true);
        assert.equal(page.get("bijoy-save").disabled, true);
        assert.deepEqual(previewForm(page, 5).getAll("group"), ["0", "1", "2"]);
        page.respond(5, canonical("Fresh")); await converted;
        assert.equal(page.get("bijoy-canonical").textContent, "Fresh");
        assert.equal(page.get("bijoy-save").disabled, false);
    });
    await test("Partial selection is restored and mode switching does not alter it", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(3));
        page.respond(previewIndex, canonical("All")); await pending;
        page.get("bijoy-mode").click();
        const box = page.get("bijoy-groups").children[1].children[0];
        box.checked = false; box.listeners.change();
        const simple = page.get("bijoy-mode").click(); page.respond(4, canonical("Partial")); await simple;
        const ordinary = page.get("bijoy-save-unchanged").click(); page.respond(5, canonical("Ordinary")); await ordinary;
        const converted = page.get("bijoy-save-unchanged").click();
        assert.deepEqual(previewForm(page, 6).getAll("group"), ["0", "2"]);
        page.respond(6, canonical("Partial again")); await converted;
    });
    await test("Empty manual selection falls back to all and zero candidates hide conversion", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(2));
        page.respond(previewIndex, canonical("All")); await pending;
        page.get("bijoy-mode").click(); page.get("bijoy-clear-all").click();
        const simple = page.get("bijoy-mode").click(); page.respond(4, canonical("Ordinary")); await simple;
        const converted = page.get("bijoy-save-unchanged").click();
        assert.deepEqual(previewForm(page, 5).getAll("group"), ["0", "1"]);
        page.respond(5, canonical("All again")); await converted;
        page.get("bijoy-cancel").click();
        const next = await discoverReview(page, []);
        assert.equal(page.get("bijoy-save-unchanged").hidden, true);
        page.respond(next.previewIndex, canonical("No candidates")); await next.pending;
    });
    await test("Rapid switches reject stale previews and cancellation clears remembered selection", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(2));
        page.respond(previewIndex, canonical("All")); await pending;
        page.get("bijoy-mode").click();
        const box = page.get("bijoy-groups").children[1].children[0]; box.checked = false; box.listeners.change();
        const simple = page.get("bijoy-mode").click(); page.respond(4, canonical("Partial")); await simple;
        const first = page.get("bijoy-save-unchanged").click();
        const second = page.get("bijoy-save-unchanged").click();
        const third = page.get("bijoy-save-unchanged").click();
        assert.equal(page.requests[5].options.signal.aborted, true);
        assert.equal(page.requests[6].options.signal.aborted, true);
        page.respond(6, canonical("Stale converted")); await second;
        page.respond(5, canonical("Stale ordinary")); await first;
        assert.equal(page.get("bijoy-canonical").textContent, "");
        assert.equal(page.get("bijoy-save").disabled, true);
        page.respond(7, canonical("Current")); await third;
        assert.equal(page.get("bijoy-canonical").textContent, "Current");
        page.get("bijoy-cancel").click();
        const next = await discoverReview(page, candidates(3));
        page.respond(next.previewIndex, canonical("New")); await next.pending;
        page.get("bijoy-mode").click(); page.get("bijoy-clear-all").click();
        const simple2 = page.get("bijoy-mode").click();
        let index = page.requests.length - 1; page.respond(index, canonical("New ordinary")); await simple2;
        const restore = page.get("bijoy-save-unchanged").click(); index = page.requests.length - 1;
        assert.deepEqual(previewForm(page, index).getAll("group"), ["0", "1", "2"]);
        page.respond(index, canonical("New all")); await restore;
    });
    await test("Zero groups use ordinary extraction and require an explicit save confirmation", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, []);
        assert.equal(previewForm(page, previewIndex).has("group"), false);
        page.respond(previewIndex, canonical("Original text")); await pending;
        page.confirm(false); await page.get("bijoy-save").click();
        assert.equal(page.requests.length, 4);
        assert.match(page.confirmations.at(-1), /without Bijoy conversion/);
        page.confirm(true);
        const save = page.get("bijoy-save").click();
        assert.equal(page.requests[4].url, "/admin/bijoy/commit");
        assert.equal(previewForm(page, 4).has("group"), false);
        assert.equal(previewForm(page, 4).has("view"), false);
        page.respond(4, { status: "committed" }); await tick();
        page.respond(5, { documents: ["legacy.docx"] }); await save;
        assert.deepEqual(page.names(), ["legacy.docx"]);
    });
    await test("Advanced review paginates and preserves global selection across pages and modes", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(19));
        page.respond(previewIndex, canonical("All")); await pending;
        page.get("bijoy-mode").click();
        const container = page.get("bijoy-groups");
        assert.equal(container.children.length, 8);
        assert.equal(container.children[0].children[2].tagName, "details");
        page.get("bijoy-next").click();
        assert.equal(page.get("bijoy-page").textContent, "Page 2 of 3");
        page.get("bijoy-clear-all").click();
        assert.equal(page.get("bijoy-count").textContent, "0 of 19 selected");
        page.get("bijoy-select-all").click();
        assert.equal(page.get("bijoy-count").textContent, "19 of 19 selected");
        const box = container.children[0].children[0];
        box.checked = false; box.listeners.change();
        page.get("bijoy-previous").click();
        assert.ok(container.children.every(card => card.children[0].checked));
        const simple = page.get("bijoy-mode").click();
        assert.deepEqual(previewForm(page, 4).getAll("group"), candidates(19).filter(group => group.id !== 8).map(group => String(group.id)));
        page.respond(4, canonical("Partial")); await simple;
        page.get("bijoy-mode").click(); page.get("bijoy-next").click();
        assert.equal(container.children[0].children[0].checked, false);
        assert.equal(page.get("bijoy-count").textContent, "18 of 19 selected");
    });
    await test("512 candidates keep Simple, distant Advanced pages and explicit save compatible", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(512));
        const all = candidates(512).map(group => String(group.id));
        assert.deepEqual(previewForm(page, previewIndex).getAll("group"), all);
        assert.ok(page.requests[previewIndex].options.body.length < 16_384);
        page.respond(previewIndex, canonical("All")); await pending;
        page.get("bijoy-mode").click();
        assert.equal(page.get("bijoy-page").textContent, "Page 1 of 64");
        assert.equal(page.get("bijoy-previous").disabled, true);
        page.get("bijoy-clear-all").click();
        assert.equal(page.get("bijoy-count").textContent, "0 of 512 selected");
        page.get("bijoy-select-all").click();
        assert.equal(page.get("bijoy-count").textContent, "512 of 512 selected");
        assert.equal(page.get("bijoy-save").disabled, true);
        const cards = page.get("bijoy-groups");
        function deselect(offset) {
            const box = cards.children[offset].children[0];
            box.checked = false; box.listeners.change();
        }
        deselect(1);
        for (let i = 1; i < 64; i++) { page.get("bijoy-next").click(); }
        assert.equal(page.get("bijoy-page").textContent, "Page 64 of 64");
        assert.equal(page.get("bijoy-next").disabled, true);
        assert.equal(cards.children.length, 8);
        deselect(6);
        for (let i = 1; i < 64; i++) { page.get("bijoy-previous").click(); }
        assert.equal(cards.children[1].children[0].checked, false);
        const partial = all.filter(id => id !== "1" && id !== "510");
        const simple = page.get("bijoy-mode").click();
        assert.deepEqual(previewForm(page, 4).getAll("group"), partial);
        page.respond(4, canonical("Partial")); await simple;
        const ordinary = page.get("bijoy-save-unchanged").click();
        page.respond(5, canonical("Ordinary")); await ordinary;
        const restored = page.get("bijoy-save-unchanged").click();
        assert.deepEqual(previewForm(page, 6).getAll("group"), partial);
        assert.equal(page.get("bijoy-save").disabled, true);
        page.respond(6, canonical("Restored")); await restored;
        page.confirm(false); await page.get("bijoy-save").click();
        assert.equal(page.requests.length, 7);
        page.confirm(true);
        const save = page.get("bijoy-save").click();
        assert.deepEqual(previewForm(page, 7).getAll("group"), partial);
        page.respond(7, { status: "committed" }); await tick();
        page.respond(8, { documents: ["legacy.docx"] }); await save;
    });
    await test("Stale canonical and group responses cannot restore save permission", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(2));
        page.respond(previewIndex, canonical("Both")); await pending;
        page.get("bijoy-mode").click();
        const boxes = page.get("bijoy-groups").children.map(card => card.children[0]);
        boxes[1].checked = false; boxes[1].listeners.change();
        assert.equal(page.get("bijoy-save").disabled, true);
        const group = page.get("bijoy-group-preview").click();
        assert.equal(previewForm(page, 4).has("view"), false);
        page.respond(4, { groups: [{ id: 0, original: "<script>", converted: "বাংলা" }] }); await group;
        assert.match(page.get("bijoy-output").textContent, /বাংলা/);
        assert.equal(page.get("bijoy-save").disabled, true);
        const late = page.get("bijoy-preview").click();
        boxes[1].checked = true; boxes[1].listeners.change();
        page.respond(5, canonical("Stale")); await late;
        assert.equal(page.get("bijoy-canonical").textContent, "");
        assert.equal(page.get("bijoy-save").disabled, true);
        const lateGroup = page.get("bijoy-group-preview").click();
        boxes[0].checked = false; boxes[0].listeners.change();
        page.respond(6, { groups: [
            { id: 0, original: "A", converted: "obsolete" },
            { id: 1, original: "B", converted: "obsolete" }
        ] }); await lateGroup;
        assert.equal(page.get("bijoy-output").textContent, "");
        assert.equal(page.get("bijoy-save").disabled, true);
    });
    await test("Canonical failures keep save disabled and offer recovery", async () => {
        for (const code of [422, 413, 409, 200]) {
            const page = client("managed-mixed"); await page.unlock();
            const { pending, previewIndex } = await discoverReview(page, candidates(2));
            page.respond(previewIndex, { ...canonical("Partial"), complete: false }, code); await pending;
            assert.equal(page.get("bijoy-canonical").textContent, "");
            assert.equal(page.get("bijoy-save").disabled, true);
            assert.equal(page.get("admin-status").dataset.state, "error");
            if (code === 409) { assert.equal(page.get("bijoy-panel").hidden, true); }
            else {
                page.get("bijoy-mode").click();
                assert.equal(page.get("bijoy-advanced").hidden, false);
                assert.equal(page.get("bijoy-count").textContent, "2 of 2 selected");
            }
        }
    });
    await test("Reviewed replacement can explicitly save without conversion after an empty canonical preview", async () => {
        const page = client("managed-mixed"); await page.unlock(["target.docx"]);
        page.button(0, "Replace").click();
        const { pending, previewIndex } = await discoverReview(page, candidates(2), true);
        assert.match(page.requests[2].url, /name=target.docx&operation=replace/);
        page.respond(previewIndex, canonical("Converted")); await pending;
        const ordinary = page.get("bijoy-save-unchanged").click();
        assert.equal(page.requests[4].url, "/admin/bijoy/preview");
        assert.equal(previewForm(page, 4).has("group"), false);
        page.respond(4, canonical("Unconverted")); await ordinary;
        const save = page.get("bijoy-save").click();
        assert.equal(previewForm(page, 5).has("group"), false);
        page.respond(5, { status: "committed" }); await tick();
        page.respond(6, { documents: ["target.docx"] }); await save;
        assert.deepEqual(page.names(), ["target.docx"]);
    });
    await test("Malformed discovery candidate identifiers fail closed", async () => {
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", file("bad.docx")); page.get("upload-bijoy").checked = true;
        const discovery = page.submit("upload-form"); page.respond(1, { operation: "a".repeat(64) }); await tick();
        page.respond(2, { session: "b".repeat(64), format: "DOCX", groups: [{ id: 1, text: "A" }] }); await discovery;
        assert.equal(page.get("bijoy-panel").hidden, true); assert.equal(page.get("bijoy-groups").children.length, 0);
    });
    await test("Late Bijoy discovery cannot reopen a locked workspace", async () => {
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", file("legacy.docx")); page.get("upload-bijoy").checked = true;
        const discovery = page.submit("upload-form");
        page.get("lock-admin").click();
        page.respond(1, { operation: "b".repeat(64) });
        await discovery;
        assert.equal(page.requests[2].url, "/admin/bijoy/discovery");
        assert.equal(page.get("bijoy-panel").hidden, true);
        assert.equal(page.get("manager-workspace").hidden, true);
    });
    await test("Changing a file invalidates an in-flight discovery", async () => {
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", file("first.docx")); page.get("upload-bijoy").checked = true;
        const discovery = page.submit("upload-form");
        page.respond(1, { operation: "c".repeat(64) }); await tick();
        page.choose("upload-file", file("second.docx"));
        assert.equal(page.requests[2].options.signal.aborted, true);
        assert.equal(page.requests[3].url, "/admin/bijoy/discovery");
        page.respond(2, { session: "c".repeat(64), format: "DOCX", groups: [] });
        await discovery;
        assert.equal(page.get("bijoy-panel").hidden, true);
    });
    await test("Cancellation during automatic canonical preview cannot restore output", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const { pending, previewIndex } = await discoverReview(page, candidates(1));
        page.get("bijoy-cancel").click();
        assert.equal(page.requests[previewIndex].options.signal.aborted, true);
        assert.equal(page.requests[previewIndex + 1].url, "/admin/bijoy/session");
        page.respond(previewIndex, canonical("Late")); await pending;
        assert.equal(page.get("bijoy-panel").hidden, true);
        assert.equal(page.get("bijoy-canonical").textContent, "");
        assert.equal(page.get("bijoy-save").disabled, true);
    });
    await test("Locking a pending write records uncertainty and ignores its late success", async () => {
        const page = client(); await page.unlock(); page.choose("upload-file", file()); const pending = page.submit("upload-form");
        page.get("lock-admin").click(); page.respond(1, { status: "created", filename: "notice.txt" }, 201); await pending;
        assert.equal(page.requests.length, 2); assert.equal(page.get("manager-workspace").hidden, true);
        await page.unlock(["notice.txt"]); assert.equal(page.get("recovery-panel").hidden, false);
    });
    await test("Timeout aborts the request and exposes uncertainty without retry", async () => {
        const page = client(); await page.unlock(); page.choose("upload-file", file()); const pending = page.submit("upload-form");
        page.timeout(); assert.equal(page.requests[1].options.signal.aborted, true);
        page.requests[1].reject(new Error("AbortError")); await pending;
        assert.equal(page.get("recovery-panel").hidden, false); assert.equal(page.requests.length, 2);
    });
    await test("Restricted DOC is offered only in restricted mode and review guidance precedes upload", async () => {
        for (const mode of ["managed", "managed-mixed", "lan-admin", "managed-bijoy-doc"]) {
            const page = client(mode);
            assert.equal(/\.doc,/.test(page.get("upload-file").accept), mode === "managed-bijoy-doc");
            if (mode !== "managed") {
                assert.equal(/\bDOC 1 MiB/.test(page.get("upload-formats").textContent), mode === "managed-bijoy-doc");
            }
        }
        assert.match(html, /<input[^>]+id="upload-file"[^>]+multiple/);
        assert.match(html, /<label[^>]+id="upload-bijoy-option"[^>]*><input id="upload-bijoy" type="checkbox">[^<]+<\/label>/);
        assert.ok(html.indexOf('id="upload-bijoy"') < html.indexOf('id="upload-document"'));
        assert.match(html, /All eligible groups are selected initially.*older font styles.*Check the searchable preview before saving.*Advanced review/);
    });
    await test("Only format-matched candidate-limit responses suggest splitting", async () => {
        for (const [ext, header, status, expected] of [
            ["docx", "512", 413, /512 eligible.*split/], ["doc", "256", 413, /256 eligible.*split/],
            ["docx", "256", 413, /extraction limit/], ["docx", undefined, 413, /extraction limit/],
            ["docx", "512, 512", 413, /extraction limit/], ["doc", "256", 409, /expired/]
        ]) {
            const page = client("managed-bijoy-doc"); await page.unlock();
            page.choose("upload-file", file("one." + ext));
            page.get("upload-bijoy").checked = true;
            const pending = page.submit("upload-form");
            page.respond(1, { operation: "b".repeat(64) }); await tick();
            page.respond(2, { error: "internal diagnostic" }, status, undefined, { "X-Bijoy-Candidate-Limit": header });
            await pending;
            assert.match(page.get("upload-queue").textContent, expected);
            assert.doesNotMatch(page.get("upload-queue").textContent, /internal diagnostic/);
            assert.equal(page.get("bijoy-panel").hidden, true);
        }
    });
    await test("The advertised DOCX limit is inclusive and leaves other format limits intact", async () => {
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", [file("large.pdf", 1048577), file("over.docx", 5242881), file("exact.docx", 5242880)]);
        const pending = page.submit("upload-form");
        assert.equal(page.requests[1].options.body.name, "exact.docx");
        await acceptUpload(page, 1, "exact.docx", ["exact.docx"]);
        await pending;
        assert.match(page.get("upload-formats").textContent, /DOCX 5 MiB/);
        assert.match(page.get("upload-queue").textContent, /PDF file no larger than 1 MiB/);
        assert.match(page.get("upload-queue").textContent, /DOCX file no larger than 5 MiB/);
        assert.match(page.get("queue-summary").textContent, /1 uploaded, 2 failed/);
    });
    await test("OCR administration admits images and shows authoritative timeout guidance", async () => {
        const page = client("managed-mixed-ocr");
        await page.unlock();
        assert.match(page.get("upload-file").accept, /\.png/);
        assert.match(page.get("upload-file").accept, /\.jpeg/);
        page.choose("upload-file", file("poster.jpg"));
        const pending = page.submit("upload-form");
        assert.equal(page.requests[1].options.headers["Content-Type"], "image/jpeg");
        page.respond(1, { error: "private details" }, 503, undefined, { "X-Document-Rejection": "ocr-timeout" });
        await pending;
        assert.match(page.get("admin-status").textContent, /OCR timed out/);
        assert.doesNotMatch(page.get("admin-status").textContent, /uncertain|private details/);
    });
    await test("PDF rejection guidance uses the safe server reason and keeps the upload queue usable", async () => {
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", [file("legacy.pdf"), file("scan.pdf"), file("english.pdf")]);
        const pending = page.submit("upload-form");
        page.respond(1, { error: "private details" }, 400, undefined, { "X-Document-Rejection": "pdf-legacy-font" });
        await tick();
        page.respond(2, { error: "private details" }, 400, undefined, { "X-Document-Rejection": "pdf-no-text" });
        await tick();
        await acceptUpload(page, 3, "english.pdf", ["english.pdf"]);
        await pending;
        assert.match(page.get("upload-queue").textContent, /Export the source as a Unicode PDF/);
        assert.match(page.get("upload-queue").textContent, /Export a searchable PDF from the source/);
        assert.doesNotMatch(page.get("upload-queue").textContent, /private details/);
    });
    await test("Safe rejection indicators identify upload size, extraction size, parser failure and worker timeout", async () => {
        for (const [status, reason, message] of [[413, "upload-size", /upload size/],
            [413, "extracted-text", /extracted text is too large/],
            [503, "parser-unavailable", /text extractor/], [503, "worker-timeout", /worker ran out of time/]]) {
            const page = client("managed-bijoy-doc"); await page.unlock();
            page.choose("upload-file", file("review.doc"));
            page.get("upload-bijoy").checked = true;
            const pending = page.submit("upload-form");
            page.respond(1, { operation: "b".repeat(64) }); await tick();
            page.respond(2, { error: "private details" }, status, undefined, { "X-Document-Rejection": reason });
            await pending;
            assert.match(page.get("admin-status").textContent, message);
            assert.doesNotMatch(page.get("admin-status").textContent, /private details/);
        }
    });
    await test("The picker accepts 25 entries, rejects 26 as a whole and allows removal", async () => {
        const page = client(); await page.unlock();
        page.choose("upload-file", Array.from({ length: 26 }, (_, i) => file(i + ".txt")));
        assert.equal(page.get("upload-queue").children.length, 0);
        assert.match(page.get("admin-status").textContent, /at most 25/);
        page.choose("upload-file", Array.from({ length: 25 }, (_, i) => file(i + ".txt")));
        assert.equal(page.get("upload-queue").children.length, 25);
        page.get("upload-queue").children[0].children[1].click();
        assert.equal(page.get("upload-queue").children.length, 24);
        assert.match(page.get("upload-selection").textContent, /24 files/);
        assert.equal(page.requests.length, 1);
    });
    async function acceptUpload(page, index, name, names) {
        assert.equal(page.requests[index].options.method, "POST");
        assert.equal(page.requests[index].options.body.name, name);
        assert.equal(page.requests.length, index + 1);
        page.respond(index, { status: "created", filename: name }, 201);
        await tick();
        assert.equal(page.requests[index + 1].options.method, "GET");
        assert.equal(page.requests.length, index + 2);
        page.respond(index + 1, { documents: names });
        await tick();
    }
    await test("Mixed queue runs in order with fresh inventory and no overlapping starts", async () => {
        const page = client("managed-mixed"); await page.unlock();
        const files = ["a.txt", "b.pdf", "c.docx"].map(name => file(name));
        page.choose("upload-file", files);
        const pending = page.submit("upload-form");
        await page.submit("upload-form");
        assert.equal(page.requests.length, 2);
        for (const [i, selected] of files.entries()) {
            assert.equal(page.requests[1 + 2 * i].options.body, selected);
            await acceptUpload(page, 1 + 2 * i, selected.name, files.slice(0, i + 1).map(item => item.name));
        }
        await pending;
        assert.match(page.get("queue-summary").textContent, /3 of 3 processed.*3 uploaded/);
        assert.equal(page.get("admin-status").dataset.state, "success");
        assert.match(page.get("admin-status").textContent, /3 uploaded/);
        assert.deepEqual(page.names(), ["a.txt", "b.pdf", "c.docx"]);
    });
    await test("File errors and duplicates are isolated from valid uploads", async () => {
        const page = client("managed-mixed"); await page.unlock(["old.txt"]);
        page.choose("upload-file", [file("odd.exe"), file("big.pdf", 1048577), file("old.txt"),
            file("bad.pdf"), file("new.txt"), file("new.txt"), file("NEW.txt"), file("last.txt")]);
        const pending = page.submit("upload-form");
        assert.equal(page.requests[1].options.body.name, "bad.pdf");
        page.respond(1, {}, 400); await tick();
        await acceptUpload(page, 2, "new.txt", ["old.txt", "new.txt"]);
        assert.equal(page.requests[4].options.body.name, "NEW.txt");
        page.respond(4, {}, 409); await tick();
        await acceptUpload(page, 5, "last.txt", ["old.txt", "new.txt", "last.txt"]);
        await pending;
        assert.match(page.get("queue-summary").textContent, /2 uploaded, 3 failed, 3 skipped/);
        assert.equal(page.get("admin-status").dataset.state, "warning");
        assert.match(page.get("admin-status").textContent, /3 failed/);
        assert.match(page.get("upload-queue").textContent, /no larger than 1 MiB/);
    });
    await test("Word review pauses, confirmed save resumes, and skipping releases the review before continuing", async () => {
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", [file("review.docx"), file("skip.docx"), file("after.pdf")]);
        page.get("upload-bijoy").checked = true;
        const pending = page.submit("upload-form");
        page.respond(1, { operation: "b".repeat(64) }); await tick();
        page.respond(2, { session: "a".repeat(64), groups: candidates(2) }); await tick();
        page.respond(3, canonical("First")); await pending;
        assert.match(page.get("upload-queue").textContent, /Review required/);
        assert.equal(page.requests.length, 4);
        page.confirm(false); await page.get("bijoy-save").click();
        assert.equal(page.requests.length, 4);
        page.confirm(true); const save = page.get("bijoy-save").click();
        assert.equal(page.get("bijoy-cancel").disabled, true);
        page.respond(4, { status: "committed" }); await tick();
        page.respond(5, { documents: ["review.docx"] }); await tick();
        page.respond(6, { operation: "d".repeat(64) }); await tick();
        page.respond(7, { session: "c".repeat(64), groups: candidates(1) }); await tick();
        assert.equal(previewForm(page, 8).get("session"), "c".repeat(64));
        assert.equal(page.get("bijoy-save").disabled, true);
        page.respond(8, canonical("Second")); await save;
        const skip = page.get("bijoy-cancel").click();
        assert.equal(page.requests[9].options.method, "DELETE");
        assert.equal(page.requests.length, 10);
        page.respond(9, { status: "cancelled" }); await tick();
        await acceptUpload(page, 10, "after.pdf", ["review.docx", "after.pdf"]);
        await skip;
        assert.match(page.get("queue-summary").textContent, /2 uploaded, 1 skipped/);
    });
    await test("Cancelling remaining files preserves the current write and earlier uploads", async () => {
        const page = client(); await page.unlock();
        page.choose("upload-file", [file("one.txt"), file("two.txt"), file("three.txt")]);
        const pending = page.submit("upload-form");
        await acceptUpload(page, 1, "one.txt", ["one.txt"]);
        page.get("cancel-queue").click();
        assert.equal(page.requests[3].options.signal.aborted, false);
        await acceptUpload(page, 3, "two.txt", ["one.txt", "two.txt"]); await pending;
        assert.match(page.get("queue-summary").textContent, /2 uploaded, 1 cancelled/);
        assert.equal(page.get("admin-status").dataset.state, "warning");
        assert.match(page.get("admin-status").textContent, /1 cancelled/);
        assert.equal(page.requests.length, 5);
    });
    await test("Skipping the final reviewed file clears loading and reports the queue outcome", async () => {
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", [file("first.txt"), file("last.docx")]);
        page.get("upload-bijoy").checked = true;
        const pending = page.submit("upload-form");
        await acceptUpload(page, 1, "first.txt", ["first.txt"]);
        page.respond(3, { operation: "b".repeat(64) }); await tick();
        page.respond(4, { session: "c".repeat(64), groups: candidates(1) }); await tick();
        page.respond(5, canonical("Preview")); await pending;
        const skip = page.get("bijoy-cancel").click();
        page.respond(6, { status: "cancelled" }); await skip;
        assert.equal(page.get("admin-status").dataset.state, "warning");
        assert.match(page.get("admin-status").textContent, /1 uploaded, 1 skipped/);
        assert.equal(page.get("upload-document").textContent, "Upload documents");
        await page.submit("upload-form");
        assert.match(page.get("admin-status").textContent, /Choose one or more .* files first/);
        assert.equal(page.get("admin-status").dataset.state, "error");
    });
    await test("Review expiry, authorization loss and uncertain writes stop the queue", async () => {
        for (const code of [401, 503]) {
            const page = client(); await page.unlock();
            page.choose("upload-file", [file("one.txt"), file("two.txt")]);
            const pending = page.submit("upload-form"); page.respond(1, {}, code); await pending;
            assert.equal(page.requests.length, 2);
            assert.match(page.get("queue-summary").textContent, /1 cancelled/);
            assert.equal(page.get("manager-workspace").hidden, code === 401);
            assert.equal(page.get("recovery-panel").hidden, code === 401);
            assert.notEqual(page.get("admin-status").dataset.state, "loading");
            if (code === 503) { assert.match(page.get("admin-status").textContent, /uncertain/); }
        }
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", [file("review.docx"), file("later.txt")]);
        page.get("upload-bijoy").checked = true;
        const pending = page.submit("upload-form");
        page.respond(1, { operation: "b".repeat(64) }); await tick();
        page.respond(2, { session: "c".repeat(64), groups: candidates(1) }); await tick();
        page.respond(3, {}, 409); await pending;
        assert.equal(page.get("bijoy-panel").hidden, true);
        assert.match(page.get("queue-summary").textContent, /1 failed, 1 cancelled/);
        assert.ok(!page.requests.some(request => request.url.includes("later.txt")));
    });
    await test("A rejected Word file releases its reservation before the queue resumes", async () => {
        const page = client("managed-mixed"); await page.unlock();
        page.choose("upload-file", [file("over.docx"), file("after.txt")]);
        page.get("upload-bijoy").checked = true;
        const pending = page.submit("upload-form");
        page.respond(1, { operation: "e".repeat(64) }); await tick();
        page.respond(2, {}, 413, undefined, { "X-Bijoy-Candidate-Limit": "512" }); await tick();
        assert.equal(page.requests[3].options.method, "DELETE");
        assert.equal(page.requests.length, 4);
        page.respond(3, {}, 409); await tick(); // The server already released this rejected review.
        await acceptUpload(page, 4, "after.txt", ["after.txt"]);
        await pending;
        assert.match(page.get("upload-queue").textContent, /512 eligible/);
        assert.match(page.get("queue-summary").textContent, /1 uploaded, 1 failed/);
    });
    await test("Locking a batch ignores late writes and will not start another file", async () => {
        const page = client(); await page.unlock();
        page.choose("upload-file", [file("first.txt"), file("later.txt")]);
        const pending = page.submit("upload-form");
        page.get("lock-admin").click();
        page.respond(1, { status: "created", filename: "first.txt" }, 201);
        await pending;
        assert.equal(page.requests.length, 2);
        assert.match(page.get("queue-summary").textContent, /1 cancelled, 1 outcome uncertain/);
        await page.unlock(["first.txt"]);
        assert.equal(page.get("recovery-panel").hidden, false);
        assert.equal(page.get("upload-controls").disabled, true);
    });
    await test("Manager markup and styles provide keyboard, mobile and safe form boundaries", async () => {
        assert.match(html, /class="skip-link"/); assert.match(html, /aria-live="polite"/);
        assert.match(html, /id="replacement-heading" tabindex="-1"/);
        assert.match(html, /data-nav-search href="\/">Search<\/a>/);
        assert.match(html, /type="file" accept="\.txt,text\/plain"/);
        assert.match(css, /@media \(max-width: 850px\)/); assert.match(css, /@media \(max-width: 620px\)/);
        assert.match(html, /href="\/styles.css"/); assert.match(html, /src="\/admin.js" defer/);
    });
    console.log("Admin browser model: total passed: " + passed + "; total failed: 0");
}
main().catch(error => { console.error(error); process.exitCode = 1; });
