package chat.perf;

import chat.ChatServer;
import chat.core.Message;
import chat.protocols.lcp.TextProtocol;
import chat.util.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Performance measurements for the report.
 *
 *   java -cp out chat.LoadTest                 start private test servers on this machine, run all tests
 *   java -cp out chat.LoadTest 192.168.1.10    run tests 1 and 2 against a server already running there
 *                                              (run this from a SECOND laptop to include real Wi-Fi)
 *
 * Tests:
 *   1. Latency, protocol A (JSON/HTTP long-poll) vs protocol B (LCP/WebSocket)
 *   2. Scalability: delivery time to a group of 2..50 connected members
 *   3. Additional-feature comparison: throughput with persistence ON vs OFF
 */
public class LoadTest {
    private static final HttpClient HTTP = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    private static final String RUN = "t" + (System.nanoTime() % 100000);   // unique user-name prefix per run

    private static String base, wsUrl;

    public static void main(String[] args) throws Exception {
        boolean local = args.length == 0;
        ChatServer server = null;
        if (local) {
            server = new ChatServer(9080, 9081, Files.createTempDirectory("chat-test"), Path.of("client"), true);
            server.start();
            target("localhost", 9080, 9081);
            System.out.println("Target: private in-process server (loopback, persistence ON)\n");
        } else {
            target(args[0], args.length > 1 ? Integer.parseInt(args[1]) : 8080,
                    args.length > 2 ? Integer.parseInt(args[2]) : 8081);
            System.out.println("Target: " + base + "\n");
        }

        payloadSizes();
        latencyTest();
        scalabilityTest();
        if (local) {
            server.stop();
            persistenceTest();
        }
        System.exit(0);
    }

    private static void target(String host, int httpPort, int wsPort) {
        base = "http://" + host + ":" + httpPort;
        wsUrl = "ws://" + host + ":" + wsPort + "/";
    }

    // ---------------------------------------------------------------- test 0: bytes on the wire

    private static void payloadSizes() {
        Message m = new Message(1234, "lx3k2a-9f8e7d6c", "ahmed", "mona", System.currentTimeMillis(), "Hello, are you free at 5?");
        System.out.println("== Payload size of one delivered message ==");
        System.out.println("Protocol A (JSON body, HTTP headers not counted): " + m.toJson().length() + " bytes");
        System.out.println("Protocol B (LCP line, +2 bytes WebSocket header):  " + (m.toLine().length() + 2) + " bytes\n");
    }

    // ---------------------------------------------------------------- test 1: latency per protocol

