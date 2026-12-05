package chat.util;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Tiny JSON helper so the project needs no external libraries.
 * It can (1) quote strings for output and (2) parse a FLAT object
 * such as {"user":"ali","after":12} into a Map of strings.
 * That is all Protocol A (JSON over HTTP) needs.
 */
public final class Json {
    private Json() {}

    /** Returns s as a JSON string literal, with quotes and escapes. */
    public static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"':  b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n");  break;
                case '\r': b.append("\\r");  break;
                case '\t': b.append("\\t");  break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /** ["a","b"] from a list of strings. */
    public static String array(List<String> items) {
        return items.stream().map(Json::quote).collect(Collectors.joining(",", "[", "]"));
    }

    /** Parses a flat JSON object. Values (strings, numbers, booleans) are returned as strings. */
    public static Map<String, String> parse(String s) {
        Map<String, String> map = new HashMap<>();
        int[] pos = {0};
        int n = s.length();
        while (true) {
            int q = s.indexOf('"', pos[0]);            // start of the next key
            if (q < 0) break;
            pos[0] = q;
            String key = readString(s, pos);
            while (pos[0] < n && (Character.isWhitespace(s.charAt(pos[0])) || s.charAt(pos[0]) == ':')) pos[0]++;
            if (pos[0] >= n) break;
            String value;
            if (s.charAt(pos[0]) == '"') {
                value = readString(s, pos);
            } else {                                   // number / true / false / null
                int j = pos[0];
                while (j < n && s.charAt(j) != ',' && s.charAt(j) != '}') j++;
                value = s.substring(pos[0], j).trim();
                pos[0] = j;
            }
            map.put(key, value);
        }
        return map;
    }

    /** Reads a quoted string starting at pos[0] (which must point at the opening quote). */
    private static String readString(String s, int[] pos) {
        StringBuilder b = new StringBuilder();
        int i = pos[0] + 1;
        while (i < s.length() && s.charAt(i) != '"') {
            char c = s.charAt(i++);
            if (c != '\\' || i >= s.length()) { b.append(c); continue; }
            char e = s.charAt(i++);
            switch (e) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u':
                    b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                    break;
                default: b.append(e);                  // \" \\ \/
            }
        }
        pos[0] = i + 1;                                // skip closing quote
        return b.toString();
    }
}
