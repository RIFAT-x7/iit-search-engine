"use strict";

const assert = require("node:assert/strict");
const vm = require("node:vm");
const fs = require("node:fs");

const source = fs.readFileSync("web/ui.js", "utf8");
function fixture(reader = false) {
    const links = Object.fromEntries(["search", "manager", "account"].map(name => [name, {
        hidden: true, setAttribute(key, value) { this[key] = value; }
    }]));
    const header = { querySelector(selector) { return links[selector.slice(10, -1)]; } };
    const document = {
        querySelector(selector) { return selector === ".workspace-nav" ? header : null; },
        createElement() { return {}; },
        body: { dataset: { httpsAuth: "true", readerView: String(reader) }, classList: { contains: () => false } }
    };
    const window = { confirm: value => value === "known question" };
    vm.runInNewContext(source, { document, window, Promise });
    return { ui: window.IitUi, links };
}
async function main() {
    const { ui, links } = fixture(true);
    assert.equal(links.search.href, "/search.html");
    assert.equal(links.account.hidden, false);
    assert.equal(links.manager.hidden, true);
    ui.navigation({ role: "READER", collectionAvailable: false });
    assert.equal(links.search.hidden, true);
    ui.navigation({ role: "ADMINISTRATOR", collectionAvailable: true });
    assert.equal(links.manager.hidden, false);
    assert.equal(links.search.hidden, false);
    const region = { dataset: {} };
    ui.status(region, "<b>plain text</b>", "error");
    assert.deepEqual(region, { dataset: { state: "error" }, textContent: "<b>plain text</b>" });
    assert.equal(await ui.confirm("known question"), true);
    assert.equal(await ui.confirm("unknown question"), false);
    console.log("Shared UI model: total passed: 9; total failed: 0");
}
main().catch(error => { console.error(error); process.exitCode = 1; });
