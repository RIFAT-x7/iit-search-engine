import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import edu.du.iit.spl1.docworker.protocol.BijoyRequest;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Document operations behind either the loopback bearer gate or the HTTPS authorization gate. */
final class AdminDocumentHandler implements HttpHandler {
    private static final int PREVIEW_RESPONSE_LIMIT = 4 * 1024 * 1024;
    private static final int DISCOVERY_RESPONSE_LIMIT = 256 * 1024;
    private static final int DISCOVERY_EXCERPT_CODE_POINTS = 64;
    private static final String ORIGIN = "http://127.0.0.1:8080";
    private static final String ALLOW = "GET, POST, PUT, DELETE";
    static final Map<String, List<String>> ROUTES = Map.of(
            "/admin/documents", List.of("GET", "POST", "PUT", "DELETE"),
            OrganizationHttp.ROUTE, List.of("POST"),
            "/admin/bijoy/reservation", List.of("POST"),
            "/admin/bijoy/discovery", List.of("DELETE"),
            "/admin/bijoy/discover", List.of("POST"),
            "/admin/bijoy/preview", List.of("POST"),
            "/admin/bijoy/commit", List.of("POST"),
            "/admin/bijoy/session", List.of("DELETE"));
    private final DocumentStore store;
    private final byte[] tokenHash;
    private final BijoyAdminSession bijoy;

    AdminDocumentHandler(DocumentStore store, String token) {
        this(store, token, null);
    }

    AdminDocumentHandler(DocumentStore store, String token, LegacyDocAdapter worker) {
        this(store, digestValidated(token), worker);
    }

    private AdminDocumentHandler(DocumentStore store, byte[] tokenHash, LegacyDocAdapter worker) {
        this.store = store;
        this.tokenHash = tokenHash;
        bijoy = new BijoyAdminSession(store, worker);
    }

    static AdminDocumentHandler forHttps(DocumentStore store, LegacyDocAdapter worker) {
        return new AdminDocumentHandler(store, (byte[]) null, worker);
    }

    private static byte[] digestValidated(String token) {
        validateToken(token);
        return digest(token);
    }

