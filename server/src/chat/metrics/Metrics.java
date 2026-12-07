package chat.metrics;

import chat.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Live server statistics, shown on /dashboard.html and returned by GET /metrics.
 * Counters are AtomicLong because many client threads update them at once.
 */
public class Metrics {
    private final long startedAt = System.currentTimeMillis();

    public final AtomicLong wsOpened = new AtomicLong();     // WebSocket connections ever accepted
    public final AtomicLong wsClosed = new AtomicLong();     // WebSocket connections that ended
    public final AtomicLong httpRequests = new AtomicLong();
    public final AtomicLong messagesWs = new AtomicLong();   // chat messages received via protocol B
    public final AtomicLong messagesHttp = new AtomicLong(); // chat messages received via protocol A
    public final AtomicLong duplicates = new AtomicLong();   // retried messages that were ignored
    public final AtomicLong bytesIn = new AtomicLong();
    public final AtomicLong bytesOut = new AtomicLong();

    /** Currently open WebSocket clients: connection id -> description. */
    public final Map<String, String> wsClients = new ConcurrentHashMap<>();
    /** Long-polling clients: user -> last time we heard from them. */
    private final Map<String, Long> httpLastSeen = new ConcurrentHashMap<>();
    /** Long-polling clients: user -> number of poll requests currently held open. */
    private final Map<String, Integer> httpPolling = new ConcurrentHashMap<>();
    private static final long HTTP_GRACE_MS = 3_000;   // gap allowed between two polls

    // Rates, recomputed once per second by the sampler thread.
    private volatile long msgsPerSec, inPerSec, outPerSec;

    public Metrics() {
        Thread t = new Thread(this::sampleLoop, "metrics-sampler");
        t.setDaemon(true);
        t.start();
    }

    private long totalMessages() {
        return messagesWs.get() + messagesHttp.get();
    }

    /** Every second: rate = (counter now) - (counter one second ago). */
    private void sampleLoop() {
        long m = 0, in = 0, out = 0;
        while (true) {
            try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
            long m2 = totalMessages(), in2 = bytesIn.get(), out2 = bytesOut.get();
            msgsPerSec = m2 - m; inPerSec = in2 - in; outPerSec = out2 - out;
            m = m2; in = in2; out = out2;
        }
    }

    // ---- HTTP clients have no permanent socket. A user counts as connected while one of
    // ---- their polls is held open, or if they were seen in the last 3 s (between two polls).

    public void httpSeen(String user) {
        httpLastSeen.put(user, System.currentTimeMillis());
    }

    public void pollStarted(String user) {
        httpSeen(user);
        httpPolling.merge(user, 1, Integer::sum);
    }

    public void pollEnded(String user) {
        httpSeen(user);
        httpPolling.computeIfPresent(user, (u, n) -> n > 1 ? n - 1 : null);
    }

    private List<String> activeHttpUsers() {
        long now = System.currentTimeMillis();
        List<String> users = new ArrayList<>();
        httpLastSeen.forEach((u, t) -> {
            if (httpPolling.containsKey(u) || now - t < HTTP_GRACE_MS) users.add(u);
        });
        return users;
    }

    public String toJson(int storedMessages, int registeredUsers) {
        List<String> clients = new ArrayList<>(wsClients.values());
        List<String> http = activeHttpUsers();
        for (String u : http) clients.add(u + " | HTTP long-poll");
        return "{\"uptimeSec\":" + (System.currentTimeMillis() - startedAt) / 1000
                + ",\"activeConnections\":" + clients.size()
                + ",\"wsConnections\":" + wsClients.size()
                + ",\"httpClients\":" + http.size()
                + ",\"wsOpened\":" + wsOpened + ",\"wsClosed\":" + wsClosed
                + ",\"httpRequests\":" + httpRequests
                + ",\"messagesTotal\":" + totalMessages()
                + ",\"messagesWs\":" + messagesWs + ",\"messagesHttp\":" + messagesHttp
                + ",\"duplicatesIgnored\":" + duplicates
                + ",\"msgsPerSec\":" + msgsPerSec
                + ",\"bytesIn\":" + bytesIn + ",\"bytesOut\":" + bytesOut
                + ",\"bytesInPerSec\":" + inPerSec + ",\"bytesOutPerSec\":" + outPerSec
                + ",\"storedMessages\":" + storedMessages
                + ",\"registeredUsers\":" + registeredUsers
                + ",\"clients\":" + Json.array(clients) + "}";
    }
}
