/* Same-origin raw-file administration. Credentials live only inside this closure. */
(() => {
    "use strict";
    const byId = id => document.getElementById(id);
    const access = byId("access-panel"), workspace = byId("manager-workspace");
    const tokenInput = byId("admin-token"), unlockButton = byId("unlock-admin"), lockButton = byId("lock-admin");
    const status = byId("admin-status"), inventory = byId("document-inventory"), count = byId("inventory-count");
    const uploadFile = byId("upload-file"), replacementFile = byId("replacement-file");
    const uploadControls = byId("upload-controls"), replaceControls = byId("replace-controls");
    const refreshButton = byId("refresh-documents"), recovery = byId("recovery-panel"), acknowledge = byId("acknowledge-recovery");
    const replacementPanel = byId("replacement-panel"), targetLabel = byId("replacement-target");
    const collection = DocumentUi.mode(document.body.dataset.collectionMode);
    const choices = collection.doc ? "TXT, PDF, DOCX or DOC" : collection.mixed ? "TXT, PDF or DOCX" : "TXT";
    const MAX_BYTES = 1024 * 1024;
    let token = null, unlocked = false, busy = false, generation = 0, controller = null;
    let names = [], inventoryReady = false, target = null, uncertain = false, pendingMutation = false;
    let actionButtons = [];
    let bijoySession = null;
    let bijoyDiscovering = false;
    let discoveryReservation = null;
    const GROUPS_PER_PAGE = 8;
    let groups = [], selectedGroups = new Set(), groupPage = 0;
    let selectionRevision = 0, previewSelection = null;
    let rememberedGroups = [], previewInFlight = false;

    byId("manager-collection").textContent = collection.label;
    uploadFile.accept = collection.accept;
    replacementFile.accept = collection.accept;
    if (collection.mixed) {
        byId("upload-bijoy-option").hidden = false;
        byId("upload-label").textContent = "Choose a document";
        byId("upload-formats").textContent = "One " + choices + " file, up to 1 MiB (1,048,576 bytes). Original bytes are preserved.";
    }

    function supportedFormat(name) {
        const format = DocumentUi.format(name);
        return collection.managed && format && (format.label !== "DOC" || collection.doc)
            && (collection.mixed || format.label === "TXT") ? format : undefined;
    }

    function message(text, state = "initial") {
        status.textContent = text;
        status.dataset.state = state;
    }
    function controls() {
        access.hidden = unlocked;
        workspace.hidden = !unlocked;
        workspace.setAttribute("aria-busy", String(busy));
        tokenInput.disabled = busy || !collection.managed;
        unlockButton.disabled = busy || !collection.managed;
        lockButton.hidden = token === null;
        lockButton.textContent = unlocked ? "Lock administration" : "Cancel unlock";
        refreshButton.disabled = busy || !unlocked;
        const blocked = !collection.managed || busy || !unlocked || !inventoryReady || uncertain || bijoySession !== null;
        uploadControls.disabled = blocked;
        replaceControls.disabled = blocked;
        const reviewBlocked = busy || !bijoySession || uncertain || !inventoryReady;
        for (const checkbox of byId("bijoy-groups").querySelectorAll("input")) { checkbox.disabled = reviewBlocked; }
        for (const id of ["bijoy-mode", "bijoy-preview", "bijoy-select-all", "bijoy-clear-all"]) {
            byId(id).disabled = reviewBlocked;
        }
        const conversion = byId("bijoy-save-unchanged");
        conversion.hidden = groups.length === 0;
        conversion.textContent = selectedGroups.size ? "Review without conversion" : "Review with conversion";
        conversion.disabled = !bijoySession || uncertain || !inventoryReady || (busy && !previewInFlight);
        byId("bijoy-previous").disabled = reviewBlocked || groupPage === 0;
        byId("bijoy-next").disabled = reviewBlocked || (groupPage + 1) * GROUPS_PER_PAGE >= groups.length;
        byId("bijoy-group-preview").disabled = reviewBlocked || !pageGroups().some(group => selectedGroups.has(group.id));
        byId("bijoy-save").disabled = reviewBlocked || previewSelection === null || previewSelection !== selectedKey();
        for (const button of actionButtons) { button.disabled = blocked; }
        recovery.hidden = !uncertain;
        acknowledge.disabled = busy || !unlocked || !inventoryReady;
    }
    function clearFiles() {
        uploadFile.value = "";
        replacementFile.value = "";
        byId("upload-selection").textContent = "No file selected.";
        byId("replacement-selection").textContent = "No file selected.";
    }
    function cancelReplacement() {
        target = null;
        targetLabel.textContent = "";
        replacementFile.accept = collection.accept;
        replacementFile.value = "";
        byId("replacement-selection").textContent = "No file selected.";
        replacementPanel.hidden = true;
        byId("replacement-bijoy").checked = false;
        byId("replacement-bijoy-option").hidden = true;
    }
    function lock(text = "Administration locked. Enter the token to unlock again.", focus = true) {
        cancelBijoy();
        if (pendingMutation) { uncertain = true; }
        generation++;
        if (controller) { controller.abort(); }
        bijoyDiscovering = false;
        controller = null;
        token = null;
        tokenInput.value = "";
        unlocked = false;
        busy = false;
        pendingMutation = false;
        names = [];
        actionButtons = [];
        inventoryReady = false;
        inventory.replaceChildren();
        count.textContent = "Inventory has not been loaded.";
        clearFiles();
        cancelReplacement();
        controls();
        message(uncertain ? text + " The last change needs checking after you unlock." : text);
        if (focus) { tokenInput.focus(); }
    }
    function begin(text) {
        busy = true;
        controller = new AbortController();
        const id = ++generation;
        const timer = setTimeout(() => { if (id === generation) { controller.abort(); } }, 45000);
        controls();
        message(text, "loading");
        return { id, timer };
    }
    function finish(operation) {
        clearTimeout(operation.timer);
        if (operation.id !== generation) { return; }
        busy = false;
        controller = null;
        pendingMutation = false;
        controls();
    }
    class HttpFailure extends Error { constructor(code) { super("Request rejected"); this.code = code; } }
    async function send(method, filename, file) {
        const url = "/admin/documents" + (filename === undefined ? "" : "?" + new URLSearchParams({ name: filename }));
        const options = { method, headers: { Authorization: "Bearer " + token }, signal: controller.signal,
            cache: "no-store", credentials: "omit", redirect: "error" };
        if (method === "POST" || method === "PUT") {
            options.headers["Content-Type"] = supportedFormat(filename).mime;
            options.body = file; // File/Blob bytes go directly to fetch, without text conversion.
        }
        const response = await fetch(url, options);
        if (!response.ok) { throw new HttpFailure(response.status); }
        if (response.status !== (method === "POST" ? 201 : 200)
                || response.headers.get("Content-Type")?.split(";", 1)[0].trim().toLowerCase() !== "application/json") {
            throw new Error("Unexpected response");
        }
        const data = await response.json();
        if (method === "GET") {
            if (!data || !Array.isArray(data.documents) || data.documents.some(name => typeof name !== "string" || !name.trim())
                    || new Set(data.documents).size !== data.documents.length) { throw new Error("Invalid inventory"); }
        } else {
            const expected = method === "POST" ? "created" : method === "PUT" ? "replaced" : "deleted";
            if (!data || data.status !== expected || data.filename !== filename) { throw new Error("Unconfirmed operation"); }
        }
        return data;
    }
    function render(data) {
        names = data.documents.slice().sort();
        inventoryReady = true;
        inventory.replaceChildren();
        actionButtons = [];
        count.textContent = names.length + " managed document" + (names.length === 1 ? "" : "s") + ". Sorted by filename.";
        byId("inventory-empty").hidden = names.length !== 0;
        for (const name of names) {
            const item = document.createElement("li"), label = document.createElement("strong");
            label.className = "inventory-name";
            label.textContent = name;
            const actions = document.createElement("div");
            actions.className = "inventory-actions";
            const format = supportedFormat(name);
            if (format) {
                const badge = document.createElement("span");
                badge.className = "collection-badge";
                badge.textContent = format.label;
                actions.appendChild(badge);
            }
            const query = new URLSearchParams({ name });
            if (format?.label === "TXT") {
                actions.appendChild(documentLink(name, "View text", "/document/view?" + query));
            }
            actions.appendChild(documentLink(name, "Read text", "/reader.html?" + query));
            actions.appendChild(documentLink(name, "Download Original", "/document/download?" + query));
            for (const [text, handler] of [["Replace", () => selectReplacement(name)], ["Delete", () => remove(name)]]) {
                const button = document.createElement("button");
                button.type = "button";
                button.textContent = text;
                if (text === "Delete") { button.className = "delete-document"; }
                button.setAttribute("aria-label", text + " " + name);
                button.addEventListener("click", handler);
                actionButtons.push(button);
                actions.appendChild(button);
            }
            item.appendChild(label);
            item.appendChild(actions);
            inventory.appendChild(item);
        }
        cancelReplacement();
        controls();
    }
    function documentLink(name, label, href) {
        const link = document.createElement("a");
        link.textContent = label;
        link.href = href;
        link.target = "_blank";
        link.rel = "noopener";
        link.setAttribute("aria-label", label + " of " + name + " (new tab)");
        return link;
    }

    function failure(error, mutation = false, confirmed = "") {
        if (error instanceof HttpFailure && (error.code === 401 || error.code === 403)) {
            pendingMutation = false; // An authoritative authorization rejection performed no mutation.
            lock(confirmed ? confirmed + " Authorization was rejected; unlock again."
                : "Authorization was rejected. Check the token and local application address, then unlock again.");
            return;
        }
        if (confirmed) {
            inventoryReady = false;
            message(confirmed + " Inventory could not be refreshed. Use Refresh inventory before another change.", "warning");
            return;
        }
        const rejected = error instanceof HttpFailure && [400, 404, 409, 413, 415, 422].includes(error.code);
        if (mutation && !rejected) {
            uncertain = true;
            inventoryReady = false;
            message("The change's completion is uncertain. It was not retried. Refresh the inventory and check the affected document before another change.", "warning");
        } else if (mutation) {
            const explanations = { 400: "The server rejected the filename or document content. Check the selected " + choices + " file.",
                404: "The target document no longer exists. Refresh the inventory.",
                409: "The document or selection conflicts with the current collection. Refresh and try again.",
                413: "A server resource limit was exceeded. Check the file size, extraction limits and collection limits.",
                415: "The server rejected the media type. Choose a supported " + choices + " file.",
                422: "Selected text could not be converted. Discover the document again and change the selection." };
            if (error.code === 404 || error.code === 409) { inventoryReady = false; }
            message(explanations[error.code], "error");
        } else {
            inventoryReady = false;
            message("Inventory could not be loaded. Displayed names, if any, are from the last confirmed refresh. Try Refresh inventory.", "warning");
        }
    }
    async function refresh() {
        if (busy || !unlocked) { return; }
        const operation = begin("Refreshing the managed collection…");
        try {
            const data = await send("GET");
            if (operation.id !== generation) { return; }
            render(data);
            message(uncertain ? "Inventory refreshed. Check document contents before acknowledging the uncertain change." : "Inventory refreshed.", uncertain ? "warning" : "success");
        } catch (error) { if (operation.id === generation) { failure(error); } }
        finally { finish(operation); }
    }
    function validFile(file) {
        if (!file) { message("Choose one " + choices + " file first.", "error"); return false; }
        if (!supportedFormat(file.name)) { message("Choose a supported " + choices + " file.", "error"); return false; }
        if (file.size > MAX_BYTES) { message("Choose a file no larger than 1 MiB (1,048,576 bytes).", "error"); return false; }
        return true;
    }
    function canChange() { return collection.managed && unlocked && !busy && inventoryReady && !uncertain && bijoySession === null; }
    function selectedIds() { return [...selectedGroups].sort((left, right) => left - right); }
    function selectedKey() { return selectedIds().join(","); }
    function pageGroups() {
        return groups.slice(groupPage * GROUPS_PER_PAGE, (groupPage + 1) * GROUPS_PER_PAGE);
    }
    function selectionChanged() {
        selectionRevision++;
        previewSelection = null;
        byId("bijoy-canonical").textContent = "";
        byId("bijoy-output").replaceChildren();
        byId("bijoy-count").textContent = selectedGroups.size + " of " + groups.length + " selected";
        controls();
    }
    function selectGroups(ids) {
        const before = selectedKey();
        selectedGroups = new Set(ids);
        if (selectedKey() !== before) {
            selectionChanged();
            message("Selection changed. Refresh the searchable preview before saving.");
        }
    }
    function setAdvanced(advanced) {
        byId("bijoy-advanced").hidden = !advanced;
        byId("bijoy-mode").setAttribute("aria-expanded", String(advanced));
        byId("bijoy-mode").textContent = advanced ? "Simple review" : "Advanced review";
        renderGroupPage();
    }
    function renderGroupPage() {
        const container = byId("bijoy-groups");
        container.replaceChildren();
        byId("bijoy-output").replaceChildren();
        byId("bijoy-page").textContent = groups.length
            ? "Page " + (groupPage + 1) + " of " + Math.ceil(groups.length / GROUPS_PER_PAGE) : "No eligible groups";
        if (!byId("bijoy-advanced").hidden) {
            for (const group of pageGroups()) {
                const card = document.createElement("div"), checkbox = document.createElement("input");
                const label = document.createElement("label"), details = document.createElement("details");
                const summary = document.createElement("summary"), excerpt = document.createElement("pre");
                card.className = "bijoy-candidate";
                checkbox.type = "checkbox";
                checkbox.checked = selectedGroups.has(group.id);
                checkbox.id = "bijoy-group-" + group.id;
                label.setAttribute("for", checkbox.id);
                label.textContent = "Select group " + (group.id + 1);
                summary.textContent = "Show candidate text";
                excerpt.className = "bijoy-text";
                excerpt.textContent = group.text + (group.truncated ? "..." : "");
                details.append(summary, excerpt);
                checkbox.addEventListener("change", () => {
                    if (selectedGroups.has(group.id) === checkbox.checked) { return; }
                    if (checkbox.checked) { selectedGroups.add(group.id); }
                    else { selectedGroups.delete(group.id); }
                    selectionChanged();
                    message("Selection changed. Refresh the searchable preview before saving.");
                });
                card.append(checkbox, label, details);
                container.appendChild(card);
            }
        }
        controls();
    }
    function cancelBijoy() {
        const operation = discoveryReservation;
        discoveryReservation = null;
        if (operation && token) {
            fetch("/admin/bijoy/discovery", { method: "DELETE", headers: {
                Authorization: "Bearer " + token, "Content-Type": "application/x-www-form-urlencoded"
            }, body: "session=" + operation, cache: "no-store", credentials: "omit", redirect: "error" }).catch(() => {});
        }
        const id = bijoySession;
        bijoySession = null;
        byId("bijoy-panel").hidden = true;
        groups = [];
        selectedGroups.clear();
        rememberedGroups = [];
        previewInFlight = false;
        groupPage = 0;
        setAdvanced(false);
        selectionChanged();
        if (id && token) {
            fetch("/admin/bijoy/session", { method: "DELETE", headers: {
                Authorization: "Bearer " + token, "Content-Type": "application/x-www-form-urlencoded"
            }, body: "session=" + id, cache: "no-store", credentials: "omit", redirect: "error" }).catch(() => {});
        }
    }
    async function discoverBijoy(name, file, replace) {
        bijoyDiscovering = true;
        byId("bijoy-description").textContent = name + " · " + supportedFormat(name).label
            + " · " + file.size.toLocaleString() + " bytes";
        byId("bijoy-panel").hidden = false;
        const operation = begin("Discovering candidate groups…");
        const credential = token;
        let reservation;
        try {
            const reserved = await fetch("/admin/bijoy/reservation", { method: "POST",
                headers: { Authorization: "Bearer " + credential }, cache: "no-store", credentials: "omit", redirect: "error" });
            if (!reserved.ok) { throw new HttpFailure(reserved.status); }
            const ticket = await reserved.json();
            if (!ticket || !/^[0-9a-f]{64}$/.test(ticket.operation)) { throw new Error("Invalid reservation"); }
            reservation = ticket.operation;
            if (operation.id !== generation) {
                fetch("/admin/bijoy/discovery", { method: "DELETE", headers: {
                    Authorization: "Bearer " + credential, "Content-Type": "application/x-www-form-urlencoded"
                }, body: "session=" + reservation, cache: "no-store", credentials: "omit", redirect: "error" }).catch(() => {});
                return;
            }
            discoveryReservation = reservation;
            const query = new URLSearchParams({ name, operation: replace ? "replace" : "add" });
            const response = await fetch("/admin/bijoy/discover?" + query, { method: "POST",
                headers: { Authorization: "Bearer " + token, "Content-Type": supportedFormat(name).mime,
                    "X-Bijoy-Operation": reservation },
                body: file, signal: controller.signal, cache: "no-store", credentials: "omit", redirect: "error" });
            if (!response.ok) { throw new HttpFailure(response.status); }
            const data = await response.json();
            if (operation.id !== generation) { return; }
            if (!data || !/^[0-9a-f]{64}$/.test(data.session) || !Array.isArray(data.groups)) { throw new Error("Invalid discovery"); }
            bijoySession = data.session;
            discoveryReservation = null;
            for (const [index, group] of data.groups.entries()) {
                if (!group || group.id !== index || typeof group.text !== "string") { throw new Error("Invalid group"); }
            }
            groups = data.groups;
            selectedGroups = new Set(groups.map(group => group.id));
            groupPage = 0;
            setAdvanced(false);
            selectionChanged();
        } catch (error) {
            if (operation.id === generation) { cancelBijoy(); message("Discovery failed. Check the document and try again.", "error"); }
        } finally {
            if (operation.id === generation) { bijoyDiscovering = false; }
            finish(operation);
        }
        if (operation.id === generation && bijoySession) { await bijoyAction("preview"); }
    }
    async function bijoyAction(action, canonical = true) {
        if (!bijoySession || busy || uncertain || !inventoryReady) { return; }
        const id = bijoySession;
        const revision = selectionRevision, key = selectedKey();
        const selection = selectedIds();
        const body = new URLSearchParams({ session: id });
        if (action === "commit") {
            if (previewSelection === null || previewSelection !== key) { return; }
            const question = selection.length ? "Save with the reviewed conversion?" : "Save this document without Bijoy conversion?";
            if (!window.confirm(question + " Original bytes are preserved.")) { return; }
        } else if (canonical) {
            body.append("view", "canonical");
            previewSelection = null;
            byId("bijoy-canonical").textContent = "";
        } else {
            byId("bijoy-output").replaceChildren();
        }
        const visible = new Set(pageGroups().map(group => group.id));
        const requested = canonical ? selection : selection.filter(group => visible.has(group));
        if (!canonical && !requested.length) { return; }
        for (const group of requested) { body.append("group", group); }
        previewInFlight = action === "preview";
        const operation = begin(action === "commit" ? "Saving document…" : "Preparing preview…");
        if (action === "commit") { pendingMutation = true; bijoySession = null; }
        try {
            const response = await fetch("/admin/bijoy/" + action, { method: "POST", headers: {
                Authorization: "Bearer " + token, "Content-Type": "application/x-www-form-urlencoded"
            }, body: body.toString(), signal: controller.signal, cache: "no-store", credentials: "omit", redirect: "error" });
            if (!response.ok) { throw new HttpFailure(response.status); }
            const data = await response.json();
            if (operation.id !== generation || revision !== selectionRevision || key !== selectedKey()) { return; }
            if (action === "preview" && bijoySession !== id) { return; }
            if (action === "preview" && canonical) {
                if (!data || data.complete !== true || typeof data.text !== "string"
                        || typeof data.previewId !== "string"
                        || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(data.previewId)) { throw new Error("Invalid searchable preview"); }
                byId("bijoy-canonical").textContent = data.text;
                previewSelection = key;
                message(selection.length ? "Review the searchable text, then confirm and save."
                    : "Review the searchable text, then confirm ordinary ingestion without conversion.", "success");
            } else if (action === "preview") {
                if (!data || !Array.isArray(data.groups) || data.groups.length !== requested.length
                        || !data.groups.every((group, index) => group && group.id === requested[index]
                            && typeof group.original === "string" && typeof group.converted === "string")) {
                    throw new Error("Invalid group preview");
                }
                const output = byId("bijoy-output");
                output.replaceChildren();
                for (const group of data.groups) {
                    const heading = document.createElement("h3"), original = document.createElement("pre"), converted = document.createElement("pre");
                    heading.textContent = "Group " + (group.id + 1);
                    original.className = "bijoy-text bijoy-original";
                    converted.className = "bijoy-text bijoy-converted";
                    original.textContent = "Original: " + group.original;
                    converted.textContent = "Converted: " + group.converted;
                    output.append(heading, original, converted);
                }
                message("Group previews are ready. Review the searchable text before saving.", "success");
            } else {
                if (data.status !== "committed") { throw new Error("Unconfirmed commit"); }
                pendingMutation = false;
                cancelBijoy();
                clearFiles();
                inventoryReady = false;
                const inventoryData = await send("GET");
                if (operation.id !== generation) { return; }
                render(inventoryData);
                message("Document saved and searchable. Original bytes are preserved.", "success");
            }
        } catch (error) {
            if (operation.id === generation) {
                if (action === "commit") { cancelBijoy(); failure(error, true); }
                else {
                    const code = error instanceof HttpFailure ? error.code : 0;
                    if (code === 409) { cancelBijoy(); }
                    const errors = {
                        409: "Review has expired or is unavailable. Upload the document again.",
                        413: "Preview exceeds the permitted size. Review fewer groups or use a smaller document.",
                        422: "Selected text has unresolved conversion. Use Advanced review to change the selection."
                    };
                    message(errors[code] || "Preview unavailable or incomplete. Retry the preview or cancel the review.", "error");
                }
            }
        } finally {
            if (operation.id === generation) { previewInFlight = false; }
            finish(operation);
        }
    }
    async function mutate(method, name, file) {
        if (!canChange()) { return; }
        const operation = begin("Updating the collection and search index…");
        pendingMutation = true;
        let confirmed = "";
        try {
            await send(method, name, file);
            if (operation.id !== generation) { return; }
            pendingMutation = false;
            confirmed = method === "POST" ? "Document uploaded. It is now searchable."
                : method === "PUT" ? "Document replaced. Search now reflects the replacement contents."
                    : "Document deleted. It is no longer searchable.";
            clearFiles();
            cancelReplacement();
            inventoryReady = false;
            const data = await send("GET");
            if (operation.id !== generation) { return; }
            render(data);
            message(confirmed, "success");
        } catch (error) { if (operation.id === generation) { failure(error, true, confirmed); } }
        finally { finish(operation); }
    }
    function selectReplacement(name) {
        const format = supportedFormat(name);
        if (!canChange() || !names.includes(name) || !format) { return; }
        cancelReplacement();
        replacementFile.accept = format.accept;
        byId("replacement-label").textContent = "Choose replacement " + format.label + " file";
        target = name;
        byId("replacement-bijoy-option").hidden = !["DOC", "DOCX"].includes(format.label);
        targetLabel.textContent = name;
        replacementPanel.hidden = false;
        byId("replacement-heading").focus();
    }
    async function remove(name) {
        if (!canChange() || !names.includes(name)) { return; }
        if (!window.confirm('Delete "' + name + '"? It will be removed from the collection and search results.')) { return; }
        await mutate("DELETE", name);
    }
    byId("unlock-form").addEventListener("submit", async event => {
        event.preventDefault();
        if (!collection.managed || busy || unlocked) { return; }
        if (!/^[A-Za-z0-9_-]{32,256}$/.test(tokenInput.value)) {
            tokenInput.value = "";
            message("Enter the configured 32–256 character administrator token using letters, digits, underscores or hyphens.", "error");
            return;
        }
        token = tokenInput.value;
        tokenInput.value = "";
        const operation = begin("Verifying administrator access…");
        try {
            const data = await send("GET");
            if (operation.id !== generation) { return; }
            unlocked = true;
            render(data);
            message(uncertain ? "Unlocked. Check the interrupted change before submitting another." : "Unlocked. Your managed collection is ready.", uncertain ? "warning" : "success");
        } catch (error) {
            if (operation.id === generation) { lock("Unable to unlock. Check the token, server and exact local application address, then try again."); }
        } finally {
            finish(operation);
            if (operation.id === generation && unlocked) { refreshButton.focus(); }
        }
    });
    byId("upload-form").addEventListener("submit", async event => {
        event.preventDefault();
        if (!canChange()) { return; }
        const file = uploadFile.files[0];
        if (validFile(file)) {
            if (byId("upload-bijoy").checked && ["DOC", "DOCX"].includes(supportedFormat(file.name).label)) { await discoverBijoy(file.name, file, false); }
            else { await mutate("POST", file.name, file); }
        }
    });
    byId("replace-form").addEventListener("submit", async event => {
        event.preventDefault();
        if (!canChange() || !target || !names.includes(target)) { return; }
        const file = replacementFile.files[0];
        if (!validFile(file)) { return; }
        if (supportedFormat(file.name) !== supportedFormat(target)) {
            message("Choose a replacement with the same format as the managed document.", "error");
            return;
        }
        if (window.confirm('Replace the contents of "' + target + '" using "' + file.name + '"? The managed filename stays the same.')) {
            if (byId("replacement-bijoy").checked && ["DOC", "DOCX"].includes(supportedFormat(target).label)) { await discoverBijoy(target, file, true); }
            else { await mutate("PUT", target, file); }
        }
    });
    for (const [input, label] of [[uploadFile, "upload-selection"], [replacementFile, "replacement-selection"]]) {
        input.addEventListener("change", () => {
            if (bijoyDiscovering || (bijoySession && busy)) {
                generation++;
                if (controller) { controller.abort(); }
                controller = null;
                bijoyDiscovering = false;
                busy = false;
                controls();
            }
            if (bijoySession || discoveryReservation) { cancelBijoy(); }
            const file = input.files[0];
            byId(label).textContent = file ? file.name + " · " + file.size.toLocaleString() + " bytes" : "No file selected.";
        });
    }
    refreshButton.addEventListener("click", refresh);
    byId("bijoy-select-all").addEventListener("click", () => {
        selectGroups(groups.map(group => group.id));
        renderGroupPage();
    });
    byId("bijoy-clear-all").addEventListener("click", () => {
        selectGroups([]);
        renderGroupPage();
    });
    for (const [id, direction] of [["bijoy-previous", -1], ["bijoy-next", 1]]) {
        byId(id).addEventListener("click", () => {
            groupPage += direction;
            renderGroupPage();
        });
    }
    byId("bijoy-mode").addEventListener("click", () => {
        const advanced = byId("bijoy-advanced").hidden;
        setAdvanced(advanced);
        if (!advanced && previewSelection === null) { return bijoyAction("preview"); }
    });
    byId("bijoy-preview").addEventListener("click", () => bijoyAction("preview"));
    byId("bijoy-group-preview").addEventListener("click", () => bijoyAction("preview", false));
    byId("bijoy-save").addEventListener("click", () => bijoyAction("commit"));
    byId("bijoy-save-unchanged").addEventListener("click", () => {
        if (!bijoySession || !groups.length || uncertain || !inventoryReady || (busy && !previewInFlight)) { return; }
        if (busy) {
            generation++;
            controller.abort();
            controller = null;
            busy = false;
            previewInFlight = false;
        }
        if (selectedGroups.size) {
            rememberedGroups = selectedIds();
            selectGroups([]);
        } else {
            selectGroups(rememberedGroups.length ? rememberedGroups : groups.map(group => group.id));
        }
        setAdvanced(false);
        return bijoyAction("preview");
    });
    byId("bijoy-cancel").addEventListener("click", () => {
        if (pendingMutation) { uncertain = true; inventoryReady = false; }
        pendingMutation = false;
        bijoyDiscovering = false;
        generation++;
        if (controller) { controller.abort(); }
        controller = null;
        busy = false;
        cancelBijoy();
        controls();
        message("Document selection cancelled.");
    });
    lockButton.addEventListener("click", () => lock());
    byId("cancel-replacement").addEventListener("click", () => { if (!busy) { cancelReplacement(); refreshButton.focus(); } });
    acknowledge.addEventListener("click", () => {
        if (busy || !inventoryReady || !unlocked) { return; }
        uncertain = false;
        controls();
        message("Collection check acknowledged. No success or rollback was inferred for the earlier request.");
        refreshButton.focus();
    });
    window.addEventListener("pagehide", () => lock("Administration locked after leaving the page.", false));
    lock(collection.managed ? "Unlock to manage this server's document collection."
        : "Administration is unavailable because the server mode could not be verified.", false);
})();