    private static void latencyTest() throws Exception {
        final int warmup = 50, n = 300;
        Client a = new Client(RUN + "_a"), b = new Client(RUN + "_b");
        Map<String, Long> sentAt = new ConcurrentHashMap<>();
        LinkedBlockingQueue<Long> arrivals = new LinkedBlockingQueue<>();
        Consumer<String> received = id -> {
            Long t0 = sentAt.remove(id);
            if (t0 != null) arrivals.add(System.nanoTime() - t0);
        };

        // Protocol B: both users on WebSocket.
        a.connectWs(f -> { });
        b.connectWs(f -> { if (f[0].equals("MSG")) received.accept(f[2]); });
        List<Long> ws = new ArrayList<>();
        for (int i = 0; i < warmup + n; i++) {
            String id = "w" + i;
            sentAt.put(id, System.nanoTime());
            a.wsSend(id, b.user, "latency test " + i);
            Long l = arrivals.poll(5, TimeUnit.SECONDS);
            if (l == null) throw new IllegalStateException("message lost: " + id);
            if (i >= warmup) ws.add(l);
        }
        a.closeWs(); b.closeWs();

        // Protocol A: B long-polls, A posts.
        AtomicBoolean running = new AtomicBoolean(true);
        Thread poller = new Thread(() -> {
            long after = b.lastSeq();
            Pattern idP = Pattern.compile("\"id\":\"([^\"]+)\""), seqP = Pattern.compile("\"seq\":(\\d+)");
            while (running.get()) {
                String body;
                try {
                    body = b.get("/api/poll?token=" + b.token + "&after=" + after);
                } catch (RuntimeException e) {
                    return;                             // server stopped: test is over
                }
                Matcher s = seqP.matcher(body);
                while (s.find()) after = Math.max(after, Long.parseLong(s.group(1)));
                Matcher m = idP.matcher(body);
                while (m.find()) received.accept(m.group(1));
            }
        });
        poller.setDaemon(true);
        poller.start();
        Thread.sleep(300);                              // let the first poll get parked on the server
        List<Long> http = new ArrayList<>();
        for (int i = 0; i < warmup + n; i++) {
            String id = "h" + i;
            sentAt.put(id, System.nanoTime());
            a.post("/api/send", "{\"token\":\"" + a.token + "\",\"id\":\"" + id + "\",\"to\":\"" + b.user
                    + "\",\"text\":\"latency test " + i + "\"}");
            Long l = arrivals.poll(5, TimeUnit.SECONDS);
            if (l == null) throw new IllegalStateException("message lost: " + id);
            if (i >= warmup) http.add(l);
        }
        running.set(false);

        System.out.println("== Test 1: end-to-end latency, sender -> server -> recipient (" + n + " messages) ==");
        System.out.println("| Protocol                 | avg ms | median ms | p95 ms |");
        System.out.println("|--------------------------|--------|-----------|--------|");
        System.out.println("| A: JSON / HTTP long-poll | " + stats(http) + " |");
        System.out.println("| B: LCP / WebSocket       | " + stats(ws) + " |\n");
    }

    // ---------------------------------------------------------------- test 2: scalability

    private static void scalabilityTest() throws Exception {
        final int warmup = 20, n = 100;
        System.out.println("== Test 2: scalability, one group message delivered to ALL connected members (" + n + " messages) ==");
        System.out.println("| Connected members | avg ms | median ms | p95 ms |");
        System.out.println("|-------------------|--------|-----------|--------|");
        for (int k : new int[]{2, 10, 25, 50}) {
            String tag = RUN + "_s" + k;
            Client sender = new Client(tag + "_0");
            sender.connectWs(f -> { });
            CountDownLatch[] latch = new CountDownLatch[1];
            List<Client> members = new ArrayList<>();
            StringBuilder csv = new StringBuilder();
            for (int i = 1; i <= k; i++) {
                Client c = new Client(tag + "_" + i);
                c.connectWs(f -> { if (f[0].equals("MSG") && latch[0] != null) latch[0].countDown(); });
                members.add(c);
                csv.append(i > 1 ? "," : "").append(c.user);
            }
            sender.post("/api/group", "{\"token\":\"" + sender.token + "\",\"name\":\"" + tag
                    + "\",\"members\":\"" + csv + "\"}");
            List<Long> times = new ArrayList<>();
            for (int i = 0; i < warmup + n; i++) {
                latch[0] = new CountDownLatch(k);
                long t0 = System.nanoTime();
                sender.wsSend("s" + i, "#" + tag, "scalability test " + i);
                if (!latch[0].await(5, TimeUnit.SECONDS)) throw new IllegalStateException("message lost");
                if (i >= warmup) times.add(System.nanoTime() - t0);
            }
            System.out.printf("| %-17d | %s |%n", k, stats(times));
            sender.closeWs();
            for (Client c : members) c.closeWs();
        }
        System.out.println();
    }

    // ---------------------------------------------------------------- test 3: persistence ON vs OFF

