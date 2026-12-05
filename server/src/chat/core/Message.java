package chat.core;

import chat.protocols.lcp.TextProtocol;
import chat.util.Json;

/**
 * One chat message. Immutable.
 *
 * seq  - number given by the server (1, 2, 3 ...). Defines the global order and
 *        lets a client say "send me everything after seq N" when it reconnects.
 * id   - random id chosen by the SENDING client. If the client retries the same
 *        message, the id is the same, so the server can ignore the duplicate.
 * to   - a user name, or a group name starting with '#'.
 */
public record Message(long seq, String id, String from, String to, long ts, String text) {

    public boolean isGroup() {
        return to.startsWith("#");
    }

    /** Protocol A encoding: a JSON object. */
    public String toJson() {
        return "{\"seq\":" + seq + ",\"id\":" + Json.quote(id) + ",\"from\":" + Json.quote(from)
                + ",\"to\":" + Json.quote(to) + ",\"ts\":" + ts + ",\"text\":" + Json.quote(text) + "}";
    }

    /** Protocol B encoding: one LCP line (also used as the on-disk format). */
    public String toLine() {
        return TextProtocol.join("MSG", String.valueOf(seq), id, from, to, String.valueOf(ts), text);
    }

    /** Reverse of toLine(). */
    public static Message fromFields(String[] f) {
        return new Message(Long.parseLong(f[1]), f[2], f[3], f[4], Long.parseLong(f[5]), f[6]);
    }
}
