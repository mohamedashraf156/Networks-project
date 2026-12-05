package chat.core;

import chat.metrics.Metrics;
import chat.protocols.lcp.TextProtocol;
import chat.util.Json;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The single source of truth: users, groups and every message.
 *
 * Both protocols call the same methods here, so the delivery guarantees are
 * implemented once:
 *   - no loss:        a message is written to disk before it is acknowledged,
 *                     and stays stored until every recipient has fetched it.
 *   - no duplication: (sender, clientId) is remembered; a retry returns the
 *                     original message instead of storing a second copy.
 *   - ordering:       all methods are synchronized, so seq numbers are handed
 *                     out one at a time and listeners see messages in order.
 *
 * Persistence (additional feature 1) uses three append-only text files in data/:
 *   users.txt      user|salt|sha256(salt+password)
 *   groups.txt     #group|member,member,...
 *   messages.log   one LCP "MSG|..." line per message
 *   tokens.txt     token|user   (so phones stay logged in when the server restarts)
 */
public class ChatStore {
    private static final String NAME = "[A-Za-z0-9_]{1,20}";

    private final Map<String, String[]> users = new TreeMap<>();        // user -> {salt, hash}
    private final Map<String, Set<String>> groups = new TreeMap<>();    // #group -> members
    private final List<Message> messages = new ArrayList<>();           // index i holds seq i+1
    private final Map<String, Message> byClientId = new HashMap<>();    // "from:id" -> message
    private final Map<String, String> tokens = new ConcurrentHashMap<>(); // login token -> user
    private final List<Consumer<Message>> listeners = new ArrayList<>();

    private final boolean persist;
    private final Path dir;
    private BufferedWriter messageLog;

