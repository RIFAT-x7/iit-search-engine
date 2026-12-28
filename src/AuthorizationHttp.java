import auth.Account;
import auth.AccountManagementService;
import auth.AuthenticationService;
import auth.SessionService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpsExchange;

import java.io.IOException;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The only route dispatcher on an authenticated HTTPS listener. */
final class AuthorizationHttp implements HttpHandler {
    private static final String SESSION_COOKIE = "__Host-IITSESSION";
    private static final String LOGIN_COOKIE = "__Host-IITLOGIN";
    private static final String COOKIE_FLAGS = "; Secure; HttpOnly; Path=/; SameSite=Strict; Max-Age=";
    private static final String CSRF = "X-IIT-CSRF";
    private enum Access { PUBLIC, SESSION, COLLECTION, ADMINISTRATOR }
    private enum Target { READY, READ, DOCUMENT_ADMIN, CHALLENGE, LOGIN, LOGOUT, SESSION, ACCOUNTS }
    private record Route(Access access, Target target, List<String> methods, boolean queryAllowed) {}
    private record Principal(Account account) {
        boolean administrator() { return account.role() == Account.Role.ADMINISTRATOR; }
    }
    private static final Map<String, Route> ROUTES = routes();

    private final HttpsTransport transport;
    private final AuthenticationService authentication;
    private final SessionService sessions;
    private final AccountManagementService accounts;
    private final LoginChallenge challenges;
    private final DocumentStore store;
    private final CollectionReads reads;
    private final AdminDocumentHandler documents;

    @FunctionalInterface
    interface CollectionReads {
        void handle(HttpExchange exchange, SearchEngine.EngineState view, boolean reader, SearchServer.ResponseCheck check)
                throws IOException;
    }

    AuthorizationHttp(HttpsTransport transport, AuthenticationService authentication, SessionService sessions,
                      AccountManagementService accounts, Clock clock, DocumentStore store, CollectionReads reads,
                      AdminDocumentHandler documents) {
        this.transport = transport;
        this.authentication = authentication;
        this.sessions = sessions;
        this.accounts = accounts;
        this.challenges = new LoginChallenge(clock);
        this.store = store;
        this.reads = reads;
        this.documents = documents;
    }

    private static Map<String, Route> routes() {
        var routes = new HashMap<String, Route>();
        routes.put("/ready", new Route(Access.PUBLIC, Target.READY, List.of("GET"), false));
        routes.put("/login/challenge", new Route(Access.PUBLIC, Target.CHALLENGE, List.of("POST"), false));
        routes.put("/login", new Route(Access.PUBLIC, Target.LOGIN, List.of("POST"), false));
        routes.put("/logout", new Route(Access.SESSION, Target.LOGOUT, List.of("POST"), false));
        routes.put("/session", new Route(Access.SESSION, Target.SESSION, List.of("GET"), false));
        routes.put("/admin/accounts", new Route(Access.ADMINISTRATOR, Target.ACCOUNTS, List.of("GET", "POST"), true));
        for (String path : List.of("/", "/auth.js", "/styles.css", "/ui.js")) {
            routes.put(path, new Route(Access.PUBLIC, Target.READ, List.of("GET"), false));
        }
        for (String path : List.of("/search.html", "/reader.html", "/admin.html", "/app.js", "/reader.js",
                "/highlight.js", "/document-ui.js", "/admin.js", "/admin.css", "/search", "/categories",
                "/document/view", "/document/text", "/document/download")) {
            boolean query = List.of("/reader.html", "/search", "/document/view", "/document/text", "/document/download")
                    .contains(path);
            Access access = List.of("/admin.html", "/admin.js", "/admin.css").contains(path)
                    ? Access.ADMINISTRATOR : Access.COLLECTION;
            routes.put(path, new Route(access, Target.READ, List.of("GET"), query));
        }
        AdminDocumentHandler.ROUTES.forEach((path, methods) ->
                routes.put(path, new Route(Access.ADMINISTRATOR, Target.DOCUMENT_ADMIN, methods, true)));
        return Map.copyOf(routes);
    }

