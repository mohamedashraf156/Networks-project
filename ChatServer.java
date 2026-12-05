package chat;

import chat.core.ChatStore;
import chat.metrics.Metrics;
import chat.protocols.http.HttpApi;
import chat.protocols.lcp.WsServer;

import java.io.IOException;
import java.nio.file.Path;

/** Wires the parts together: one store, one metrics object, two protocol front-ends. */
public class ChatServer {
    private final HttpApi http;
    private final WsServer ws;
    private final int httpPort, wsPort;

    public ChatServer(int httpPort, int wsPort, Path dataDir, Path webDir, boolean persist) throws IOException {
        this.httpPort = httpPort;
        this.wsPort = wsPort;
        Metrics metrics = new Metrics();
        ChatStore store = new ChatStore(dataDir, persist);
        this.ws = new WsServer(store, metrics);
        this.http = new HttpApi(store, metrics, webDir, wsPort);
    }

    public void start() throws IOException {
        ws.start(wsPort);
        http.start(httpPort);
    }

    public void stop() throws IOException {
        http.stop();
        ws.stop();
    }
}
