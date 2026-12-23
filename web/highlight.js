// Presentation only: offsets always point into the original source, never reconstructed text.
const HighlightPresentation = (() => {
    const stopWords = new Set(["a", "an", "the", "and", "or", "is", "are", "of", "to", "in", "for", "with"]);

    function tokens(text) {
        if (typeof text !== "string") { return null; }
        const original = tokenSpans(text);
        const normalized = text.normalize("NFC").toLowerCase().normalize("NFC");
        if (normalized === text) { return original; }
        const terms = tokenSpans(normalized);
        // Pair complete tokens, never character indices. Lowercase can expand a token
        // or choose a different sigma across punctuation. Reject ambiguous alignment.
        // JDK and JS differ for "\u039f\u03a3-\u0391" and "\u039f\u03a3_\u0391":
        // JDK yields "\u03bf\u03c3|\u03b1", whereas JS yields "\u03bf\u03c2|\u03b1".
        if (original.length !== terms.length) { return null; }
        const comparable = term => term.replace(/\u03c2/g, "\u03c3");
        for (let i = 0; i < original.length; i++) {
            const isolated = original[i].term.normalize("NFC").toLowerCase().normalize("NFC");
            if (comparable(isolated) !== comparable(terms[i].term)) { return null; }
            original[i].term = terms[i].term;
        }
        return original;
    }

    function tokenSpans(text) {
        const result = [];
        let start = -1;
        let end = -1;
        let sourceTerm = "";
        const points = [...text];
        const offsets = [];
        let offset = 0;
        for (const point of points) {
            offsets.push(offset);
            offset += point.length;
        }
        function finish() {
            if (start >= 0) {
                result.push({ term: sourceTerm, start: offsets[start], end });
                start = -1;
                sourceTerm = "";
            }
        }
        for (let i = 0; i < points.length; i++) {
            const cp = points[i].codePointAt(0);
            const category = /[\p{L}\p{Nd}]/u.test(points[i]);
            const mark = /\p{M}/u.test(points[i]);
            const consonant = point => {
                if (!point) { return false; }
                const value = point.codePointAt(0);
                return ((value >= 0x0995 && value <= 0x09b9) && /\p{L}/u.test(point))
                    || value === 0x09ce;
            };
            let base = i - 2;
            if (base >= 0 && points[base] === "\u09bc") { base--; }
            const preceding = base >= 0 ? points[base].normalize("NFC") : "";
            const following = i + 1 < points.length ? points[i + 1].normalize("NFC") : "";
            const joiner = (cp === 0x200c || cp === 0x200d) && i >= 2
                && points[i - 1] === "\u09cd" && consonant(preceding) && consonant(following);
            if (category || ((mark || joiner) && start >= 0)) {
                if (start < 0) { start = i; }
                sourceTerm += points[i];
                end = offsets[i] + points[i].length;
            } else {
                finish();
            }
        }
        finish();
        return result;
    }

    function booleanGroups(query) {
        if (typeof query !== "string" || !query.trim()) { return null; }
        const parts = query.trim().split(/[ \t\r\n\f\v]+/);
        if (parts.length % 2 === 0) { return null; }
        const groups = [[]];
        for (let i = 0; i < parts.length; i++) {
            const part = parts[i];
            const upper = part.toUpperCase();
            if (i % 2 === 1) {
                if (upper === "OR") { groups.push([]); }
                else if (upper !== "AND") { return null; }
            } else {
                if (["AND", "OR", "NOT"].includes(upper)
                        || [...part].some(c => '()[]{}"\'*?&|'.includes(c))) { return null; }
                const operand = tokens(part);
                if (!operand || operand.length !== 1 || stopWords.has(operand[0].term)) { return null; }
                groups[groups.length - 1].push(operand[0].term);
            }
        }
        return groups;
    }

    function ranges(text, query, mode, pageBoundaries = false) {
        const source = tokens(text);
        if (!source || typeof query !== "string" || !query.trim()) { return []; }
        const selected = new Set();
        if (mode === "phrase") {
            const phrase = tokens(query);
            if (!phrase || phrase.length === 0) { return []; }
            for (let i = 0; i <= source.length - phrase.length; i++) {
                if (phrase.every((word, offset) => word.term === source[i + offset].term)
                        && (!pageBoundaries || !text.slice(source[i].start, source[i + phrase.length - 1].end).includes("\f"))) {
                    for (let offset = 0; offset < phrase.length; offset++) { selected.add(i + offset); }
                }
            }
        } else {
            let terms;
            if (mode === "keyword") {
                const words = tokens(query);
                if (!words) { return []; }
                terms = new Set(words.filter(word => !stopWords.has(word.term)).map(word => word.term));
            } else if (mode === "boolean") {
                const groups = booleanGroups(query);
                if (!groups) { return []; }
                const present = new Set(source.map(word => word.term));
                terms = new Set();
                for (const group of groups) {
                    if (group.every(term => present.has(term))) {
                        for (const term of group) { terms.add(term); }
                    }
                }
            } else { return []; }
            source.forEach((word, i) => { if (terms.has(word.term)) { selected.add(i); } });
        }
        return source.filter((word, i) => selected.has(i)).map(word => ({ start: word.start, end: word.end }));
    }

    function usesMatchedTerms(mode) {
        return mode === "fuzzy" || mode === "prefix" || mode === "substring";
    }

    function validMatchedTerms(terms) {
        return Array.isArray(terms) && terms.length >= 1 && terms.length <= 6
            && terms.every(term => typeof term === "string" && term.length >= 1 && term.length <= 256);
    }

    function matchedTermRanges(text, terms) {
        if (!validMatchedTerms(terms)) { return []; }
        const remaining = new Set(terms);
        const matches = (tokens(text) ?? []).filter(word => terms.includes(word.term));
        for (const word of matches) { remaining.delete(word.term); }
        // Search and text requests can straddle a managed replacement.
        return remaining.size ? [] : matches.map(word => ({ start: word.start, end: word.end }));
    }

    function splitsSurrogate(text, position) {
        const before = text.charCodeAt(position - 1);
        const after = text.charCodeAt(position);
        return before >= 0xd800 && before <= 0xdbff && after >= 0xdc00 && after <= 0xdfff;
    }

    function snippet(text, matches) {
        if (!matches.length) { return null; }
        let start = Math.max(0, Math.min(matches[0].start - 70, text.length - 200));
        let end = Math.min(text.length, start + 200);
        // Include entire matched tokens, even if an unusually long token exceeds the target.
        for (const match of matches) {
            if (match.start < start && match.end > start) { start = match.start; }
            if (match.start < end && match.end > end) { end = match.end; }
        }
        if (splitsSurrogate(text, start)) { start--; }
        if (splitsSurrogate(text, end)) { end++; }
        // Expand the window to whole grapheme clusters, including combining sequences.
        if (typeof Intl.Segmenter === "function") {
            for (const segment of new Intl.Segmenter("und", { granularity: "grapheme" }).segment(text)) {
                const boundary = segment.index;
                const after = boundary + segment.segment.length;
                if (boundary < start && start < after) { start = boundary; }
                if (boundary < end && end < after) { end = after; break; }
                if (boundary >= end) { break; }
            }
        } else {
            // Keep combining marks attached when the browser lacks grapheme segmentation.
            while (start > 0 && /\p{M}/u.test(String.fromCodePoint(text.codePointAt(start)))) {
                start--;
                if (splitsSurrogate(text, start)) { start--; }
            }
            while (end < text.length && /\p{M}/u.test(String.fromCodePoint(text.codePointAt(end)))) {
                end += String.fromCodePoint(text.codePointAt(end)).length;
            }
        }
        return {
            text: text.slice(start, end), start, end,
            leading: start > 0, trailing: end < text.length,
            ranges: matches.filter(match => match.start >= start && match.end <= end)
                .map(match => ({ start: match.start - start, end: match.end - start }))
        };
    }

    function render(container, text, matches, leading = false, trailing = false) {
        const document = container.ownerDocument;
        container.replaceChildren();
        if (leading) { container.appendChild(document.createTextNode("…")); }
        let cursor = 0;
        for (const match of matches) {
            if (match.start < cursor || match.end <= match.start || match.end > text.length) { continue; }
            container.appendChild(document.createTextNode(text.slice(cursor, match.start)));
            const mark = document.createElement("mark");
            mark.textContent = text.slice(match.start, match.end);
            container.appendChild(mark);
            cursor = match.end;
        }
        container.appendChild(document.createTextNode(text.slice(cursor)));
        if (trailing) { container.appendChild(document.createTextNode("…")); }
    }

    return { tokens, ranges, snippet, render, usesMatchedTerms, validMatchedTerms, matchedTermRanges };
})();

if (typeof module !== "undefined" && module.exports) { module.exports = HighlightPresentation; }