    @Override public void handle(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Referrer-Policy", "same-origin");
        exchange.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
        var uri = exchange.getRequestURI();
        String path = uri.getRawPath();
        Route route = path == null ? null : ROUTES.get(path);
        if (!(exchange instanceof HttpsExchange) || route == null || uri.isAbsolute()
                || uri.getRawAuthority() != null || uri.getRawFragment() != null) {
            error(exchange, 404, "Route not found.");
            return;
        }
        boolean unsafe = !List.of("GET", "HEAD").contains(exchange.getRequestMethod());
        var sites = exchange.getRequestHeaders().get("Sec-Fetch-Site");
        if ((sites != null && !List.of("same-origin").equals(sites) && (unsafe || !List.of("none").equals(sites)))
                || (unsafe && !transport.origin().equals(single(exchange, "Origin")))) {
            error(exchange, 403, "Request forbidden.");
            return;
        }
        String token = cookie(exchange, SESSION_COOKIE);
        String suppliedCsrf = single(exchange, CSRF);
        SessionService.SessionView view = null;
        if (route.access() != Access.PUBLIC) {
            try {
                view = sessions.inspect(token, suppliedCsrf, unsafe).orElse(null);
            } catch (IOException unavailable) {
                error(exchange, 503, "Authentication unavailable.");
                return;
            }
            if (view == null) {
                error(exchange, 401, "Authentication required.");
                return;
            }
            var principal = new Principal(view.account());
            if ((route.access() == Access.ADMINISTRATOR && !principal.administrator())
                    || !view.csrfAccepted()) {
                error(exchange, 403, "Request forbidden.");
                return;
            }
        }
        if (!route.methods().contains(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", String.join(", ", route.methods()));
            error(exchange, 405, "Method not allowed.");
            return;
        }
        if (!route.queryAllowed() && uri.getRawQuery() != null) {
            error(exchange, 404, "Route not found.");
            return;
        }
        switch (route.target()) {
            case READY -> transport.readiness(exchange);
            case READ -> {
                if (view == null) {
                    reads.handle(exchange, store.getSearchEngine().snapshot(), false, () -> true);
                } else {
                    readCollection(exchange, token, new Principal(view.account()));
                }
            }
            case DOCUMENT_ADMIN -> {
                var principal = new Principal(view.account());
                if (stillAuthorized(exchange, token, principal)) {
                    String owner = ManagedBijoyMetadata.fingerprint(view.csrf().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    documents.handleAuthorized(exchange, owner, () -> stillAuthorized(exchange, token, principal));
                }
            }
            case CHALLENGE -> challenge(exchange);
            case LOGIN -> login(exchange, token, suppliedCsrf);
            case LOGOUT -> {
                if (exchange.getRequestBody().read() != -1) {
                    error(exchange, 400, "Invalid request.");
                } else {
                    sessions.logout(token);
                    setCookie(exchange, SESSION_COOKIE, "", 0);
                    SearchServer.sendJson(exchange, 200, "{\"status\":\"signed-out\"}");
                }
            }
            case SESSION -> SearchServer.sendJson(exchange, 200, identity(view.account())
                    + ",\"csrf\":" + SearchServer.jsonString(view.csrf())
                    + ",\"collectionAvailable\":" + (view.account().role() == Account.Role.ADMINISTRATOR
                    || store.getSearchEngine().snapshot().reader() != null) + "}");
            case ACCOUNTS -> accountOperation(exchange, token);
        }
    }

    private void readCollection(HttpExchange exchange, String token, Principal principal) throws IOException {
        boolean reader = !principal.administrator();
        SearchEngine.EngineState captured = collectionView(exchange, reader);
        if (captured == null) { return; }
        reads.handle(exchange, captured, reader, () -> {
            synchronized (store) {
                var latest = collectionView(exchange, reader);
                if (latest == null) { return false; }
                if (!stillAuthorized(exchange, token, principal)) { return false; }
                if (latest != captured) {
                    error(exchange, 409, "Collection changed. Retry the request.");
                    return false;
                }
                return true;
            }
        });
    }

    private SearchEngine.EngineState collectionView(HttpExchange exchange, boolean reader) throws IOException {
        SearchEngine.EngineState generation;
        try { generation = store.organizationInventory(); }
        catch (IOException unavailable) {
            error(exchange, 503, "Collection unavailable.");
            return null;
        }
        if (!reader) { return generation; }
        if (generation.reader() == null) { error(exchange, 403, "Request forbidden."); }
        return generation.reader();
    }

    private boolean stillAuthorized(HttpExchange exchange, String token, Principal principal) throws IOException {
        Account account;
        try { account = sessions.validate(token).orElse(null); }
        catch (IOException unavailable) {
            error(exchange, 503, "Authentication unavailable.");
            return false;
        }
        if (!principal.account().equals(account)) {
            error(exchange, 401, "Authentication required.");
            return false;
        }
        return true;
    }

    private void challenge(HttpExchange exchange) throws IOException {
        if (!"1".equals(single(exchange, "X-IIT-Login")) || exchange.getRequestBody().read() != -1) {
            error(exchange, 403, "Request forbidden.");
            return;
        }
        var issued = challenges.issue(exchange.getRemoteAddress().getAddress(), cookie(exchange, LOGIN_COOKIE));
        if (issued == null) {
            error(exchange, 503, "Authentication unavailable.");
            return;
        }
        setCookie(exchange, LOGIN_COOKIE, issued.cookie(), LoginChallenge.SECONDS);
        SearchServer.sendJson(exchange, 200, "{\"csrf\":" + SearchServer.jsonString(issued.csrf()) + "}");
    }

    private void login(HttpExchange exchange, String previous, String csrf) throws IOException {
        if (!challenges.consume(exchange.getRemoteAddress().getAddress(), cookie(exchange, LOGIN_COOKIE), csrf)) {
            error(exchange, 403, "Request forbidden.");
            return;
        }
        setCookie(exchange, LOGIN_COOKIE, "", 0);
        String token;
        try (var form = BoundedAuthForm.read(exchange)) {
            form.require("username", "password");
            token = authentication.loginReplacing(form.text("username"), form.password(), previous).orElse(null);
        } catch (BoundedAuthForm.Invalid invalid) {
            error(exchange, invalid.status, "Invalid login request.");
            return;
        } catch (IOException unavailable) {
            error(exchange, 503, "Authentication unavailable.");
            return;
        }
        if (token == null) {
            error(exchange, 401, AuthenticationService.FAILURE_MESSAGE);
            return;
        }
        setCookie(exchange, SESSION_COOKIE, token, sessions.absoluteSeconds());
        SearchServer.sendJson(exchange, 200, "{\"status\":\"signed-in\"}");
    }

    private void accountOperation(HttpExchange exchange, String token) throws IOException {
        Account result;
        int status = 200;
        try {
            if ("GET".equals(exchange.getRequestMethod())) {
                String query = exchange.getRequestURI().getRawQuery();
                if (query == null || !query.matches("username=[A-Za-z0-9._-]{3,32}")) {
                    throw new BoundedAuthForm.Invalid(400);
                }
                result = accounts.findByUsername(token, query.substring("username=".length())).orElse(null);
            } else {
                if (exchange.getRequestURI().getRawQuery() != null) { throw new BoundedAuthForm.Invalid(400); }
                try (var form = BoundedAuthForm.read(exchange)) {
                    String action = form.text("action");
                    String username = form.text("username");
                    switch (action) {
                        case "create" -> {
                            form.require("action", "username", "password");
                            result = accounts.createReader(token, username, form.password());
                            status = 201;
                        }
                        case "enable", "disable", "reset", "role" -> {
                            if ("reset".equals(action)) { form.require("action", "username", "password"); }
                            else if ("role".equals(action)) { form.require("action", "username", "role"); }
                            else { form.require("action", "username"); }
                            var target = accounts.findByUsername(token, username).orElse(null);
                            result = target == null ? null : switch (action) {
                                case "reset" -> accounts.resetPassword(token, target, form.password());
                                case "role" -> accounts.changeRole(token, target, Account.Role.valueOf(form.text("role")));
                                default -> accounts.setEnabled(token, target, "enable".equals(action));
                            };
                        }
                        default -> throw new BoundedAuthForm.Invalid(400);
                    }
                }
            }
        } catch (BoundedAuthForm.Invalid invalid) {
            error(exchange, invalid.status, "Invalid account request.");
            return;
        } catch (IllegalArgumentException invalid) {
            error(exchange, 400, "Invalid account request.");
            return;
        } catch (IllegalStateException rejected) {
            error(exchange, 409, "Account operation rejected.");
            return;
        } catch (IOException unavailable) {
            error(exchange, 503, "Account storage unavailable.");
            return;
        }
        if (result == null) { error(exchange, 404, "Account not found."); }
        else { SearchServer.sendJson(exchange, status, identity(result) + ",\"enabled\":" + result.enabled() + "}"); }
    }

    private static String identity(Account account) {
        return "{\"username\":" + SearchServer.jsonString(account.username())
                + ",\"role\":" + SearchServer.jsonString(account.role().name());
    }

    static String single(HttpExchange exchange, String name) {
        List<String> values = exchange.getRequestHeaders().get(name);
        return values != null && values.size() == 1 ? values.getFirst() : null;
    }

    private static String cookie(HttpExchange exchange, String name) {
        var lines = exchange.getRequestHeaders().get("Cookie");
        if (lines == null) { return null; }
        String found = null;
        for (String line : lines) {
            if (line.length() > 4096) { return null; }
            for (String item : line.split(";")) {
                String pair = item.strip();
                if (!pair.startsWith(name + "=")) { continue; }
                String value = pair.substring(name.length() + 1);
                if (found != null || !value.matches("[A-Za-z0-9_-]{43}")) { return null; }
                found = value;
            }
        }
        return found;
    }

    private static void setCookie(HttpExchange exchange, String name, String value, long seconds) {
        exchange.getResponseHeaders().add("Set-Cookie", name + "=" + value + COOKIE_FLAGS + seconds);
    }

    private static void error(HttpExchange exchange, int status, String message) throws IOException {
        if ("HEAD".equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, -1);
        } else {
            SearchServer.sendJson(exchange, status, "{\"error\":" + SearchServer.jsonString(message) + "}");
        }
    }
}
