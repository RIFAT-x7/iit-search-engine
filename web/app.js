const collectionRequest = (path, options) => globalThis.IitAuth?.request(path, options) ?? fetch(path, options);

const form = document.getElementById("search-form");
const queryInput = document.getElementById("query");
const submitButton = form.querySelector('button[type="submit"]');
const statusMessage = document.getElementById("search-status");
const resultList = document.getElementById("result-list");
const modeInputs = form.querySelectorAll('input[name="mode"]');
const keywordLimit = document.getElementById("keyword-limit");
const searchCategory = document.getElementById("search-category");
const rawQuery = document.getElementById("raw-query");
const advancedSearch = document.getElementById("advanced-search");
const groupList = document.getElementById("advanced-groups");
const addOrGroup = document.getElementById("add-or-group");
const expressionPreview = document.getElementById("advanced-preview");
const validationMessage = document.getElementById("advanced-validation");
// Words within a group use AND; complete groups use OR. Keep raw input while editing.
let groups = [[""]];
let wordInputs = [];
// Same twelve stop words as TextProcessor; NOT is also reserved by the Boolean parser.
const reservedWords = ["a", "an", "the", "and", "or", "is", "are", "of", "to", "in", "for", "with", "not"];
let latestRequestId = 0;
let activeRequest = null;

const collection = DocumentUi.mode(document.body.dataset.collectionMode);
document.getElementById("active-collection").textContent = collection.label;
document.getElementById("manage-documents").hidden = !collection.managed || document.body.dataset.readerView === "true";

function selectedMode() {
    return form.querySelector('input[name="mode"]:checked').value;
}

function showStatus(message, state) {
    if (globalThis.IitUi) {
        IitUi.status(statusMessage, message, state);
        return;
    }
    statusMessage.textContent = message;
    statusMessage.setAttribute("data-state", state);
}

function isRanked(mode) {
    return mode === "keyword" || HighlightPresentation.usesMatchedTerms(mode);
}

async function loadPreview(container, filename, query, mode, requestId, signal, matchedTerms) {
    try {
        const response = await collectionRequest("/document/text?" + new URLSearchParams({ name: filename }), { signal });
        const text = await DocumentUi.canonicalText(response);
        if (requestId !== latestRequestId || signal.aborted) { return; }
        const matches = HighlightPresentation.usesMatchedTerms(mode)
            ? HighlightPresentation.matchedTermRanges(text, matchedTerms)
            : HighlightPresentation.ranges(text, query, mode, DocumentUi.extractionSource(response) === "mixed"
                || DocumentUi.extractionSource(response) === "ocr");
        const excerpt = HighlightPresentation.snippet(text, matches);
        if (!excerpt) {
            container.textContent = text.length ? "Preview unavailable." : "Empty document.";
            container.setAttribute("data-state", text.length ? "unavailable" : "empty");
            return;
        }
        HighlightPresentation.render(container, excerpt.text, excerpt.ranges, excerpt.leading, excerpt.trailing);
        container.setAttribute("data-state", "ready");
    } catch (error) {
        if (requestId === latestRequestId && !signal.aborted) {
            container.textContent = "Preview unavailable.";
            container.setAttribute("data-state", "unavailable");
        }
    }
}

