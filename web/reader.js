const readerRequest = (path, options) => globalThis.IitAuth?.request(path, options) ?? fetch(path, options);

async function loadMatchedTerms(name, query, mode, category) {
    if (!query?.trim()) { return []; }
    try {
        const parameters = new URLSearchParams({ q: query, mode });
        if (category) { parameters.set("category", category); }
        const response = await readerRequest("/search?" + parameters.toString());
        if (!response.ok) { return []; }
        const data = await response.json();
        return data.results.find(result => result.filename === name)?.matchedTerms ?? [];
    } catch {
        return [];
    }
}

async function loadDocument() {
    const heading = document.getElementById("document-name");
    const content = document.getElementById("document-text");
    const status = document.getElementById("reader-status");
    const download = document.getElementById("download-original");
    const raw = document.getElementById("view-raw");
    function showStatus(message, state) {
        status.textContent = message;
        status.setAttribute("data-state", state);
    }
    showStatus("Loading document...", "loading");
    try {
        const parameters = new URLSearchParams(window.location.search);
        const names = parameters.getAll("name");
        const name = names[0];
        if (names.length !== 1 || !name || !name.trim() || name === "." || name === ".."
                || [...name].some(c => c === "/" || c === "\\" || c === ":"
                    || c.charCodeAt(0) < 32 || (c.charCodeAt(0) >= 127 && c.charCodeAt(0) <= 159))) {
            showStatus("Invalid document name.", "error");
            return;
        }
        heading.textContent = name;
        const identifier = new URLSearchParams({ name });
        const format = DocumentUi.format(name);
        const response = await readerRequest("/document/text?" + identifier.toString());
        if (!response.ok) {
            showStatus(response.status === 404 ? "Document not found." : "Document unavailable.", "error");
            return;
        }
        const text = await DocumentUi.canonicalText(response);
        const source = DocumentUi.extractionSource(response);
        const recognized = source === "mixed" || source === "ocr";
        if (format) {
            const originalText = format.label === "TXT";
            document.getElementById("document-format").textContent = format.label
                + (source === "mixed" ? " · Native and OCR text" : recognized ? " · OCR text"
                    : originalText ? " · Indexed text" : " · Extracted text");
            if (originalText) {
                raw.setAttribute("href", "/document/view?" + identifier.toString());
                raw.hidden = false;
            }
        }
        download.setAttribute("href", "/document/download?" + identifier.toString());
        download.hidden = false;
        // Duplicate/invalid highlighting parameters still allow a plain-text document to be read.
        const query = parameters.getAll("q").length === 1 ? parameters.get("q") : "";
        const mode = parameters.getAll("mode").length === 1 ? parameters.get("mode") : "";
        const category = parameters.getAll("category").length === 1 ? parameters.get("category") : "";
        const matches = HighlightPresentation.usesMatchedTerms(mode)
            ? HighlightPresentation.matchedTermRanges(text, await loadMatchedTerms(name, query, mode, category))
            : HighlightPresentation.ranges(text, query, mode, recognized);
        HighlightPresentation.render(content, text, matches);
        showStatus(text.length === 0 ? "Empty document."
            : (matches.length ? "Matching tokens highlighted." : "No verified highlights; showing indexed text.")
                + (recognized ? " OCR text may contain recognition errors." : ""),
            text.length === 0 ? "empty" : "ready");
    } catch (error) {
        content.replaceChildren();
        showStatus("Document unavailable.", "error");
    } finally {
        content.setAttribute("aria-busy", "false");
    }
}

loadDocument();
