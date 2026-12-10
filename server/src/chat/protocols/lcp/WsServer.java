package chat.protocols.lcp;

import chat.core.ChatStore;
import chat.core.Message;
import chat.metrics.Metrics;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Protocol B transport: a TCP server that speaks WebSocket (RFC 6455) and carries
 * our LCP lines (see TextProtocol) inside WebSocket text frames.
 *
 * Why WebSocket? A browser cannot open a raw TCP socket. WebSocket is the thinnest
 * layer a browser allows on top of TCP: one HTTP-style handshake, then both sides
 * can send small frames at any time over the same connection.
 *
 * Threading model: one accept thread + one thread per connected client.
 * A client's thread only ever touches that client's socket, so if one socket
 * breaks, only that thread ends - the others are not affected.
 */
public class WsServer {
    // Fixed text from the WebSocket standard, used in the handshake reply.
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"; // fixed by RFC 6455
    private static final int MAX_FRAME = 1 << 20;        // refuse frames above 1 MB
    // Clients send PING every 4 s. If nothing at all arrives for 10 s, the phone is gone
    // (airplane mode, Wi-Fi lost) and we close its socket, so the metrics drop within ~10 s.
    private static final int IDLE_TIMEOUT_MS = 10_000;
    // Shared data: users, groups and messages.
    private final ChatStore store;
    // Counters shown on the dashboard.
    private final Metrics metrics;
    // All logged-in clients right now (safe for many threads).
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    // Gives each client its own thread.
    private final ExecutorService threads = Executors.newCachedThreadPool();
    // Makes unique connection names: ws-1, ws-2, ...
    private final AtomicLong nextId = new AtomicLong(1);
    // The listening TCP socket.
    private ServerSocket serverSocket;

    public WsServer(ChatStore store, Metrics metrics) {
        this.store = store;
        this.metrics = metrics;
        // Whenever any message is stored, push it to every connected recipient.
        store.addListener(m -> {
            for (Connection c : connections)
                if (store.canSee(c.user, m)) c.sendText(m.toLine());
        });
    }
    
// Opens the port and accepts clients in the background.
    public void start(int port) throws IOException {
        serverSocket = new ServerSocket(port);            // TCP listening socket
        threads.execute(() -> {
            // Keep accepting clients until the server stops.
            while (!serverSocket.isClosed()) {
                try {
                    Socket s = serverSocket.accept();     // blocks until a client connects
                    threads.execute(() -> new Connection(s).run());
                } catch (IOException e) {
                    if (!serverSocket.isClosed()) e.printStackTrace();
                }
            }
        });
    }
// Closes the port and disconnects every client.
    public void stop() throws IOException {
        serverSocket.close();
        for (Connection c : connections) c.close();
        threads.shutdownNow();
    }

    /** One connected client. */
    private class Connection {
        // The TCP connection to this phone.
        private final Socket socket;
        // Name shown on the dashboard.
        private final String id = "ws-" + nextId.getAndIncrement();
        // Where we write data to this client
        private OutputStream out;
        private volatile String user;       // null until AUTH succeeds

        Connection(Socket socket) {
            this.socket = socket;
        }

        void run() {
            try {
                socket.setTcpNoDelay(true);               // send small frames immediately
                socket.setSoTimeout(IDLE_TIMEOUT_MS);     // read() fails after 10 s of silence -> client dropped
                DataInputStream in = new DataInputStream(socket.getInputStream());
                out = socket.getOutputStream();
                // Step 1: switch from HTTP to WebSocket.
                if (!handshake(in)) return;
                // Count this connection for the dashboard
                metrics.wsOpened.incrementAndGet();
                String line;
                // Step 2: read one message at a time until the client leaves
                while ((line = readMessage(in)) != null) handleLine(line);
            } catch (IOException e) {
                // Socket closed or timed out: normal when a phone leaves. Fall through to cleanup.
            } catch (RuntimeException e) {
                e.printStackTrace();                      // a bug must not kill other clients
            } finally {
                close();
            }
        }

        // ---------------------------------------------------- WebSocket handshake

        /** Reads the HTTP upgrade request and answers "101 Switching Protocols". */
        private boolean handshake(DataInputStream in) throws IOException {
            StringBuilder head = new StringBuilder();
            while (!head.toString().endsWith("\r\n\r\n")) {
                if (head.length() > 8192) return false;
                head.append((char) in.readUnsignedByte());
            }
            // Find the Sec-WebSocket-Key sent by the browser
            String key = null;
            for (String h : head.toString().split("\r\n")) {
                if (h.toLowerCase().startsWith("sec-websocket-key:")) key = h.substring(18).trim();
            }
            if (key == null) return false;                // not a WebSocket client
            String accept;
            try {
                byte[] sha1 = MessageDigest.getInstance("SHA-1")
                        .digest((key + WS_GUID).getBytes(StandardCharsets.US_ASCII));
                accept = Base64.getEncoder().encodeToString(sha1);
            } catch (Exception e) {
                throw new IOException(e);
            }
            // Reply "101 Switching Protocols": from now on we speak WebSocket
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            return true;
        }