    public ChatStore(Path dir, boolean persist) throws IOException {
        this.dir = dir;
        this.persist = persist;
        if (!persist) return;
        Files.createDirectories(dir);
        load();
        messageLog = Files.newBufferedWriter(dir.resolve("messages.log"), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    // ---------------------------------------------------------------- persistence

    /** Reads the three files back into memory when the server starts. */
    private void load() throws IOException {
        for (String line : readLines("users.txt")) {
            String[] f = TextProtocol.split(line);
            if (f.length == 3) users.put(f[0], new String[]{f[1], f[2]});
        }
        for (String line : readLines("groups.txt")) {
            String[] f = TextProtocol.split(line);
            if (f.length == 2) groups.put(f[0], new TreeSet<>(Arrays.asList(f[1].split(","))));
        }
        for (String line : readLines("tokens.txt")) {
            String[] f = TextProtocol.split(line);
            if (f.length == 2 && users.containsKey(f[1])) tokens.put(f[0], f[1]);
        }
        for (String line : readLines("messages.log")) {
            try {
                Message m = Message.fromFields(TextProtocol.split(line));
                // Re-number so that "index = seq - 1" always holds, even if a line was damaged.
                m = new Message(messages.size() + 1, m.id(), m.from(), m.to(), m.ts(), m.text());
                messages.add(m);
                byClientId.put(m.from() + ":" + m.id(), m);
            } catch (RuntimeException e) {
                System.err.println("Skipping damaged log line: " + line);
            }
        }
        System.out.println("Loaded " + users.size() + " users, " + groups.size() + " groups, "
                + messages.size() + " messages from " + dir.toAbsolutePath());
    }

    private List<String> readLines(String file) throws IOException {
        Path p = dir.resolve(file);
        return Files.exists(p) ? Files.readAllLines(p, StandardCharsets.UTF_8) : List.of();
    }

    private void appendLine(String file, String line) {
        if (!persist) return;
        try {
            Files.writeString(dir.resolve(file), line + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("Could not write " + file, e);
        }
    }

    // ---------------------------------------------------------------- users

    private static String hash(String salt, String password) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest((salt + password).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Creates an account. Throws IllegalArgumentException with a readable reason on bad input. */
    public synchronized void register(String user, String password) {
        if (user == null || !user.matches(NAME))
            throw new IllegalArgumentException("User name must be 1-20 letters, digits or _");
        if (password == null || password.length() < 3)
            throw new IllegalArgumentException("Password must be at least 3 characters");
        if (users.containsKey(user))
            throw new IllegalArgumentException("That user name is taken");
        String salt = UUID.randomUUID().toString().substring(0, 8);
        String h = hash(salt, password);
        users.put(user, new String[]{salt, h});
        appendLine("users.txt", TextProtocol.join(user, salt, h));
    }

    /** Returns a new session token, or null if the user name / password is wrong. */
    public synchronized String login(String user, String password) {
        String[] rec = users.get(user);
        if (rec == null || password == null || !rec[1].equals(hash(rec[0], password))) return null;
        String token = UUID.randomUUID().toString();
        tokens.put(token, user);
        appendLine("tokens.txt", TextProtocol.join(token, user));
        return token;
    }

    /** Which user owns this token? null if the token is unknown (e.g. server restarted). */
    public String userOf(String token) {
        return token == null ? null : tokens.get(token);
    }

    // ---------------------------------------------------------------- groups (additional feature 2)

    public synchronized String createGroup(String creator, String name, List<String> members) {
        if (name == null || !name.matches(NAME))
            throw new IllegalArgumentException("Group name must be 1-20 letters, digits or _");
        String key = "#" + name;
        if (groups.containsKey(key)) throw new IllegalArgumentException("That group already exists");
        Set<String> set = new TreeSet<>();
        set.add(creator);
        for (String m : members) if (users.containsKey(m)) set.add(m);
        if (set.size() < 2) throw new IllegalArgumentException("Pick at least one other member");
        groups.put(key, set);
        appendLine("groups.txt", TextProtocol.join(key, String.join(",", set)));
        return key;
    }

    /** JSON list of everyone this user can talk to. */
    public synchronized String contactsJson(String me) {
        StringBuilder g = new StringBuilder("[");
        for (Map.Entry<String, Set<String>> e : groups.entrySet()) {
            if (!e.getValue().contains(me)) continue;
            if (g.length() > 1) g.append(',');
            g.append("{\"name\":").append(Json.quote(e.getKey()))
             .append(",\"members\":").append(Json.array(new ArrayList<>(e.getValue()))).append('}');
        }
        return "{\"me\":" + Json.quote(me) + ",\"users\":" + Json.array(new ArrayList<>(users.keySet()))
                + ",\"groups\":" + g + "]}";
    }

    // ---------------------------------------------------------------- messages

    /** Is this user the sender or one of the recipients of m? */
    public synchronized boolean canSee(String user, Message m) {
        if (m.from().equals(user) || m.to().equals(user)) return true;
        Set<String> members = groups.get(m.to());
        return members != null && members.contains(user);
    }

    /**
     * Stores a message and pushes it to everyone who is listening.
     * Called by BOTH protocol front-ends.
     *
     * @return the stored message. If (from, clientId) was already stored, the
     *         ORIGINAL message is returned and nothing new is saved (de-duplication).
     */
    public synchronized Message send(String from, String clientId, String to, String text,
                                     Metrics metrics, boolean viaWebSocket) {
        if (clientId == null || clientId.isEmpty()) throw new IllegalArgumentException("Missing id");
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Empty message");
        if (text.length() > 4000) throw new IllegalArgumentException("Message too long");

        Message old = byClientId.get(from + ":" + clientId);
        if (old != null) {                       // a retry of something we already have
            metrics.duplicates.incrementAndGet();
            return old;
        }
        if (to == null) throw new IllegalArgumentException("Missing recipient");
        if (to.startsWith("#")) {
            Set<String> members = groups.get(to);
            if (members == null || !members.contains(from))
                throw new IllegalArgumentException("You are not in group " + to);
        } else if (!users.containsKey(to)) {
            throw new IllegalArgumentException("Unknown user " + to);
        }

        Message m = new Message(messages.size() + 1, clientId, from, to, System.currentTimeMillis(), text);
        if (persist) {
            try {                                // 1. write to disk first ...
                messageLog.write(m.toLine());
                messageLog.newLine();
                messageLog.flush();
            } catch (IOException e) {
                throw new IllegalStateException("Could not save message", e);
            }
        }
        messages.add(m);                         // 2. ... then keep it in memory ...
        byClientId.put(from + ":" + clientId, m);
        (viaWebSocket ? metrics.messagesWs : metrics.messagesHttp).incrementAndGet();
        for (Consumer<Message> l : listeners) l.accept(m);   // 3. ... push to WebSocket clients ...
        notifyAll();                             // 4. ... and wake up long-polling HTTP clients.
        return m;
    }

    /** Every message this user may see with seq greater than afterSeq, in order. */
    public synchronized List<Message> after(String user, long afterSeq) {
        List<Message> out = new ArrayList<>();
        for (int i = (int) Math.max(0, afterSeq); i < messages.size(); i++) {
            Message m = messages.get(i);
            if (canSee(user, m)) out.add(m);
        }
        return out;
    }

    /** Like after(), but if there is nothing yet, waits up to timeoutMs for a new message (long polling). */
    public synchronized List<Message> waitAfter(String user, long afterSeq, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        List<Message> out = after(user, afterSeq);
        while (out.isEmpty()) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) break;
            try { wait(left); } catch (InterruptedException e) { break; }
            out = after(user, afterSeq);
        }
        return out;
    }

    /** Registers a callback that runs (in order, under the store lock) for every new message. */
    public synchronized void addListener(Consumer<Message> l) {
        listeners.add(l);
    }

    public synchronized int messageCount() { return messages.size(); }
    public synchronized int userCount() { return users.size(); }
}
