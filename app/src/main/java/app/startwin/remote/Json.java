package app.startwin.remote;

import java.util.*;

/** Small JSON reader/writer so the protocol code runs without Android. */
final class Json {
    private final String s;
    private int i;
    private Json(String s) { this.s = s; }

    static Object parse(String text) {
        Json p = new Json(text);
        return p.value(0);
    }

    private void ws() {
        while (i < s.length() && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == '\0')) i++;
    }

    private Object value(int depth) {
        if (depth > 32) throw new IllegalArgumentException("JSON too deep");
        ws();
        char c = s.charAt(i);
        if (c == '{') {
            i++;
            Map<String, Object> m = new LinkedHashMap<>();
            while (true) {
                ws();
                if (s.charAt(i) == '}') { i++; return m; }
                if (s.charAt(i) == ',') { i++; continue; }
                String k = string();
                ws();
                if (s.charAt(i++) != ':') throw new IllegalArgumentException("expected :");
                m.put(k, value(depth + 1));
            }
        }
        if (c == '[') {
            i++;
            List<Object> l = new ArrayList<>();
            while (true) {
                ws();
                if (s.charAt(i) == ']') { i++; return l; }
                if (s.charAt(i) == ',') { i++; continue; }
                l.add(value(depth + 1));
            }
        }
        if (c == '"') return string();
        int start = i;
        while (i < s.length() && ",]} \r\n\t".indexOf(s.charAt(i)) < 0) i++;
        if (start == i) throw new IllegalArgumentException("bad JSON");
        String word = s.substring(start, i);
        return word.equals("null") ? null : word;
    }

    private String string() {
        if (s.charAt(i++) != '"') throw new IllegalArgumentException("expected string");
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c == '\\') {
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': b.append('\n'); break;
                    case 't': b.append('\t'); break;
                    case 'r': b.append('\r'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                    default: b.append(e);
                }
            } else b.append(c);
        }
    }

    static String write(Object o) {
        StringBuilder b = new StringBuilder();
        write(b, o);
        return b.toString();
    }

    private static void write(StringBuilder b, Object o) {
        if (o == null) b.append("null");
        else if (o instanceof Boolean || o instanceof Number) b.append(o);
        else if (o instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                if (!first) b.append(',');
                first = false;
                write(b, String.valueOf(e.getKey()));
                b.append(':');
                write(b, e.getValue());
            }
            b.append('}');
        } else if (o instanceof List) {
            b.append('[');
            boolean first = true;
            for (Object v : (List<?>) o) {
                if (!first) b.append(',');
                first = false;
                write(b, v);
            }
            b.append(']');
        } else {
            b.append('"');
            for (char c : o.toString().toCharArray()) {
                if (c == '"' || c == '\\') b.append('\\').append(c);
                else if (c < 32 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c));
                else b.append(c);
            }
            b.append('"');
        }
    }
}
