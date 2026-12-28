"use strict";

window.IitUi = (() => {
    function status(region, message, state) {
        region.textContent = message;
        region.dataset.state = state;
    }

    function notify(message) {
        let region = document.getElementById("workspace-notice");
        if (!region) {
            region = document.createElement("p");
            region.id = "workspace-notice";
            region.setAttribute("role", "status");
            region.className = "workspace-notice";
            document.body.append(region);
        }
        status(region, message, "ready");
        clearTimeout(notify.dismiss);
        notify.dismiss = setTimeout(() => { region.textContent = ""; }, 5000);
    }

    function confirm(message, action = "Continue") {
        const dialog = document.createElement("dialog");
        if (typeof dialog.showModal !== "function") { return Promise.resolve(window.confirm(message)); }
        if (document.querySelector("dialog.workspace-dialog[open]")) { return Promise.resolve(false); }
        const trigger = document.activeElement;
        dialog.className = "workspace-dialog";
        dialog.setAttribute("aria-labelledby", "workspace-dialog-title");
        dialog.setAttribute("aria-describedby", "workspace-dialog-detail");
        const title = document.createElement("h2");
        title.id = "workspace-dialog-title";
        title.textContent = "Confirm action";
        const detail = document.createElement("p");
        detail.id = "workspace-dialog-detail";
        detail.textContent = message;
        const form = document.createElement("form");
        form.method = "dialog";
        const cancel = document.createElement("button");
        cancel.value = "cancel";
        cancel.textContent = "Cancel";
        cancel.autofocus = true;
        const proceed = document.createElement("button");
        proceed.value = "proceed";
        proceed.textContent = action;
        proceed.className = "button-primary";
        form.append(cancel, proceed);
        dialog.append(title, detail, form);
        document.body.append(dialog);
        return new Promise(resolve => {
            dialog.addEventListener("close", () => {
                dialog.remove();
                if (trigger?.isConnected) { trigger.focus(); }
                resolve(dialog.returnValue === "proceed");
            }, { once: true });
            dialog.showModal();
        });
    }

    function navigation(identity) {
        const nav = document.querySelector(".workspace-nav");
        if (!nav) { return; }
        const search = nav.querySelector("[data-nav-search]");
        const manager = nav.querySelector("[data-nav-manager]");
        if (search) { search.hidden = !identity?.collectionAvailable; }
        if (manager) { manager.hidden = identity?.role !== "ADMINISTRATOR"; }
    }

    const nav = document.querySelector(".workspace-nav");
    if (nav && document.body.dataset.httpsAuth === "true") {
        nav.querySelector("[data-nav-search]")?.setAttribute("href", "/search.html");
        const brand = document.querySelector(".site-header .brand");
        brand?.setAttribute("href", "/search.html");
        const account = nav.querySelector("[data-nav-account]");
        if (account) { account.hidden = false; }
        const manager = nav.querySelector("[data-nav-manager]");
        if (manager) { manager.hidden = document.body.dataset.readerView === "true"; }
    } else if (nav && document.body.classList.contains("admin-page")) {
        const manager = nav.querySelector("[data-nav-manager]");
        if (manager) { manager.hidden = false; }
    }

    return Object.freeze({ status, notify, confirm, navigation });
})();
