package chat.protocols.http;

import chat.core.ChatStore;
import chat.core.Message;
import chat.metrics.Metrics;
import chat.util.Json;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * Protocol A: JSON over HTTP with long polling.
 *
 *   POST /api/register {user, pass}             -> {ok:true}
 *   POST /api/login    {user, pass}             -> {token}
 *   POST /api/group    {token, name, members}   -> {name}       members = "a,b,c"
 *   GET  /api/contacts?token=T                  -> {me, users[], groups[]}
 *   POST /api/send     {token, id, to, text}    -> {seq, ts}                    (chat)
 *   GET  /api/poll?token=T&after=SEQ[&wait=0]   -> {messages:[...]}             (chat)
 *   GET  /api/config                            -> {wsPort}
 *   GET  /metrics                               -> live statistics
 *   GET  /anything-else                         -> static file from web/
 *
 * "Long polling": /api/poll does not answer immediately. The request stays open
 * (up to 6 s) until a message for that user arrives, so delivery is still instant
 * even though HTTP itself is request/response.
 *
 * Account and group management always use HTTP, whichever chat protocol is selected.
 */
public class HttpApi {
    // How long a poll is held open when there is nothing new. Short enough that a phone that
    // vanished (airplane mode) stops counting as active within ~10 s (6 s + 3 s grace in Metrics).
    private static final long POLL_TIMEOUT_MS = 6_000;

    private final ChatStore store;
    private final Metrics metrics;
    private final Path webDir;
    private final int wsPort;
    private HttpServer server;

    public HttpApi(ChatStore store, Metrics metrics, Path webDir, int wsPort) {
        this.store = store;
        this.metrics = metrics;
        this.webDir = webDir.toAbsolutePath().normalize();
        this.wsPort = wsPort;
    }

    public void start(int port) throws IOException {
        // Disable Nagle's algorithm in the JDK HTTP server. Without this, small replies wait
        // ~40 ms for a TCP ACK before being sent (Nagle + delayed-ACK interaction).
        System.setProperty("sun.net.httpserver.nodelay", "true");
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/", safe(this::api));
        server.createContext("/metrics", safe(ex ->
                reply(ex, 200, metrics.toJson(store.messageCount(), store.userCount()))));
        server.createContext("/", safe(this::staticFile));
        // One thread per request: a long poll blocks its thread, so we need many.
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    public void stop() {
        server.stop(0);
    }

    /** Wraps a handler so that one failing request can never crash the server. */
    private HttpHandler safe(HttpHandler h) {
        return ex -> {
            metrics.httpRequests.incrementAndGet();
            try {
                h.handle(ex);
            } catch (IllegalArgumentException e) {          // bad input from the client
                reply(ex, 400, "{\"error\":" + Json.quote(e.getMessage()) + "}");
            } catch (IOException e) {
                // The client went away mid-request (phone locked, Wi-Fi dropped). Nothing to do.
            } catch (RuntimeException e) {
                e.printStackTrace();
                reply(ex, 500, "{\"error\":\"server error\"}");
            } finally {
                ex.close();
            }
        };
    }

    // ---------------------------------------------------------------- API

    private void api(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        Map<String, String> in;
        if (ex.getRequestMethod().equals("POST")) {
            byte[] body = ex.getRequestBody().readAllBytes();
            metrics.bytesIn.addAndGet(body.length);
            in = Json.parse(new String(body, StandardCharsets.UTF_8));
        } else {
            in = parseQuery(ex.getRequestURI().getRawQuery());
        }

        switch (path) {
            case "/api/config":
                reply(ex, 200, "{\"wsPort\":" + wsPort + "}");
                return;
            case "/api/register":
                store.register(in.get("user"), in.get("pass"));
                reply(ex, 200, "{\"ok\":true}");
                return;
            case "/api/login": {
                String token = store.login(in.get("user"), in.get("pass"));
                if (token == null) reply(ex, 401, "{\"error\":\"Wrong user name or password\"}");
                else reply(ex, 200, "{\"token\":" + Json.quote(token) + "}");
                return;
            }
        }

        // Everything below needs a logged-in user.
        String user = store.userOf(in.get("token"));
        if (user == null) {
            reply(ex, 401, "{\"error\":\"Please log in again\"}");
            return;
        }
        switch (path) {
            case "/api/contacts":
                reply(ex, 200, store.contactsJson(user));
                break;
            case "/api/group": {
                List<String> members = Arrays.asList(in.getOrDefault("members", "").split(","));
                String name = store.createGroup(user, in.get("name"), members);
                reply(ex, 200, "{\"name\":" + Json.quote(name) + "}");
                break;
            }
            case "/api/send": {
                Message m = store.send(user, in.get("id"), in.get("to"), in.get("text"), metrics, false);
                metrics.httpSeen(user);
                reply(ex, 200, "{\"seq\":" + m.seq() + ",\"ts\":" + m.ts() + "}");
                break;
            }
            case "/api/poll": {
                long after = Long.parseLong(in.getOrDefault("after", "0"));
                long wait = "0".equals(in.get("wait")) ? 0 : POLL_TIMEOUT_MS;
                metrics.pollStarted(user);                 // counts as an active connection while held
                List<Message> list;
                try {
                    list = store.waitAfter(user, after, wait);
                } finally {
                    metrics.pollEnded(user);
                }
                reply(ex, 200, list.stream().map(Message::toJson)
                        .collect(Collectors.joining(",", "{\"messages\":[", "]}")));
                break;
            }
            default:
                reply(ex, 404, "{\"error\":\"No such endpoint\"}");
        }
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> map = new HashMap<>();
        if (q == null) return map;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) map.put(pair.substring(0, eq),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return map;
    }

    // ---------------------------------------------------------------- static files (the web client)

    private void staticFile(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";
        Path file = webDir.resolve(path.substring(1)).normalize();
        if (!file.startsWith(webDir) || !Files.isRegularFile(file)) {   // also blocks "../" tricks
            reply(ex, 404, "{\"error\":\"Not found\"}");
            return;
        }
        String type = path.endsWith(".html") ? "text/html; charset=utf-8"
                : path.endsWith(".js") ? "application/javascript; charset=utf-8"
                : path.endsWith(".css") ? "text/css; charset=utf-8"
                : path.endsWith(".png") ? "image/png"
                : path.endsWith(".jpg") ? "image/jpeg" : "application/octet-stream";
        send(ex, 200, type, Files.readAllBytes(file));
    }

    private void reply(HttpExchange ex, int status, String json) throws IOException {
        send(ex, status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private void send(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
        metrics.bytesOut.addAndGet(body.length);
    }
}