        // ---------------------------------------------------- WebSocket framing

        /**
         * Reads frames until one complete text message is available.
         * Frame layout: [FIN+opcode][MASK+length][extended length][4-byte mask][payload].
         * @return the text, or null if the client sent a close frame.
         */
        private String readMessage(DataInputStream in) throws IOException {
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            while (true) {
                int b0 = in.readUnsignedByte();
                int b1 = in.readUnsignedByte();
                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                // Payload size: up to 125 directly, 126 = next 2 bytes, 127 = next 8 bytes
                long len = b1 & 0x7F;
                if (len == 126) len = in.readUnsignedShort();
                else if (len == 127) len = in.readLong();
                if ((b1 & 0x80) == 0 || len < 0 || len > MAX_FRAME) return null; // browsers always mask
                // Browser messages come with a 4-byte mask.
                byte[] mask = new byte[4];
                in.readFully(mask);
                byte[] payload = new byte[(int) len];
                in.readFully(payload);
                // Unmask the data: XOR each byte with the mask.
                for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
                metrics.bytesIn.addAndGet(payload.length);

                switch (opcode) {
                    case 0x8: return null;                         // close
                    case 0x9: sendFrame(0xA, payload); break;      // ping -> pong
                    case 0xA: break;                               // pong: ignore
                    default:                                       // 0x1 text, 0x0 continuation
                        text.write(payload);
                        if (fin) return text.toString(StandardCharsets.UTF_8);
                }
            }
        }

        /** Writes one unmasked frame. synchronized: several threads may send to the same client. */
        private synchronized void sendFrame(int opcode, byte[] payload) throws IOException {
            ByteArrayOutputStream f = new ByteArrayOutputStream(payload.length + 10);
            f.write(0x80 | opcode);                                // FIN = 1
            if (payload.length < 126) {
                f.write(payload.length);
            } else if (payload.length < 65536) {
                f.write(126);
                f.write(payload.length >> 8);
                f.write(payload.length);
            } else {
                f.write(127);
                for (int shift = 56; shift >= 0; shift -= 8) f.write((int) ((long) payload.length >> shift));
            }
            f.write(payload);
            out.write(f.toByteArray());
            out.flush();
            metrics.bytesOut.addAndGet(payload.length);
        }

        /** Sends one LCP line. If the socket is broken, just drops this client. */
        void sendText(String line) {
            try {
                sendFrame(0x1, line.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                close();
            }
        }

        // ---------------------------------------------------- LCP commands

        private void handleLine(String line) {
            String[] f = TextProtocol.split(line);
            switch (f[0]) {
                case "PING":
                    sendText("PONG");
                    break;
                case "AUTH": {                             // AUTH|token|lastSeq
                    // Check the token. u is the user name, or null if invalid.
                    String u = f.length == 3 ? store.userOf(f[1]) : null;
                    if (u == null) {
                        sendText(TextProtocol.join("ERR", "auth", "", "Please log in again"));
                        return;
                    }
                    // The last message number this client already has
                    long lastSeq = Long.parseLong(f[2]);
                    // Holding the store lock means no new message can slip in between
                    // "send the backlog" and "start receiving live messages".
                    synchronized (store) {
                        user = u;
                        sendText(TextProtocol.join("OK", u));
                        for (Message m : store.after(u, lastSeq)) sendText(m.toLine());
                        // From now on this client gets live messages
                        connections.add(this);
                    }
                    // Show this client on the dashboard.
                    metrics.wsClients.put(id, u + " | WebSocket | " + socket.getRemoteSocketAddress());
                    break;
                }
                case "SEND": {                             // SEND|clientId|to|text
                    // The client must be logged in and send exactly 4 fields
                    if (user == null || f.length != 4) {
                        sendText(TextProtocol.join("ERR", "auth", "", "Not authenticated"));
                        return;
                    }
                    try {
                        // Save the message. A repeated clientId is ignored (no duplicates)
                        Message m = store.send(user, f[1], f[2], f[3], metrics, true);
                        // Tell the sender the message was saved
                        sendText(TextProtocol.join("ACK", f[1], String.valueOf(m.seq()), String.valueOf(m.ts())));
                    } catch (IllegalArgumentException e) {
                        // Bad request: send the reason back
                        sendText(TextProtocol.join("ERR", "send", f[1], e.getMessage()));
                    }
                    break;
                }
                default:
                    sendText(TextProtocol.join("ERR", "send", "", "Unknown command " + f[0]));
            }
        }

        /** Safe to call more than once and from any thread. */
        void close() {
            // Stop sending live messages to this client
            connections.remove(this);
            if (metrics.wsClients.remove(id) != null) metrics.wsClosed.incrementAndGet();
            // Close the TCP connection
            try { socket.close(); } catch (IOException ignored) { }
        }
    }
}
