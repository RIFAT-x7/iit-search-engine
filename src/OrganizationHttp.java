import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Wire format for public category choices and authenticated local organization operations. */
final class OrganizationHttp {
    static final String ROUTE = "/admin/organization";
    private static final int MAX_FORM = 16 * 1024;

    static String categories(DocumentOrganization organization) {
        return categories(organization, null);
    }

    static String readerCategories(SearchEngine.EngineState snapshot) {
        var organization = snapshot.organization();
        var counts = new HashMap<String, Integer>();
        for (String name : snapshot.names()) { counts.merge(organization.entry(name).category(), 1, Integer::sum); }
        return categories(organization, counts, true);
    }

    private static String categories(DocumentOrganization organization, Map<String, Integer> counts) {
        return categories(organization, counts, false);
    }

    private static String categories(DocumentOrganization organization, Map<String, Integer> counts, boolean visibleOnly) {
        return organization.categories().entrySet().stream()
                .filter(category -> !visibleOnly || counts.containsKey(category.getKey()))
                .sorted(Comparator.comparing((Map.Entry<String, String> entry) ->
                        !entry.getKey().equals(DocumentOrganization.DEFAULT)).thenComparing(Map.Entry::getValue))
                .map(category -> "{\"id\":" + SearchServer.jsonString(category.getKey())
                        + ",\"name\":" + SearchServer.jsonString(category.getValue())
                        + (counts == null ? "" : ",\"count\":" + counts.getOrDefault(category.getKey(), 0)) + "}")
                .collect(Collectors.joining(",", "[", "]"));
    }

    static String inventory(SearchEngine.EngineState snapshot) {
        var organization = snapshot.organization();
        var counts = new HashMap<String, Integer>();
        var formats = new TreeMap<String, Integer>();
        var sources = new TreeMap<String, Integer>();
        var names = snapshot.names().stream().sorted().toList();
        var rows = new ArrayList<String>();
        long bytes = 0;
        for (String name : names) {
            var entry = organization.entry(name);
            var content = snapshot.find(name);
            bytes += content.originalSize();
            counts.merge(entry.category(), 1, Integer::sum);
            formats.merge(content.format().name(), 1, Integer::sum);
            sources.merge(content.source().name(), 1, Integer::sum);
            rows.add("{\"name\":" + SearchServer.jsonString(name)
                    + ",\"category\":" + SearchServer.jsonString(entry.category())
                    + ",\"tags\":" + strings(entry.tags())
                    + (organization.visibilityEnabled() ? ",\"visibility\":" + SearchServer.jsonString(organization.visibility(name).name()) : "")
                    + "}");
        }
        return "{\"documents\":" + strings(names) + ",\"organization\":{\"categories\":"
                + categories(organization, counts) + ",\"rows\":[" + String.join(",", rows)
                + "],\"total\":" + names.size() + ",\"originalBytes\":" + bytes
                + ",\"formats\":" + totals(formats) + ",\"sources\":" + totals(sources)
                + (organization.visibilityEnabled() ? ",\"visibilityEnabled\":true" : "") + "}}";
    }

    private static String totals(Map<String, Integer> counts) {
        return counts.entrySet().stream().map(entry -> SearchServer.jsonString(entry.getKey()) + ":" + entry.getValue())
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static String strings(List<String> values) {
        return values.stream().map(SearchServer::jsonString).collect(Collectors.joining(",", "[", "]"));
    }

    static void mutate(HttpExchange exchange, DocumentStore store) throws IOException {
        if (!exchange.getRequestMethod().equals("POST")) {
            exchange.getResponseHeaders().set("Allow", "POST");
            error(exchange, 405, "Method is not allowed.");
            return;
        }
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.split(";", 2)[0].strip().equalsIgnoreCase("application/x-www-form-urlencoded")
                || exchange.getRequestHeaders().containsKey("Content-Encoding")) {
            error(exchange, 415, "Use an uncompressed URL-encoded form.");
            return;
        }
        try {
            if (exchange.getRequestURI().getRawQuery() != null) { throw invalid(); }
            byte[] bytes = exchange.getRequestBody().readNBytes(MAX_FORM + 1);
            if (bytes.length > MAX_FORM) {
                error(exchange, 413, "Organization form exceeds the size limit.");
                return;
            }
            var fields = parse(StandardCharsets.US_ASCII.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString());
            switch (one(fields, "action")) {
                case "create-category" -> store.createCategory(one(fields, "label"));
                case "rename-category" -> store.renameCategory(one(fields, "category"), one(fields, "label"));
                case "delete-category" -> store.deleteCategory(one(fields, "category"));
                case "assign" -> store.assignOrganization(one(fields, "name"), one(fields, "category"),
                        fields.getOrDefault("tag", List.of()));
                case "rename-document" -> store.rename(one(fields, "name"), one(fields, "target"));
                case "enable-visibility" -> {
                    if (!"publish-existing".equals(one(fields, "confirm"))) { throw invalid(); }
                    store.enableVisibility();
                }
                case "set-visibility" -> store.setVisibility(one(fields, "name"),
                        DocumentOrganization.Visibility.valueOf(one(fields, "visibility")));
                default -> throw invalid();
            }
        } catch (FileAlreadyExistsException duplicate) {
            error(exchange, 409, "Document name conflicts with an existing document.");
            return;
        } catch (NoSuchFileException missing) {
            error(exchange, 404, "Document not found.");
            return;
        } catch (java.nio.charset.CharacterCodingException invalidEncoding) {
            error(exchange, 400, "Use percent-encoded UTF-8 organization fields.");
            return;
        } catch (IllegalArgumentException invalid) {
            error(exchange, 400, invalid.getMessage());
            return;
        } catch (OrganizationManifest.RecoveryException recovery) {
            error(exchange, 503, recovery.getMessage());
            return;
        } catch (IOException unavailable) {
            error(exchange, 503, "Managed storage is unavailable. Refresh the inventory and check the change.");
            return;
        }
        SearchServer.sendJson(exchange, 200, "{\"status\":\"saved\"}");
    }

    private static Map<String, List<String>> parse(String form) {
        var fields = new HashMap<String, List<String>>();
        for (String pair : form.split("&", -1)) {
            int separator = pair.indexOf('=');
            if (separator <= 0) { throw invalid(); }
            String key = pair.substring(0, separator);
            fields.computeIfAbsent(key, unused -> new ArrayList<>())
                    .add(SearchServer.decodeParameter(pair.substring(separator + 1)));
        }
        var required = switch (one(fields, "action")) {
            case "create-category" -> List.of("action", "label");
            case "rename-category" -> List.of("action", "category", "label");
            case "delete-category" -> List.of("action", "category");
            case "assign" -> List.of("action", "name", "category");
            case "rename-document" -> List.of("action", "name", "target");
            case "enable-visibility" -> List.of("action", "confirm");
            case "set-visibility" -> List.of("action", "name", "visibility");
            default -> throw invalid();
        };
        if (!fields.keySet().containsAll(required) || fields.keySet().stream().anyMatch(key ->
                !required.contains(key) && !(key.equals("tag") && one(fields, "action").equals("assign")))) {
            throw invalid();
        }
        return fields;
    }

    private static String one(Map<String, List<String>> fields, String key) {
        List<String> values = fields.get(key);
        if (values == null || values.size() != 1) { throw invalid(); }
        return values.getFirst();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid organization form.");
    }

    private static void error(HttpExchange exchange, int status, String message) throws IOException {
        SearchServer.sendJson(exchange, status, "{\"error\":" + SearchServer.jsonString(message) + "}");
    }
}
