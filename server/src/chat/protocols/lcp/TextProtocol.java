package chat.protocols.lcp;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Protocol B: "LCP/1" (Line Chat Protocol) - our custom application-layer protocol.
 *
 * Every message is ONE line of text carried in one WebSocket text frame:
 *
 *     VERB|field|field|...
 *
 * Each field is percent-encoded (like in URLs), so a field can never contain
 * the separator '|' or a newline. That is what makes the framing unambiguous.
 *
 * Client -> Server
 *     AUTH|token|lastSeq          log in on this socket, ask for messages after lastSeq
 *     SEND|clientId|to|text       send a message
 *     PING                        keep-alive
 * Server -> Client
 *     OK|user                     AUTH accepted
 *     MSG|seq|clientId|from|to|ts|text   a message for you (new or missed)
 *     ACK|clientId|seq|ts         your SEND was stored
 *     ERR|code|clientId|reason    code = "auth" or "send"
 *     PONG
 */
public final class TextProtocol {
    // Only static methods, so nobody should create an object of this class.
    private TextProtocol() {}

    /** Percent-encodes one field. Matches JavaScript's encodeURIComponent closely enough to round-trip. */
    public static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public static String dec(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    /** Builds one protocol line from raw fields. */
    public static String join(String... fields) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < fields.length; i++) {
            if (i > 0) b.append('|');
            b.append(enc(fields[i]));
        }
        return b.toString();
    }

    /** Splits one protocol line back into raw fields. */
    public static String[] split(String line) {
        String[] f = line.split("\\|", -1);
        for (int i = 0; i < f.length; i++) f[i] = dec(f[i]);
        return f;
    }
}
