/* Shared presentation for indexed documents and server-declared browser modes. */
const DocumentUi = (() => {
    "use strict";
    const formats = new Map([
        ["txt", Object.freeze({ label: "TXT", mime: "text/plain; charset=utf-8", accept: ".txt,text/plain" })],
        ["pdf", Object.freeze({ label: "PDF", mime: "application/pdf", accept: ".pdf,application/pdf" })],
        ["docx", Object.freeze({ label: "DOCX", mime: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            accept: ".docx,application/vnd.openxmlformats-officedocument.wordprocessingml.document" })],
        ["doc", Object.freeze({ label: "DOC", mime: "application/msword", accept: ".doc,application/msword" })],
        ["png", Object.freeze({ label: "PNG", mime: "image/png", accept: ".png,image/png", image: true })],
        ["jpg", Object.freeze({ label: "JPEG", mime: "image/jpeg", accept: ".jpg,.jpeg,image/jpeg", image: true })]
    ]);
    const labels = new Map([
        ["default", "Fictional text collection"],
        ["phrase-demo", "Phrase demo collection"],
        ["showcase", "Showcase collection"],
        ["managed", "Managed TXT collection"],
        ["managed-mixed", "Managed TXT, PDF and DOCX collection"],
        ["managed-bijoy-doc", "Managed TXT, PDF, DOCX and restricted DOC collection"],
        ["lan-admin", "LAN demo collection administration"],
        ["lan-read", "LAN demo collection (read-only)"]
    ]);

    function format(name) {
        const dot = name.lastIndexOf(".");
        const extension = name.slice(dot + 1).toLowerCase();
        return dot > 0 ? formats.get(extension === "jpeg" ? "jpg" : extension) : undefined;
    }

    function mode(value) {
        const ocr = ["managed-mixed-ocr", "managed-bijoy-doc-ocr", "lan-admin-ocr"].includes(value);
        if (ocr) { value = value.slice(0, -4); }
        const doc = value === "managed-bijoy-doc";
        const mixed = doc || value === "managed-mixed" || value === "lan-admin";
        const managed = mixed || value === "managed";
        return { managed, mixed, doc, ocr, label: (labels.get(value) ?? "Document collection") + (ocr ? " with offline OCR" : ""),
            accept: managed ? (mixed ? [...formats.values()].filter(entry => (doc || entry.label !== "DOC") && (ocr || !entry.image))
                .map(entry => entry.accept).join(",") : formats.get("txt").accept) : "" };
    }

    function extractionSource(response) { return response.headers.get("X-Extraction-Source"); }

    async function canonicalText(response) {
        const type = response.headers.get("Content-Type")?.trim();
        if (!response.ok || !type || !/^text\/plain\s*;\s*charset\s*=\s*(?:utf-8|"utf-8")$/i.test(type)) {
            throw new Error("Canonical text unavailable");
        }
        // Keep a leading BOM as part of the indexed string and preserve UTF-16 offsets.
        return new TextDecoder("utf-8", { fatal: true, ignoreBOM: true }).decode(await response.arrayBuffer());
    }

    return Object.freeze({ format, mode, canonicalText, extractionSource });
})();