    private static void persistenceTest() throws Exception {
        final int n = 5000;
        System.out.println("== Test 3: additional feature cost, persistence ON vs OFF (" + n + " messages, best of 3) ==");
        System.out.println("| Persistence | messages / second | avg ms per message |");
        System.out.println("|-------------|-------------------|--------------------|");
        for (boolean persist : new boolean[]{true, false}) {
            int port = persist ? 9082 : 9084;                    // fresh ports for each server
            ChatServer s = new ChatServer(port, port + 1, Files.createTempDirectory("chat-test"), Path.of("client"), persist);
            s.start();
            target("localhost", port, port + 1);
            Client a = new Client("pa"), b = new Client("pb");
            CountDownLatch[] latch = new CountDownLatch[1];
            a.connectWs(f -> { });
            b.connectWs(f -> { if (f[0].equals("MSG")) latch[0].countDown(); });
            double best = 0;
            for (int round = 0; round < 4; round++) {            // round 0 is warm-up
                latch[0] = new CountDownLatch(n);
                long t0 = System.nanoTime();
                for (int i = 0; i < n; i++) a.wsSend("p" + round + "_" + i, b.user, "throughput test " + i);
                if (!latch[0].await(60, TimeUnit.SECONDS)) throw new IllegalStateException("messages lost");
                double perSec = n / ((System.nanoTime() - t0) / 1e9);
                if (round > 0) best = Math.max(best, perSec);
            }
            System.out.printf("| %-11s | %17.0f | %18.4f |%n", persist ? "ON (disk)" : "OFF (RAM)", best, 1000 / best);
            s.stop();
        }
        System.out.println();
    }

    // ---------------------------------------------------------------- helpers

    /** "avg | median | p95" in milliseconds. */
    private static String stats(List<Long> nanos) {
        Collections.sort(nanos);
        double avg = nanos.stream().mapToLong(Long::longValue).average().orElse(0) / 1e6;
        double med = nanos.get(nanos.size() / 2) / 1e6;
        double p95 = nanos.get((int) (nanos.size() * 0.95)) / 1e6;
        return String.format("%6.2f | %9.2f | %6.2f", avg, med, p95);
    }

    /** A scripted user: registers, logs in, and can talk both protocols. */
    private static class Client {
        final String user;
        final String token;
        private WebSocket ws;

        Client(String user) {
            this.user = user;
            post("/api/register", "{\"user\":\"" + user + "\",\"pass\":\"test\"}");
            token = Json.parse(post("/api/login", "{\"user\":\"" + user + "\",\"pass\":\"test\"}")).get("token");
        }

        String post(String path, String json) {
            return send(HttpRequest.newBuilder(URI.create(base + path))
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build());
        }

        String get(String path) {
            return send(HttpRequest.newBuilder(URI.create(base + path)).build());
        }

        private String send(HttpRequest req) {
            try {
                return HTTP.send(req, HttpResponse.BodyHandlers.ofString()).body();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        /** Highest seq this user can currently see (so the HTTP test skips old messages). */
        long lastSeq() {
            Matcher m = Pattern.compile("\"seq\":(\\d+)").matcher(get("/api/poll?token=" + token + "&after=0&wait=0"));
            long max = 0;
            while (m.find()) max = Math.max(max, Long.parseLong(m.group(1)));
            return max;
        }

        /** Opens the WebSocket, authenticates, and passes every received LCP line to handler. */
        void connectWs(Consumer<String[]> handler) throws Exception {
            CountDownLatch ok = new CountDownLatch(1);
            ws = HTTP.newWebSocketBuilder().buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
                private final StringBuilder buf = new StringBuilder();

                @Override
                public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                    buf.append(data);
                    if (last) {
                        String[] f = TextProtocol.split(buf.toString());
                        buf.setLength(0);
                        if (f[0].equals("OK")) ok.countDown(); else handler.accept(f);
                    }
                    w.request(1);
                    return null;
                }
            }).join();
            ws.sendText(TextProtocol.join("AUTH", token, "999999999"), true).join();  // skip history
            if (!ok.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("AUTH failed for " + user);
        }

        void wsSend(String id, String to, String text) {
            ws.sendText(TextProtocol.join("SEND", id, to, text), true).join();
        }

        void closeWs() {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
        }
    }
}