    // Use a randomly generated URL-safe token of at least 32 characters.
    static void validateToken(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{32,256}")) {
            throw new IllegalArgumentException("Managed mode requires a configured administrator token.");
        }
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        try {
            String path = exchange.getRequestURI().getRawPath();
            if (!ROUTES.containsKey(path)) {
                error(exchange, 404, "Unknown route.");
                return;
            }
            // A fixed Host also rejects DNS rebinding to this loopback listener.
            if (!exchange.getRemoteAddress().getAddress().isLoopbackAddress()
                    || !"127.0.0.1:8080".equals(singleHeader(exchange, "Host"))) {
                error(exchange, 403, "Local access required.");
                return;
            }
            if (tokenHash == null || !authorized(exchange)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"document-admin\"");
                error(exchange, 401, "Administrator authorization required.");
                return;
            }
            List<String> origins = exchange.getRequestHeaders().get("Origin");
            if (origins != null && (origins.size() != 1 || !ORIGIN.equals(origins.getFirst()))) {
                error(exchange, 403, "Origin is not allowed.");
                return;
            }
            String method = exchange.getRequestMethod();
            if (!List.of("GET", "POST", "PUT", "DELETE").contains(method)) {
                exchange.getResponseHeaders().set("Allow", ALLOW);
                error(exchange, 405, "Method is not allowed.");
                return;
            }
            handleAuthorized(exchange, null, () -> true);
        } finally {
            exchange.close();
        }
    }

    void handleAuthorized(HttpExchange exchange, String reviewOwner, SearchServer.ResponseCheck check) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String method = exchange.getRequestMethod();
        if (OrganizationHttp.ROUTE.equals(path)) {
            OrganizationHttp.mutate(exchange, store);
            return;
        }
        if (!"/admin/documents".equals(path)) {
            handleBijoy(exchange, path, method, reviewOwner, check);
            return;
        }
        int responseCode = 200;
        String response;
        try (InputStream body = exchange.getRequestBody()) {
            if ("GET".equals(method)) {
                String query = exchange.getRequestURI().getRawQuery();
                if ((query != null && !query.equals("organization=1")) || body.read() != -1) {
                    throw new IllegalArgumentException();
                }
                response = query != null ? OrganizationHttp.inventory(store.organizationInventory())
                        : "{\"documents\":[" + String.join(",", store.listDocumentNames().stream()
                                .map(SearchServer::jsonString).toList()) + "]}";
            } else {
                String name = SearchServer.parseDocumentName(exchange.getRequestURI().getRawQuery());
                if ("DELETE".equals(method)) {
                    if (body.read() != -1) { throw new IllegalArgumentException(); }
                    store.delete(name);
                } else {
                    boolean mixed = store.admitsMixedFormats();
                    DocumentFormat format = mixed ? store.validateFilename(name) : DocumentFormat.TXT;
                    if (!supportedContentType(singleHeader(exchange, "Content-Type"), format)
                            || (exchange.getRequestHeaders().containsKey("Content-Encoding")
                            && !"identity".equalsIgnoreCase(singleHeader(exchange, "Content-Encoding")))) {
                        error(exchange, 415, mixed ? "Use the media type for the requested document format and identity encoding."
                                : "Use raw text/plain UTF-8 content.");
                        return;
                    }
                    int limit = store.maxDocumentBytes(format);
                    checkContentLength(exchange, limit);
                    var upload = new BoundedBody(body, limit);
                    if ("POST".equals(method)) { store.add(name, upload); }
                    else { store.replace(name, upload); }
                }
                String status = "POST".equals(method) ? "created" : "PUT".equals(method) ? "replaced" : "deleted";
                responseCode = "POST".equals(method) ? 201 : 200;
                response = "{\"status\":" + SearchServer.jsonString(status)
                        + ",\"filename\":" + SearchServer.jsonString(name) + "}";
            }
        } catch (BodyTooLarge oversized) {
            documentRejection(exchange, 413, "upload-size", "Document exceeds the byte limit.");
            return;
        } catch (DocumentStore.CollectionLimitException limit) {
            error(exchange, 413, "Managed collection resource limit exceeded.");
            return;
        } catch (DocumentExtractionException extraction) {
            extractionError(exchange, extraction.reason());
            return;
        } catch (MalformedBody malformed) {
            error(exchange, 400, "Invalid request body.");
            return;
        } catch (FileAlreadyExistsException duplicate) {
            error(exchange, 409, "Document name conflicts with an existing document.");
            return;
        } catch (NoSuchFileException missing) {
            error(exchange, 404, "Document not found.");
            return;
        } catch (IllegalArgumentException invalid) {
            error(exchange, 400, "Invalid document request.");
            return;
        } catch (IOException unavailable) {
            error(exchange, 503, "Managed storage is unavailable; reconciliation may be required.");
            return;
        } catch (RuntimeException unexpected) {
            error(exchange, 500, "Document operation failed.");
            return;
        }
        // A disconnected response must not be mistaken for a failed storage transaction.
        if (check.allowed()) { SearchServer.sendJson(exchange, responseCode, response); }
    }

    void close() throws IOException { bijoy.close(); }

    private void handleBijoy(HttpExchange exchange, String path, String method, String reviewOwner,
                             SearchServer.ResponseCheck check) throws IOException {
        boolean discovery = path.equals("/admin/bijoy/discover");
        boolean reservation = path.equals("/admin/bijoy/reservation");
        boolean cancelDiscovery = path.equals("/admin/bijoy/discovery");
        boolean cancel = path.equals("/admin/bijoy/session") || cancelDiscovery;
        boolean preview = path.equals("/admin/bijoy/preview");
        if (!(cancel ? method.equals("DELETE") : method.equals("POST"))) {
            error(exchange, 405, "Method is not allowed.");
            return;
        }
        try {
            if (reservation) {
                if (exchange.getRequestURI().getRawQuery() != null || exchange.getRequestBody().read() != -1) {
                    throw new IllegalArgumentException();
                }
                String operation = bijoy.reserveDiscovery(reviewOwner);
                if (check.allowed()) {
                    SearchServer.sendJson(exchange, 200, "{\"operation\":" + SearchServer.jsonString(operation) + "}");
                } else {
                    bijoy.cancelDiscovery(operation);
                }
                return;
            }
            if (discovery) {
                String query = exchange.getRequestURI().getRawQuery();
                if (query == null) { throw new IllegalArgumentException(); }
                int separator = query.lastIndexOf("&operation=");
                if (separator < 0) { throw new IllegalArgumentException(); }
                String operation = query.substring(separator + 11);
                if (!operation.equals("add") && !operation.equals("replace")) { throw new IllegalArgumentException(); }
                String name = SearchServer.parseDocumentName(query.substring(0, separator));
                DocumentFormat format = store.validateFilename(name);
                if (!supportedContentType(singleHeader(exchange, "Content-Type"), format)
                        || (exchange.getRequestHeaders().containsKey("Content-Encoding")
                        && !"identity".equalsIgnoreCase(singleHeader(exchange, "Content-Encoding")))) {
                    error(exchange, 415, "Use the document media type and identity encoding.");
                    return;
                }
                int limit = store.maxDocumentBytes(format);
                checkContentLength(exchange, limit);
                String operationId = singleHeader(exchange, "X-Bijoy-Operation");
                if (operationId == null || !operationId.matches("[0-9a-f]{64}")) { throw new IllegalArgumentException(); }
                if (reviewOwner != null) { bijoy.requireOwner(operationId, reviewOwner); }
                try {
                    BijoyAdminSession.Discovery result;
                    try (InputStream body = new BoundedBody(exchange.getRequestBody(), limit)) {
                        result = bijoy.discover(operationId, name, operation.equals("replace"), body);
                    }
                    byte[] response = discoveryBytes(result);
                    if (check.allowed()) { SearchServer.sendBytes(exchange, response, "application/json; charset=utf-8"); }
                    else { bijoy.cancelDiscovery(operationId); }
                } catch (IOException failure) {
                    // Only release this reservation or its published session, even if a newer review exists.
                    try { bijoy.cancelDiscovery(operationId); }
                    catch (IllegalStateException alreadyReleased) { }
                    throw failure;
                }
                return;
            }
            if (exchange.getRequestURI().getRawQuery() != null) {
                throw new IllegalArgumentException();
            }
            if (!"application/x-www-form-urlencoded".equalsIgnoreCase(singleHeader(exchange, "Content-Type"))
                    || (exchange.getRequestHeaders().containsKey("Content-Encoding")
                    && !"identity".equalsIgnoreCase(singleHeader(exchange, "Content-Encoding")))) {
                error(exchange, 415, "Use an identity-encoded form.");
                return;
            }
            checkContentLength(exchange, store.getMaxDocumentBytes());
            byte[] raw = exchange.getRequestBody().readNBytes(16_385);
            if (raw.length > 16_384) { throw new BodyTooLarge(); }
            String form = new String(raw, StandardCharsets.US_ASCII);
            String id = null;
            boolean canonical = false;
            var selected = new java.util.ArrayList<Integer>();
            for (String field : form.split("&", -1)) {
                if (field.matches("session=[0-9a-f]{64}") && id == null) { id = field.substring(8); }
                else if (field.matches("group=(0|[1-9][0-9]{0,2})")) {
                    if (selected.size() == DocxBijoySelection.MAX_GROUPS) { throw new IllegalArgumentException(); }
                    selected.add(Integer.parseInt(field.substring(6)));
                }
                else if (preview && !canonical && field.equals("view=canonical")) { canonical = true; }
                else { throw new IllegalArgumentException(); }
            }
            if (id == null) { throw new IllegalArgumentException(); }
            if (reviewOwner != null) { bijoy.requireOwner(id, reviewOwner); }
            if (cancel) {
                if (!selected.isEmpty()) { throw new IllegalArgumentException(); }
                if (cancelDiscovery) { bijoy.cancelDiscovery(id); }
                else { bijoy.cancel(id); }
                SearchServer.sendJson(exchange, 200, "{\"status\":\"cancelled\"}");
            } else if (canonical) {
                String text = bijoy.previewCanonical(id, selected);
                String json = "{\"previewId\":\"" + java.util.UUID.randomUUID()
                        + "\",\"complete\":true,\"text\":" + SearchServer.jsonString(text) + "}";
                byte[] response = checkedPreviewBytes(json);
                if (check.allowed()) { SearchServer.sendBytes(exchange, response, "application/json; charset=utf-8"); }
            } else if (preview) {
                var groups = bijoy.preview(id, selected);
                var rows = new java.util.ArrayList<String>();
                for (var group : groups) {
                    rows.add("{\"id\":" + group.id() + ",\"original\":" + SearchServer.jsonString(group.original())
                            + ",\"converted\":" + SearchServer.jsonString(group.converted()) + "}");
                }
                String json = "{\"groups\":[" + String.join(",", rows) + "]}";
                byte[] response = checkedPreviewBytes(json);
                if (check.allowed()) { SearchServer.sendBytes(exchange, response, "application/json; charset=utf-8"); }
            } else {
                if (!check.allowed()) { return; }
                bijoy.commit(id, selected);
                SearchServer.sendJson(exchange, 200, "{\"status\":\"committed\"}");
            }
        } catch (BodyTooLarge oversized) {
            if (discovery && !(oversized instanceof ResponseTooLarge)) { documentRejection(exchange, 413, "upload-size", "Document exceeds the byte limit."); }
            else { error(exchange, 413, "A document or preview limit was exceeded."); }
        } catch (FileAlreadyExistsException duplicate) {
            exchange.getResponseHeaders().set("X-Document-Conflict", "duplicate-filename");
            error(exchange, 409, "A document with that name already exists.");
        } catch (DocumentStore.CollectionLimitException limit) {
            error(exchange, 413, "Managed collection resource limit exceeded.");
        } catch (NoSuchFileException missing) {
            error(exchange, 404, "The replacement target no longer exists.");
        } catch (DocumentExtractionException extraction) {
            switch (extraction.reason()) {
                case DOCX_CONVERSION_FAILURE, DOC_CONVERSION_FAILURE ->
                        error(exchange, 422, "Selected text contains unresolved conversion. Change the selection.");
                case DOC_INVALID_CONVERSION_SELECTION ->
                        error(exchange, 409, "The document selection is stale. Discover it again.");
                case DOCX_CANDIDATE_LIMIT ->
                        candidateLimit(exchange, DocxBijoySelection.MAX_GROUPS);
                case DOC_CANDIDATE_LIMIT -> candidateLimit(exchange, BijoyRequest.MAX_GROUPS);
                case DOCX_TEXT_LIMIT, DOCX_TOKEN_LIMIT, DOC_TEXT_LIMIT, DOC_TOKEN_LIMIT -> textLimit(exchange);
                case DOCX_PARSER_FAILURE, DOC_PARSER_FAILURE -> parserFailure(exchange);
                case DOC_WORKER_TIMEOUT -> workerTimeout(exchange);
                case DOCX_INPUT_LIMIT, DOCX_ARCHIVE_LIMIT, DOCX_XML_LIMIT, DOC_INPUT_LIMIT ->
                        error(exchange, 413, "Document extraction resource limit exceeded.");
                case INVALID_DOC, INVALID_DOCX, UNSUPPORTED_DOCX, DOCX_NO_MEANINGFUL_TEXT ->
                        error(exchange, 400, "Invalid or unsupported document content.");
                default -> error(exchange, 503, "Conversion is unavailable.");
            }
        } catch (IllegalStateException conflict) {
            error(exchange, 409, "The session is unavailable or expired. Discover the document again.");
        } catch (IllegalArgumentException invalid) {
            error(exchange, 400, "Invalid document or selection.");
        } catch (IOException failure) {
            error(exchange, 503, "Conversion or storage is unavailable. Check the document and collection.");
        }
    }

    static byte[] checkedPreviewBytes(String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > PREVIEW_RESPONSE_LIMIT) { throw new BodyTooLarge(); }
        return bytes;
    }

    static byte[] discoveryBytes(BijoyAdminSession.Discovery result) throws IOException {
        var groups = new java.util.ArrayList<String>();
        for (int i = 0; i < result.groups().size(); i++) {
            String text = result.groups().get(i);
            int end = 0;
            for (int points = 0; points < DISCOVERY_EXCERPT_CODE_POINTS && end < text.length(); points++) {
                end += Character.charCount(text.codePointAt(end));
            }
            groups.add("{\"id\":" + i + ",\"text\":" + SearchServer.jsonString(text.substring(0, end))
                    + ",\"truncated\":" + (end < text.length()) + "}");
        }
        String json = "{\"session\":" + SearchServer.jsonString(result.id()) + ",\"format\":"
                + SearchServer.jsonString(result.format()) + ",\"expiresSeconds\":300,\"groups\":["
                + String.join(",", groups) + "]}";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > DISCOVERY_RESPONSE_LIMIT) { throw new ResponseTooLarge(); }
        return bytes;
    }

    private boolean authorized(HttpExchange exchange) {
        String value = singleHeader(exchange, "Authorization");
        if (value == null || value.length() < 7 || !value.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        String candidate = value.substring(7);
        if (!candidate.matches("[A-Za-z0-9_-]{32,256}")) { return false; }
        // Equal-size SHA-256 digests keep comparison time independent of token length/content.
        return MessageDigest.isEqual(tokenHash, digest(candidate));
    }

    private static byte[] digest(String token) {
        try { return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String singleHeader(HttpExchange exchange, String name) {
        List<String> values = exchange.getRequestHeaders().get(name);
        return values != null && values.size() == 1 ? values.getFirst() : null;
    }

    private static boolean supportedContentType(String value, DocumentFormat format) {
        if (value == null) { return false; }
        if (format != DocumentFormat.TXT) {
            return format.originalMediaType().equalsIgnoreCase(value.trim());
        }
        String[] parts = value.toLowerCase(Locale.ROOT).split(";", -1);
        if (!"text/plain".equals(parts[0].trim()) || parts.length > 2) { return false; }
        return parts.length == 1 || parts[1].trim().matches("charset\\s*=\\s*(utf-8|\"utf-8\")");
    }

    private static void extractionError(HttpExchange exchange, DocumentExtractionException.Reason reason) throws IOException {
        switch (reason) {
            case INVALID_PDF, ENCRYPTED_OR_RESTRICTED,
                    INVALID_DOCX, UNSUPPORTED_DOCX, DOCX_NO_MEANINGFUL_TEXT ->
                    error(exchange, 400, "Invalid or unsupported document content.");
            case PDF_LEGACY_FONT -> documentRejection(exchange, 400, "pdf-legacy-font",
                    "PDF contains legacy SutonnyMJ text. Export the source as a Unicode PDF.");
            case NO_MEANINGFUL_TEXT -> documentRejection(exchange, 400, "pdf-no-text",
                    "PDF contains no meaningful machine-readable text. Export a searchable PDF from the source.");
            case OCR_IMAGE, OCR_EMPTY -> ocrRejection(exchange, 400, reason);
            case OCR_LIMIT -> ocrRejection(exchange, 413, reason);
            case OCR_UNAVAILABLE, OCR_MODELS, OCR_TIMEOUT, OCR_BUSY, OCR_FAILED -> ocrRejection(exchange, 503, reason);
            case TEXT_LIMIT, TOKEN_LIMIT, DOCX_TEXT_LIMIT, DOCX_TOKEN_LIMIT, DOC_TEXT_LIMIT, DOC_TOKEN_LIMIT -> textLimit(exchange);
            case PAGE_LIMIT, DOCX_ARCHIVE_LIMIT, DOCX_XML_LIMIT, DOCX_CANDIDATE_LIMIT ->
                    error(exchange, 413, "Document extraction resource limit exceeded.");
            case PARSER_FAILURE, DOCX_PARSER_FAILURE, DOC_PARSER_FAILURE -> parserFailure(exchange);
            case DOC_WORKER_TIMEOUT -> workerTimeout(exchange);
            case INVALID_DOC -> error(exchange, 400, "Invalid or unsupported document content.");
            case INPUT_LIMIT, DOCX_INPUT_LIMIT, DOC_INPUT_LIMIT ->
                    documentRejection(exchange, 413, "upload-size", "Document exceeds the byte limit.");
            case DOC_CANDIDATE_LIMIT -> candidateLimit(exchange, BijoyRequest.MAX_GROUPS);
        }
    }

    private static void ocrRejection(HttpExchange exchange, int code, DocumentExtractionException.Reason reason)
            throws IOException {
        documentRejection(exchange, code, reason.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'),
                new DocumentExtractionException(reason).getMessage());
    }

    private void checkContentLength(HttpExchange exchange, int limit) throws BodyTooLarge {
        if (!exchange.getRequestHeaders().containsKey("Content-Length")) { return; }
        String value = singleHeader(exchange, "Content-Length");
        if (value == null || !value.matches("[0-9]+")) { throw new IllegalArgumentException(); }
        try {
            if (Long.parseLong(value) > limit) { throw new BodyTooLarge(); }
        } catch (NumberFormatException invalid) { throw new IllegalArgumentException(); }
    }

    private static void textLimit(HttpExchange exchange) throws IOException {
        documentRejection(exchange, 413, "extracted-text", "Document extraction resource limit exceeded.");
    }

    private static void parserFailure(HttpExchange exchange) throws IOException {
        documentRejection(exchange, 503, "parser-unavailable", "Document extraction is unavailable.");
    }

    private static void workerTimeout(HttpExchange exchange) throws IOException {
        documentRejection(exchange, 503, "worker-timeout", "The DOC worker exceeded its time limit.");
    }

    private static void documentRejection(HttpExchange exchange, int status, String reason, String message) throws IOException {
        exchange.getResponseHeaders().set("X-Document-Rejection", reason);
        error(exchange, status, message);
    }

    private static void candidateLimit(HttpExchange exchange, int limit) throws IOException {
        exchange.getResponseHeaders().set("X-Bijoy-Candidate-Limit", Integer.toString(limit));
        error(exchange, 413, "Document exceeds the eligible Bijoy group limit.");
    }

    private static void error(HttpExchange exchange, int code, String message) throws IOException {
        SearchServer.sendJson(exchange, code, "{\"error\":" + SearchServer.jsonString(message) + "}");
    }

    private static class BodyTooLarge extends IOException { }
    private static final class ResponseTooLarge extends BodyTooLarge { }
    private static final class MalformedBody extends IOException {
        MalformedBody(IOException cause) { super(cause); }
    }

    /** Check actual bytes as well as the untrusted Content-Length header. */
    private static final class BoundedBody extends FilterInputStream {
        private final int limit;
        private int consumed;
        BoundedBody(InputStream body, int limit) { super(body); this.limit = limit; }
        @Override public int read() throws IOException {
            int result;
            try { result = in.read(); } catch (IOException invalid) { throw new MalformedBody(invalid); }
            if (result != -1 && ++consumed > limit) { throw new BodyTooLarge(); }
            return result;
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int result;
            try { result = in.read(bytes, offset, Math.min(length, limit - consumed + 1)); }
            catch (IOException invalid) { throw new MalformedBody(invalid); }
            if (result > 0 && (consumed += result) > limit) { throw new BodyTooLarge(); }
            return result;
        }
    }
}