function updatePreview() {
    const expressions = [];
    let firstInvalid = null;
    let message = "";
    for (let g = 0; g < groups.length; g++) {
        const words = [];
        for (let w = 0; w < groups[g].length; w++) {
            const word = groups[g][w].trim();
            const tokens = HighlightPresentation.tokens(word);
            let reason = "";
            if (word === "") {
                reason = "Enter a searchable word.";
            } else if (!tokens || tokens.length !== 1 || tokens[0].start !== 0
                    || tokens[0].end !== word.length || /[()\[\]{}"'*?&|]/u.test(word)) {
                // Deliberately stricter than raw API punctuation normalization: never alter an operand.
                reason = "Use one Unicode word without spaces or punctuation.";
            } else if (reservedWords.includes(tokens[0].term)) {
                reason = "Stop words and AND, OR, NOT cannot be search words.";
            }
            wordInputs[g][w].setAttribute("aria-invalid", reason ? "true" : "false");
            if (reason && !firstInvalid) {
                firstInvalid = wordInputs[g][w];
                message = "Group " + (g + 1) + ", word " + (w + 1) + ": " + reason;
            }
            words.push(word);
        }
        expressions.push(words.join(" AND "));
    }
    const query = firstInvalid ? "" : expressions.join(" OR ");
    expressionPreview.textContent = firstInvalid ? "Incomplete or invalid expression. Check the word fields." : query;
    validationMessage.textContent = message;
    return { query, firstInvalid };
}

function actionButton(text, label, disabled, action) {
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = text;
    button.className = text.startsWith("Remove") ? "button-remove" : "button-secondary";
    button.setAttribute("aria-label", label);
    button.disabled = disabled;
    button.addEventListener("click", action);
    return button;
}

function renderGroups(addedField = null) {
    groupList.replaceChildren();
    wordInputs = [];
    for (let g = 0; g < groups.length; g++) {
        if (g > 0) {
            const or = document.createElement("p");
            or.className = "logical-operator";
            or.textContent = "OR";
            groupList.appendChild(or);
        }
        const group = document.createElement("fieldset");
        group.className = "advanced-group";
        if (addedField && addedField.group === g && addedField.word === 0) {
            group.className += " is-entering";
        }
        const legend = document.createElement("legend");
        legend.textContent = "Group " + (g + 1);
        group.appendChild(legend);
        const heading = document.createElement("div");
        heading.className = "group-heading";
        const explanation = document.createElement("p");
        explanation.textContent = "All words must match";
        heading.appendChild(explanation);
        const removeGroup = actionButton("Remove Group", "Remove group " + (g + 1), groups.length === 1, () => {
            if (groups.length === 1) { return; }
            groups = groups.filter((words, index) => index !== g);
            builderChanged(Math.min(g, groups.length - 1), 0);
        });
        removeGroup.setAttribute("title", groups.length === 1 ? "Keep at least one group." : "Remove group " + (g + 1));
        heading.appendChild(removeGroup);
        group.appendChild(heading);
        const words = document.createElement("div");
        words.className = "advanced-words";
        wordInputs.push([]);
        for (let w = 0; w < groups[g].length; w++) {
            const row = document.createElement("div");
            row.className = "advanced-word";
            if (addedField && addedField.group === g && addedField.word === w && w > 0) {
                row.className += " is-entering";
            }
            const label = document.createElement("label");
            const input = document.createElement("input");
            input.type = "text";
            input.id = "group-" + (g + 1) + "-word-" + (w + 1);
            input.value = groups[g][w];
            input.setAttribute("aria-describedby", "advanced-help advanced-validation");
            label.htmlFor = input.id;
            label.textContent = "Group " + (g + 1) + ", word " + (w + 1);
            input.addEventListener("input", () => {
                groups[g][w] = input.value;
                clearSearch();
                updatePreview();
            });
            row.appendChild(label);
            row.appendChild(input);
            wordInputs[g].push(input);
            const removeLabel = "Remove word " + (w + 1) + " from group " + (g + 1);
            const removeWord = actionButton("×", removeLabel,
                groups[g].length === 1, () => {
                    if (groups[g].length === 1) { return; }
                    groups[g] = groups[g].filter((word, index) => index !== w);
                    builderChanged(g, Math.min(w, groups[g].length - 1));
                });
            removeWord.className = "button-remove word-remove";
            removeWord.setAttribute("title", groups[g].length === 1 ? "Keep at least one word in each group." : removeLabel);
            row.appendChild(removeWord);
            if (w > 0) {
                const and = document.createElement("span");
                and.className = "word-operator";
                and.textContent = "AND";
                and.setAttribute("aria-hidden", "true");
                row.appendChild(and);
            }
            words.appendChild(row);
        }
        group.appendChild(words);
        const footer = document.createElement("div");
        footer.className = "group-footer";
        footer.appendChild(actionButton("Add AND Word", "Add AND Word to group " + (g + 1), false, () => {
            groups[g].push("");
            builderChanged(g, groups[g].length - 1, true);
        }));
        group.appendChild(footer);
        groupList.appendChild(group);
    }
    updatePreview();
}

function builderChanged(group, word, addition = false) {
    clearSearch();
    // Only the new field/group enters; existing fields never replay an entrance animation.
    renderGroups(addition ? { group, word } : null);
    wordInputs[group][word].focus();
}

addOrGroup.addEventListener("click", () => {
    groups.push([""]);
    builderChanged(groups.length - 1, 0, true);
});

function updateMode() {
    clearSearch();
    const advanced = selectedMode() === "boolean";
    rawQuery.hidden = advanced;
    queryInput.disabled = advanced;
    advancedSearch.hidden = !advanced;
    advancedSearch.disabled = !advanced;
    if (advanced) { updatePreview(); }
}

function clearSearch() {
    // Ignore even a late response whose cancellation has not completed yet.
    latestRequestId++;
    if (activeRequest) {
        activeRequest.abort();
        activeRequest = null;
    }
    resultList.replaceChildren();
    showStatus("", "initial");
    resultList.setAttribute("aria-busy", "false");
    submitButton.disabled = false;
    keywordLimit.disabled = !isRanked(selectedMode());
}

for (const input of modeInputs) {
    input.addEventListener("change", updateMode);
}
keywordLimit.addEventListener("change", clearSearch);
if (searchCategory && (collection.managed || document.body.dataset.collectionMode === "lan-read")) {
    searchCategory.addEventListener("change", clearSearch);
    document.getElementById("category-controls").hidden = false;
    void (async () => {
        try {
            const response = await collectionRequest("/categories", { cache: "no-store" });
            if (!response.ok) { throw new Error("Categories unavailable"); }
            const data = await response.json();
            for (const category of data.categories) {
                const option = document.createElement("option");
                option.value = category.id;
                option.textContent = Number.isSafeInteger(category.count) ? category.name + " (" + category.count + ")" : category.name;
                searchCategory.appendChild(option);
            }
        } catch {
            document.getElementById("category-status").textContent = "Categories could not be loaded. Reload to retry.";
        }
    })();
}
queryInput.addEventListener("input", clearSearch);
renderGroups();
updateMode();

form.addEventListener("submit", async (event) => {
    event.preventDefault();
    if (submitButton.disabled) {
        return;
    }

    const mode = selectedMode();
    let query = queryInput.value;
    if (mode === "boolean") {
        const expression = updatePreview();
        if (expression.firstInvalid) {
            expression.firstInvalid.focus();
            return;
        }
        query = expression.query;
    }
    // Also abort previews from the preceding completed search.
    clearSearch();
    showStatus("Searching...", "loading");
    resultList.setAttribute("aria-busy", "true");
    submitButton.disabled = true;

    const limit = isRanked(mode) ? keywordLimit.value : "";
    const category = searchCategory?.value || "";
    const parameters = new URLSearchParams({ q: query, mode });
    if (category) { parameters.set("category", category); }
    if (limit !== "") {
        parameters.set("k", limit);
    }
    const requestId = ++latestRequestId;
    activeRequest = new AbortController();
    const controller = activeRequest;
    try {
        const response = await collectionRequest("/search?" + parameters.toString(), { signal: controller.signal });
        const data = await response.json();
        if (requestId !== latestRequestId) {
            return;
        }
        if (!response.ok) {
            showStatus(data.error || "Search failed. Please try again.", "error");
            return;
        }

        if (data.results.length === 0) {
            showStatus("No results found.", "empty");
            return;
        }

        const usesMatchedTerms = HighlightPresentation.usesMatchedTerms(mode);
        const pendingPreviews = [];
        for (const result of data.results) {
            const item = document.createElement("li");
            if (typeof result.filename !== "string"
                    || (isRanked(mode) && !Number.isFinite(result.score))
                    || (usesMatchedTerms && !HighlightPresentation.validMatchedTerms(result.matchedTerms))) {
                throw new Error("Invalid search result.");
            }
            const parameters = new URLSearchParams({ name: result.filename });
            const readerParameters = new URLSearchParams({ name: result.filename, q: query, mode });
            if (category) { readerParameters.set("category", category); }
            const open = document.createElement("a");
            open.textContent = result.filename;
            open.setAttribute("href", "/reader.html?" + readerParameters.toString());
            open.setAttribute("target", "_blank");
            open.setAttribute("rel", "noopener noreferrer");
            open.setAttribute("aria-label", "Open " + result.filename + " in a new tab");
            open.setAttribute("dir", "auto");
            const download = document.createElement("a");
            download.textContent = "Download Original";
            download.setAttribute("href", "/document/download?" + parameters.toString());
            download.setAttribute("aria-label", "Download " + result.filename);
            download.className = "document-download";
            item.appendChild(open);
            item.appendChild(download);
            const preview = document.createElement("div");
            preview.className = "result-preview";
            const label = document.createElement("span");
            label.textContent = "Matched passage";
            const excerpt = document.createElement("span");
            excerpt.setAttribute("dir", "auto");
            excerpt.textContent = "Loading...";
            excerpt.setAttribute("data-state", "loading");
            preview.appendChild(label);
            preview.appendChild(excerpt);
            item.appendChild(preview);
            const type = document.createElement("span");
            type.className = "result-type";
            const format = DocumentUi.format(result.filename);
            type.textContent = format ? format.label + (format.label === "TXT" ? " · Indexed text" : " · Extracted text")
                : "Indexed document";
            item.appendChild(type);
            resultList.appendChild(item);
            if (usesMatchedTerms) {
                pendingPreviews.push({ excerpt, result });
            } else {
                void loadPreview(excerpt, result.filename, query, mode, requestId, controller.signal);
            }
        }
        // A broad ranked query can return many results. Keep at most four new-mode previews in flight.
        let nextPreview = 0;
        async function loadPendingPreviews() {
            while (requestId === latestRequestId && nextPreview < pendingPreviews.length) {
                const { excerpt, result } = pendingPreviews[nextPreview++];
                await loadPreview(excerpt, result.filename, query, mode, requestId, controller.signal, result.matchedTerms);
            }
        }
        for (let i = 0; i < Math.min(4, pendingPreviews.length); i++) { void loadPendingPreviews(); }
        showStatus(limit !== ""
            ? "Showing " + data.results.length + " ranked result(s) (Top " + limit + " limit)."
            : data.results.length + (isRanked(mode) ? " result(s) found."
                : mode === "phrase" ? " phrase match(es) found." : " Boolean match(es) found."), "ready");
    } catch (error) {
        if (requestId === latestRequestId) {
            controller.abort();
            resultList.replaceChildren();
            showStatus("Unable to load search results. Check your connection and try again.", "error");
        }
    } finally {
        if (requestId === latestRequestId) {
            // Keep the controller so later edits/searches can abort any pending previews.
            resultList.setAttribute("aria-busy", "false");
            submitButton.disabled = false;
        }
    }
});
