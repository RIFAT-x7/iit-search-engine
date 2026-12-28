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
    const accountMode = document.body.dataset.httpsAuth === "true";
    const managerRequest = (path, options) => accountMode ? window.IitAuth.request(path, options) : fetch(path, options);
    const choices = (collection.doc ? "TXT, PDF, DOCX or DOC" : collection.mixed ? "TXT, PDF or DOCX" : "TXT")
        + (collection.ocr ? ", PNG or JPEG" : "");
    const MAX_QUEUE_FILES = 25;
    const formatOrder = collection.ocr ? ["TXT", "PDF", "DOCX", "DOC", "PNG", "JPEG"] : ["TXT", "PDF", "DOCX", "DOC"];
    const limits = document.body.dataset.uploadLimits?.split(",").map(Number);
    const uploadLimits = limits?.length === formatOrder.length
        && limits.every(value => Number.isSafeInteger(value) && value > 0)
        ? new Map(formatOrder.map((name, index) => [name, limits[index]])) : new Map();

    function formatLimit(bytes) {
        return (bytes / (1024 * 1024)) + " MiB (" + bytes.toLocaleString("en-US") + " bytes)";
    }
    let token = null, unlocked = false, busy = false, generation = 0, controller = null;
    let names = [], inventoryReady = false, target = null, uncertain = false, pendingMutation = false;
    let actionButtons = [];
    let organization = null;
    let bijoySession = null;
    let bijoyDiscovering = false;
    let discoveryReservation = null;
    const GROUPS_PER_PAGE = 8;
    let groups = [], selectedGroups = new Set(), groupPage = 0;
    let selectionRevision = 0, previewSelection = null;
    let rememberedGroups = [], previewInFlight = false;
    let queue = [], batch = null;
    const queueList = byId("upload-queue"), queueSummary = byId("queue-summary");
    const cancelQueueButton = byId("cancel-queue");

    byId("manager-collection").textContent = collection.label;
    uploadFile.accept = collection.accept;
    replacementFile.accept = collection.accept;
    if (collection.mixed) {
        byId("upload-bijoy-option").hidden = false;
        byId("upload-label").textContent = "Choose documents";
    }
    if (collection.managed && uploadLimits.size) {
        const admitted = formatOrder.filter(format => supportedFormat("file." + format));
        const sizes = admitted.map(format => format + " " + formatLimit(uploadLimits.get(format)));
        byId("upload-formats").textContent = "Choose up to " + MAX_QUEUE_FILES + " files. Limits per file: "
            + sizes.join("; ") + (collection.ocr ? ". Scanned PDFs use offline OCR." : ". Original bytes are preserved.");
    }

    function supportedFormat(name) {
        const format = DocumentUi.format(name);
        return collection.managed && format && (format.label !== "DOC" || collection.doc)
            && (!format.image || collection.ocr)
            && (collection.mixed || format.label === "TXT") ? format : undefined;
    }

    function message(text, state = "initial") {
        status.textContent = text;
        status.dataset.state = state;
    }
    function controls() {
        access.hidden = accountMode || unlocked;
        workspace.hidden = !unlocked;
        workspace.setAttribute("aria-busy", String(busy));
        tokenInput.disabled = busy || !collection.managed;
        unlockButton.disabled = busy || !collection.managed;
        lockButton.hidden = accountMode || token === null;
        lockButton.textContent = unlocked ? "Lock administration" : "Cancel unlock";
        refreshButton.disabled = busy || !unlocked || batch !== null;
        const blocked = !collection.managed || busy || !unlocked || !inventoryReady || uncertain || bijoySession !== null || batch !== null;
        uploadControls.disabled = blocked;
        replaceControls.disabled = blocked;
        byId("organization-controls").disabled = blocked || !organization;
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
        byId("bijoy-cancel").disabled = pendingMutation || (batch?.multiple === true && busy);
        byId("bijoy-cancel").textContent = batch?.multiple ? "Skip this file" : "Cancel";
        for (const row of queueList.children) {
            for (const child of row.children) {
                if (child.dataset.queueRemove) { child.disabled = blocked; }
            }
        }
    }
    function clearFiles() {
        uploadFile.value = "";
        replacementFile.value = "";
        if (!batch) { byId("upload-selection").textContent = "No file selected."; }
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
        if (batch) {
            stopBatch(pendingMutation ? "Outcome uncertain" : "Cancelled",
                pendingMutation ? "Check the inventory after unlocking." : "Administration locked.");
        } else if (queue.some(entry => entry.state === "Queued")) {
            queue = [];
            renderQueue();
        }
        byId("upload-bijoy").checked = false;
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
        organization = null;
        byId("organization-panel").hidden = true;
        for (const id of ["organization-document", "manage-category", "document-category", "inventory-category",
            "category-summary", "organization-summary"]) { byId(id).replaceChildren(); }
        for (const id of ["category-label", "document-tags", "rename-target"]) { byId(id).value = ""; }
        actionButtons = [];
        inventoryReady = false;
        inventory.replaceChildren();
        count.textContent = "Inventory has not been loaded.";
        clearFiles();
        cancelReplacement();
        controls();
        message(uncertain ? text + " The last change needs checking after you unlock." : text);
        if (focus && !accountMode) { tokenInput.focus(); }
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
    class HttpFailure extends Error {
        constructor(code, candidateLimit = null, duplicate = false, reason = "") {
            super("Request rejected");
            this.code = code;
            this.candidateLimit = candidateLimit;
            this.duplicate = duplicate;
            this.reason = reason;
        }
    }
    function authorizationRejected(error) {
        return error instanceof HttpFailure && (error.code === 401 || error.code === 403);
    }
    function resourceMessage(error) {
        if (!(error instanceof HttpFailure)) { return ""; }
        const ocr = ocrMessage(error);
        if (ocr) { return ocr; }
        if (error.code === 400 && error.reason === "pdf-legacy-font") {
            return "The PDF contains legacy SutonnyMJ text. Export the source as a Unicode PDF.";
        }
        if (error.code === 400 && error.reason === "pdf-no-text") {
            return "The PDF has no meaningful machine-readable text. Export a searchable PDF from the source.";
        }
        if (error.code === 413) {
            if (error.reason === "upload-size") { return "The file exceeds the upload size limit for its format."; }
            if (error.reason === "extracted-text") { return "The extracted text is too large. Split the document and try again."; }
        }
        if (error.code === 503) {
            if (error.reason === "worker-timeout") { return "The DOC worker ran out of time. Try a smaller or simpler DOC file."; }
            if (error.reason === "parser-unavailable") { return "The text extractor could not read this document. Try saving a new copy."; }
        }
        return "";
    }

    function ocrMessage(error) {
        const messages = new Map([
            ["ocr-image", "Choose a valid PNG or JPEG whose extension matches the file."],
            ["ocr-empty", "No recognizable text on an OCR page. Try a clearer scan or searchable PDF."],
            ["ocr-limit", "OCR limit exceeded. Use a smaller image or split the PDF."],
            ["ocr-unavailable", "Offline OCR is unavailable. Configure Tesseract 5 and restart the server."],
            ["ocr-models", "Configure the English and Bengali OCR language models."],
            ["ocr-timeout", "OCR timed out. Use a smaller image or split the PDF."],
            ["ocr-busy", "Offline OCR is busy. Try again shortly."],
            ["ocr-failed", "Offline OCR failed. Check the engine and language models or try a new scan."]
        ]);
        return [400, 413, 503].includes(error.code) ? messages.get(error.reason) ?? "" : "";
    }
    function discoveryMessage(error) {
        if (error instanceof HttpFailure) {
            if (error.candidateLimit) {
                return "This document exceeds the limit of " + error.candidateLimit
                    + " eligible Bijoy groups. Choose a smaller document or split it into parts and review each part.";
            }
            if (error.code === 413 || error.code === 503) {
                return resourceMessage(error) || (error.code === 413 ? "A document or extraction limit was exceeded. Try a smaller file." : "Discovery is unavailable. Try again after checking the server.");
            }
            if (error.duplicate) { return "The filename conflicts with an existing document."; }
            if (error.code === 409) { return "Review is busy, expired or unavailable. Start a new review."; }
        }
        return "Discovery failed. Check the document and try again.";
    }
    async function send(method, filename, file) {
        const url = "/admin/documents" + (filename === undefined ? "?organization=1" : "?" + new URLSearchParams({ name: filename }));
        const options = { method, headers: { Authorization: "Bearer " + token }, signal: controller.signal,
            cache: "no-store", credentials: "omit", redirect: "error" };
        if (method === "POST" || method === "PUT") {
            options.headers["Content-Type"] = supportedFormat(filename).mime;
            options.body = file; // File/Blob bytes go directly to fetch, without text conversion.
        }
        const response = await managerRequest(url, options);
        if (!response.ok) { throw new HttpFailure(response.status, null, false, response.headers.get("X-Document-Rejection")); }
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
        organization = data.organization || null;
        renderOrganization();
        renderInventory();
        cancelReplacement();
        controls();
    }
    function renderInventory() {
        inventory.replaceChildren();
        actionButtons = [];
        const category = byId("inventory-category").value;
        const rows = new Map((organization?.rows || []).map(row => [row.name, row]));
        const categories = new Map((organization?.categories || []).map(item => [item.id, item.name]));
        const visible = category ? names.filter(name => rows.get(name)?.category === category) : names;
        count.textContent = visible.length + " managed document" + (visible.length === 1 ? "" : "s") + ". Sorted by filename.";
        byId("inventory-empty").hidden = visible.length !== 0;
        for (const name of visible) {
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
            const row = rows.get(name);
            if (row) {
                const details = document.createElement("p");
                details.textContent = categories.get(row.category) + (row.tags.length ? " · Tags: " + row.tags.join(", ") : "")
                    + (row.visibility === "READER_VISIBLE" ? " · Visible to readers"
                        : row.visibility === "ADMIN_ONLY" ? " · Administrators only" : "");
                item.appendChild(details);
            }
            inventory.appendChild(item);
        }
    }
    function choicesFor(id, options) {
        const select = byId(id), previous = select.value;
        select.replaceChildren();
        for (const [value, label] of options) {
            const option = document.createElement("option");
            option.value = value;
            option.textContent = label;
            select.appendChild(option);
        }
        select.value = options.some(([value]) => value === previous) ? previous : options[0]?.[0] || "";
    }
    function loadDocumentOrganization() {
        const row = organization?.rows.find(item => item.name === byId("organization-document").value);
        byId("document-category").value = row?.category || "uncategorized";
        byId("document-tags").value = row?.tags.join("\n") || "";
        byId("rename-target").value = row?.name || "";
        if (accountMode) {
            byId("document-visibility").value = row?.visibility === "READER_VISIBLE" ? "READER_VISIBLE" : "ADMIN_ONLY";
            byId("save-visibility").disabled = !row;
        }
    }
    function renderOrganization() {
        byId("organization-panel").hidden = !organization;
        if (!organization) { return; }
        if (accountMode) {
            const enabled = organization.visibilityEnabled === true;
            byId("visibility-panel").hidden = false;
            byId("enable-visibility").hidden = enabled;
            byId("visibility-editor").hidden = !enabled;
            byId("visibility-status").textContent = enabled
                ? "New uploads start as administrators only. Select a document to publish a visibility change."
                : "Back up the collection before publishing all existing documents to readers.";
        }
        const parts = counts => Object.entries(counts).map(([name, count]) => name + " " + count).join(", ");
        byId("organization-summary").textContent = organization.total + " documents · "
            + organization.originalBytes.toLocaleString("en-US") + " original bytes"
            + (organization.total ? " · Formats: " + parts(organization.formats) + " · Text sources: " + parts(organization.sources) : "");
        const summary = byId("category-summary");
        summary.replaceChildren();
        const categories = organization.categories.map(({ id, name, count }) => {
            const item = document.createElement("li");
            item.textContent = name + " (" + count + ")";
            summary.appendChild(item);
            return [id, name];
        });
        choicesFor("manage-category", categories.filter(([id]) => id !== "uncategorized"));
        choicesFor("document-category", categories);
        choicesFor("inventory-category", [["", "All categories"], ...categories]);
        choicesFor("organization-document", organization.rows.map(row => [row.name, row.name]));
        loadDocumentOrganization();
    }
    async function saveOrganization(action, fields, tags = []) {
        if (!canChange() || !organization) { return; }
        const body = new URLSearchParams({ action, ...fields });
        for (const tag of tags) { body.append("tag", tag); }
        const operation = begin("Saving collection organization…");
        pendingMutation = true;
        let confirmed = "";
        try {
            const response = await managerRequest("/admin/organization", { method: "POST",
                headers: { Authorization: "Bearer " + token }, body, cache: "no-store",
                credentials: "omit", redirect: "error", signal: controller.signal });
            if (operation.id !== generation) { return; }
            if (!response.ok) {
                if ([400, 404, 409, 413, 415].includes(response.status)) {
                    pendingMutation = false;
                    const feedback = await response.json();
                    if (operation.id === generation) { message(feedback.error || "Organization change rejected.", "error"); }
                    return;
                }
                throw new HttpFailure(response.status);
            }
            if ((await response.json()).status !== "saved") { throw new Error("Unconfirmed organization update"); }
            if (operation.id !== generation) { return; }
            pendingMutation = false;
            confirmed = action === "enable-visibility" ? "Reader access enabled for existing documents."
                : action === "set-visibility" ? "Document visibility published." : "Organization saved.";
            if (action === "create-category" || action === "rename-category") { byId("category-label").value = ""; }
            const data = await send("GET");
            if (operation.id !== generation) { return; }
            render(data);
            message(confirmed, "success");
        } catch (error) {
            if (operation.id === generation) { failure(error, pendingMutation, confirmed); }
        } finally {
            finish(operation);
        }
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
        if (authorizationRejected(error)) {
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
        const rejected = error instanceof HttpFailure && ([400, 404, 409, 413, 415, 422].includes(error.code) || ocrMessage(error));
        if (mutation && !rejected) {
            uncertain = true;
            inventoryReady = false;
            const resource = resourceMessage(error);
            message((resource ? resource + " " : "") + "The change's completion is uncertain. It was not retried. Refresh the inventory and check the affected document before another change.", "warning");
        } else if (mutation) {
            const explanations = { 400: "The server rejected the filename or document content. Check the selected " + choices + " file.",
                404: "The target document no longer exists. Refresh the inventory.",
                409: "The document or selection conflicts with the current collection. Refresh and try again.",
                413: "A server resource limit was exceeded. Check the file size, extraction limits and collection limits.",
                415: "The server rejected the media type. Choose a supported " + choices + " file.",
                422: "Selected text could not be converted. Discover the document again and change the selection." };
            if (error.code === 404 || error.code === 409) { inventoryReady = false; }
            message(resourceMessage(error) || explanations[error.code], "error");
        } else {
            inventoryReady = false;
            message("Inventory could not be loaded. Displayed names, if any, are from the last confirmed refresh. Try Refresh inventory.", "warning");
        }
    }
    async function refresh() {
        if (busy || !unlocked || batch) { return; }
        const operation = begin("Refreshing the managed collection…");
        try {
            const data = await send("GET");
            if (operation.id !== generation) { return; }
            render(data);
            message(uncertain ? "Inventory refreshed. Check document contents before acknowledging the uncertain change." : "Inventory refreshed.", uncertain ? "warning" : "success");
        } catch (error) { if (operation.id === generation) { failure(error); } }
        finally { finish(operation); }
    }
    function queueFileError(file) {
        const format = supportedFormat(file.name);
        if (!format) { return "Choose a supported " + choices + " file."; }
        const limit = uploadLimits.get(format.label);
        if (!limit) { return "Upload limits are unavailable. Reload the Document Manager."; }
        if (file.size > limit) { return "Choose a " + format.label + " file no larger than " + formatLimit(limit) + "."; }
        return "";
    }
    function validFile(file) {
        if (!file) { message("Choose one or more " + choices + " files first.", "error"); return false; }
        const reason = queueFileError(file);
        if (reason) { message(reason, "error"); }
        return !reason;
    }
    function canChange() { return collection.managed && unlocked && !busy && inventoryReady && !uncertain && bijoySession === null && !batch; }
    function setQueueState(entry, state, detail = "") {
        entry.state = state;
        entry.detail = detail;
        if (!["Queued", "Processing", "Review required"].includes(state)) { entry.file = null; }
    }

    function renderQueue() {
        queueList.hidden = queue.length === 0;
        queueList.replaceChildren();
        for (const entry of queue) {
            const row = document.createElement("li"), label = document.createElement("span");
            label.textContent = entry.name + " \u00b7 " + entry.size.toLocaleString() + " bytes \u2014 " + entry.state
                + (entry.detail ? ". " + entry.detail : "");
            row.appendChild(label);
            if (!batch && entry.state === "Queued") {
                const removeFile = document.createElement("button");
                removeFile.type = "button";
                removeFile.textContent = "Remove";
                removeFile.dataset.queueRemove = "true";
                removeFile.setAttribute("aria-label", "Remove " + entry.name + " from upload");
                removeFile.addEventListener("click", () => {
                    if (!canChange()) { return; }
                    queue = queue.filter(item => item !== entry);
                    uploadFile.value = "";
                    renderSelection();
                });
                row.appendChild(removeFile);
            }
            queueList.appendChild(row);
        }
        const pending = queue.filter(entry => ["Queued", "Processing", "Review required"].includes(entry.state)).length;
        const totals = ["Uploaded", "Failed", "Skipped", "Cancelled", "Outcome uncertain"]
            .map(state => [queue.filter(entry => entry.state === state).length, state.toLowerCase()])
            .filter(([count]) => count > 0).map(([count, state]) => count + " " + state);
        queueSummary.hidden = queue.length === 0 || queue.every(entry => entry.state === "Queued") && !batch;
        queueSummary.textContent = (queue.length - pending) + " of " + queue.length + " processed"
            + (totals.length ? " \u00b7 " + totals.join(", ") : "") + ".";
        cancelQueueButton.hidden = !batch || !queue.some(entry => entry.state === "Queued");
    }

    function renderSelection() {
        const count = queue.length;
        byId("upload-selection").textContent = count === 1
            ? queue[0].name + " \u00b7 " + queue[0].size.toLocaleString() + " bytes"
            : count ? count + " files selected." : "No file selected.";
        byId("upload-document").textContent = "Upload documents";
        renderQueue();
        controls();
    }

    function cancelRemaining() {
        for (const entry of queue) {
            if (entry.state === "Queued") { setQueueState(entry, "Cancelled"); }
        }
        renderQueue();
    }

    function stopBatch(state, detail) {
        if (!batch) { return; }
        const entry = batch.current;
        if (entry && ["Processing", "Review required"].includes(entry.state)) { setQueueState(entry, state, detail); }
        batch = null;
        cancelRemaining();
        uploadFile.value = "";
        byId("upload-selection").textContent = "No file selected.";
        byId("upload-document").textContent = "Upload documents";
        controls();
    }

    async function runQueue(active) {
        while (batch === active) {
            const entry = queue.find(item => item.state === "Queued");
            if (!entry || !inventoryReady || uncertain) {
                stopBatch("Cancelled");
                if (!entry && active.multiple && inventoryReady && !uncertain) {
                    const hasIssues = queue.some(item => item.state !== "Uploaded");
                    message("Upload queue finished. " + queueSummary.textContent, hasIssues ? "warning" : "success");
                }
                return;
            }
            active.current = entry;
            const reason = queueFileError(entry.file);
            if (reason) {
                setQueueState(entry, "Failed", reason);
                message(reason, "error");
                continue;
            }
            if (active.multiple && names.includes(entry.name)) {
                setQueueState(entry, "Skipped", "A document with this filename already exists.");
                continue;
            }
            setQueueState(entry, "Processing");
            renderQueue();
            if (active.review && ["DOC", "DOCX"].includes(supportedFormat(entry.name).label)) {
                await discoverBijoy(entry.name, entry.file, false, active);
                // A successful discovery hands continuation to the review actions.
                if (entry.state === "Review required") { return; }
            } else {
                await mutate("POST", entry.name, entry.file, active);
            }
            // A skip or save may have started continuation before the old preview settled.
            if (active.current !== entry) { return; }
            if (batch === active && entry.state === "Processing") {
                stopBatch("Cancelled");
            }
        }
    }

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
    function cancelBijoy(signal) {
        let cancellation;
        const operation = discoveryReservation;
        discoveryReservation = null;
        if (operation && (token || accountMode)) {
            cancellation = managerRequest("/admin/bijoy/discovery", { method: "DELETE", signal, headers: {
                Authorization: "Bearer " + token, "Content-Type": "application/x-www-form-urlencoded"
            }, body: "session=" + operation, cache: "no-store", credentials: "omit", redirect: "error" });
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
        if (id && (token || accountMode)) {
            cancellation = managerRequest("/admin/bijoy/session", { method: "DELETE", signal, headers: {
                Authorization: "Bearer " + token, "Content-Type": "application/x-www-form-urlencoded"
            }, body: "session=" + id, cache: "no-store", credentials: "omit", redirect: "error" });
        }
        if (cancellation) {
            return cancellation.catch(() => null);
        }
    }
    function reviewReleased(response) {
        if (response && (response.ok || response.status === 409)) { return true; }
        const rejection = new HttpFailure(response?.status);
        if (authorizationRejected(rejection)) { failure(rejection); }
        else {
            stopBatch("Cancelled");
            message("Review cancellation could not be verified. Check the server before starting another batch.", "warning");
        }
        return false;
    }
    async function discoverBijoy(name, file, replace, active = null) {
        bijoyDiscovering = true;
        byId("bijoy-description").textContent = name + " · " + supportedFormat(name).label
            + " · " + file.size.toLocaleString() + " bytes";
        byId("bijoy-panel").hidden = false;
        const operation = begin("Discovering candidate groups…");
        const credential = token;
        let reservation;
        try {
            // Read a late ticket even after locking so that its reservation can be released.
            const reserved = await managerRequest("/admin/bijoy/reservation", { method: "POST",
                headers: { Authorization: "Bearer " + credential }, cache: "no-store", credentials: "omit", redirect: "error" });
            if (!reserved.ok) { throw new HttpFailure(reserved.status); }
            const ticket = await reserved.json();
            if (!ticket || !/^[0-9a-f]{64}$/.test(ticket.operation)) { throw new Error("Invalid reservation"); }
            reservation = ticket.operation;
            if (operation.id !== generation) {
                managerRequest("/admin/bijoy/discovery", { method: "DELETE", headers: {
                    Authorization: "Bearer " + credential, "Content-Type": "application/x-www-form-urlencoded"
                }, body: "session=" + reservation, cache: "no-store", credentials: "omit", redirect: "error" }).catch(() => {});
                return;
            }
            discoveryReservation = reservation;
            const query = new URLSearchParams({ name, operation: replace ? "replace" : "add" });
            const response = await managerRequest("/admin/bijoy/discover?" + query, { method: "POST",
                headers: { Authorization: "Bearer " + token, "Content-Type": supportedFormat(name).mime,
                    "X-Bijoy-Operation": reservation },
                body: file, signal: controller.signal, cache: "no-store", credentials: "omit", redirect: "error" });
            if (!response.ok) {
                const expectedLimit = supportedFormat(name).label === "DOC" ? "256" : "512";
                const candidateLimit = response.status === 413
                    && response.headers.get("X-Bijoy-Candidate-Limit") === expectedLimit ? expectedLimit : null;
                const duplicate = response.status === 409 && response.headers.get("X-Document-Conflict") === "duplicate-filename";
                throw new HttpFailure(response.status, candidateLimit, duplicate, response.headers.get("X-Document-Rejection"));
            }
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
            if (active) {
                setQueueState(active.current, "Review required");
                renderQueue();
                byId("bijoy-heading").focus();
            }
        } catch (error) {
            if (operation.id === generation) {
                const cleanup = cancelBijoy(controller.signal);
                if (authorizationRejected(error)) {
                    stopBatch("Failed", "Authorization rejected.");
                    failure(error);
                } else {
                    const detail = discoveryMessage(error);
                    if (active) {
                        const recoverable = error instanceof HttpFailure && (error.duplicate || [400, 413, 415, 422].includes(error.code));
                        if (recoverable) { setQueueState(active.current, error.duplicate ? "Skipped" : "Failed", detail); }
                        else { stopBatch("Failed", detail); }
                        if (active.multiple && recoverable && cleanup) {
                            const cancelled = await cleanup;
                            if (operation.id !== generation) { return; }
                            if (!reviewReleased(cancelled)) { return; }
                        }
                    }
                    message(detail, "error");
                }
            }
        } finally {
            if (operation.id === generation) { bijoyDiscovering = false; }
            finish(operation);
        }
        if (operation.id === generation && bijoySession) { await bijoyAction("preview"); }
    }
    async function bijoyAction(action, canonical = true) {
        if (!bijoySession || busy || uncertain || !inventoryReady) { return; }
        const id = bijoySession;
        const active = batch;
        const entry = active?.current;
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
        let confirmed = "";
        if (action === "commit") {
            pendingMutation = true;
            byId("bijoy-cancel").disabled = true;
            bijoySession = null;
            if (entry) { setQueueState(entry, "Processing", "Saving reviewed document."); renderQueue(); }
        }
        try {
            const response = await managerRequest("/admin/bijoy/" + action, { method: "POST", headers: {
                Authorization: "Bearer " + token, "Content-Type": "application/x-www-form-urlencoded"
            }, body: body.toString(), signal: controller.signal, cache: "no-store", credentials: "omit", redirect: "error" });
            if (!response.ok) { throw new HttpFailure(response.status, null, false, response.headers.get("X-Document-Rejection")); }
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
                confirmed = "Document saved and searchable. Original bytes are preserved.";
                if (entry) { setQueueState(entry, "Uploaded"); renderQueue(); }
                cancelBijoy();
                clearFiles();
                inventoryReady = false;
                const inventoryData = await send("GET");
                if (operation.id !== generation) { return; }
                render(inventoryData);
                message(confirmed, "success");
            }
        } catch (error) {
            if (operation.id === generation) {
                if (action === "commit" || authorizationRejected(error)) {
                    cancelBijoy();
                    if (entry && !confirmed && authorizationRejected(error)) {
                        setQueueState(entry, "Failed", "Authorization rejected.");
                    }
                    failure(error, action === "commit", confirmed);
                    stopBatch(uncertain ? "Outcome uncertain" : "Failed",
                        uncertain ? "Check the inventory before attempting another upload." : status.textContent);
                }
                else {
                    const code = error instanceof HttpFailure ? error.code : 0;
                    if (code === 409) {
                        cancelBijoy();
                        stopBatch("Failed", "Review expired or is unavailable. Select the file again to retry.");
                    }
                    const errors = {
                        409: "Review has expired or is unavailable. Upload the document again.",
                        413: "Preview exceeds the permitted size. Review fewer groups or use a smaller document.",
                        422: "Selected text has unresolved conversion. Use Advanced review to change the selection."
                    };
                    message(resourceMessage(error) || errors[code] || "Preview unavailable or incomplete. Retry the preview or cancel the review.", "error");
                }
            }
        } finally {
            if (operation.id === generation) { previewInFlight = false; }
            finish(operation);
        }
        if (active && active === batch && entry.state === "Uploaded") { await runQueue(active); }
    }
    async function mutate(method, name, file, active = null) {
        if (!active && !canChange()) { return; }
        const entry = active?.current;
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
            if (entry) { setQueueState(entry, "Uploaded"); renderQueue(); }
            clearFiles();
            cancelReplacement();
            inventoryReady = false;
            const data = await send("GET");
            if (operation.id !== generation) { return; }
            render(data);
            message(confirmed, "success");
        } catch (error) {
            if (operation.id !== generation) { return; }
            if (entry && !confirmed && active.multiple && error instanceof HttpFailure && error.code === 409) {
                setQueueState(entry, "Skipped", "The filename conflicts with an existing document.");
                return;
            }
            if (entry && authorizationRejected(error) && !confirmed) { setQueueState(entry, "Failed", "Authorization rejected."); }
            failure(error, true, confirmed);
            if (entry && batch === active) {
                if (uncertain || confirmed || !inventoryReady) {
                    stopBatch(uncertain ? "Outcome uncertain" : "Failed", status.textContent);
                } else {
                    setQueueState(entry, "Failed", status.textContent);
                }
            }
        } finally { finish(operation); }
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
        const question = 'Delete "' + name + '"? It will be removed from the collection and search results.';
        const confirmed = globalThis.IitUi
            ? await IitUi.confirm(question, "Delete document")
            : window.confirm(question);
        if (!confirmed || !canChange() || !names.includes(name)) { return; }
        await mutate("DELETE", name);
    }
    byId("inventory-category").addEventListener("change", () => { renderInventory(); controls(); });
    byId("organization-document").addEventListener("change", loadDocumentOrganization);
    if (accountMode) {
        byId("enable-visibility").addEventListener("click", () => {
            if (canChange() && organization && !organization.visibilityEnabled
                    && window.confirm("Have you backed up this collection? Allow readers to access every current document?")) {
                return saveOrganization("enable-visibility", { confirm: "publish-existing" });
            }
        });
        byId("save-visibility").addEventListener("click", () => {
            const name = byId("organization-document").value;
            const visibility = byId("document-visibility").value;
            if (name && organization?.visibilityEnabled && ["READER_VISIBLE", "ADMIN_ONLY"].includes(visibility)) {
                return saveOrganization("set-visibility", { name, visibility });
            }
        });
    }
    byId("category-form").addEventListener("submit", event => {
        event.preventDefault();
        return saveOrganization("create-category", { label: byId("category-label").value });
    });
    byId("rename-category").addEventListener("click", () => saveOrganization("rename-category",
        { category: byId("manage-category").value, label: byId("category-label").value }));
    byId("delete-category").addEventListener("click", () => saveOrganization("delete-category",
        { category: byId("manage-category").value }));
    byId("organization-form").addEventListener("submit", event => {
        event.preventDefault();
        return saveOrganization("assign", { name: byId("organization-document").value,
            category: byId("document-category").value }, byId("document-tags").value.split(/\r?\n/).filter(tag => tag.trim()));
    });
    byId("rename-document").addEventListener("click", () => saveOrganization("rename-document",
        { name: byId("organization-document").value, target: byId("rename-target").value }));
    async function unlock(event) {
        event?.preventDefault();
        if (!collection.managed || busy || unlocked) { return; }
        if (!accountMode && !/^[A-Za-z0-9_-]{32,256}$/.test(tokenInput.value)) {
            tokenInput.value = "";
            message("Enter the configured 32–256 character administrator token using letters, digits, underscores or hyphens.", "error");
            return;
        }
        if (!accountMode) { token = tokenInput.value; }
        tokenInput.value = "";
        const operation = begin("Verifying administrator access…");
        try {
            const data = await send("GET");
            if (operation.id !== generation) { return; }
            unlocked = true;
            render(data);
            message(uncertain ? "Unlocked. Check the interrupted change before submitting another." : "Unlocked. Your managed collection is ready.", uncertain ? "warning" : "success");
        } catch (error) {
            if (operation.id === generation) {
                lock(accountMode ? "Unable to open the manager. Check your session and try again."
                    : "Unable to unlock. Check the token, server and exact local application address, then try again.");
            }
        } finally {
            finish(operation);
            if (operation.id === generation && unlocked) { refreshButton.focus(); }
        }
    }
    byId("unlock-form").addEventListener("submit", unlock);
    byId("upload-form").addEventListener("submit", async event => {
        event.preventDefault();
        if (!canChange()) { return; }
        const count = queue.filter(entry => entry.state === "Queued").length;
        if (!count) { validFile(null); return; }
        batch = { multiple: count > 1, review: byId("upload-bijoy").checked, current: null };
        cancelReplacement();
        controls();
        await runQueue(batch);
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
            if (batch?.multiple || pendingMutation || !unlocked) { return; }
            if (bijoyDiscovering || (bijoySession && busy)) {
                generation++;
                if (controller) { controller.abort(); }
                controller = null;
                bijoyDiscovering = false;
                busy = false;
                controls();
            }
            if (bijoySession || discoveryReservation) { cancelBijoy(); }
            if (input === uploadFile) {
                if (batch) { stopBatch("Cancelled"); }
                const files = input.files;
                queue = files.length <= MAX_QUEUE_FILES
                    ? Array.from(files, file => ({ file, name: file.name, size: file.size, state: "Queued", detail: "" }))
                    : [];
                if (files.length > MAX_QUEUE_FILES) {
                    input.value = "";
                    message("Choose at most " + MAX_QUEUE_FILES + " files at once. No files from that selection were queued.", "error");
                }
                renderSelection();
                return;
            }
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
    cancelQueueButton.addEventListener("click", () => {
        if (batch) { cancelRemaining(); }
    });
    byId("bijoy-cancel").addEventListener("click", async () => {
        if (pendingMutation) { return; }
        const active = batch;
        if (active?.multiple) {
            if (busy || !bijoySession) { return; }
            const operation = begin("Skipping the document\u2026");
            const response = await cancelBijoy(controller.signal);
            if (operation.id !== generation) { finish(operation); return; }
            const entry = active.current;
            setQueueState(entry, "Skipped", "Review cancelled.");
            const released = reviewReleased(response);
            finish(operation);
            if (released) { await runQueue(active); }
            return;
        }
        stopBatch("Cancelled");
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
    if (accountMode) { void unlock(); }
})();
