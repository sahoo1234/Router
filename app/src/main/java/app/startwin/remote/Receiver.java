package app.startwin.remote;

/*
 * G-MScreen control protocol client.
 * Protocol facts from https://github.com/jorgediez/ha-viark (docs/PROTOCOL.md, MIT).
 */
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.InflaterInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

final class Receiver implements Closeable {
    interface Listener { void changed(int type); void lost(String why); }

    static final class Failure extends IOException {
        final int status;
        Failure(String message, int status) { super(message); this.status = status; }
    }

    private static final int MAX_BODY = 4 * 1024 * 1024;
    private final Listener listener;
    private final Map<Integer, BlockingQueue<Object[]>> waiters = new ConcurrentHashMap<>();
    private Socket socket;
    private DataInputStream in;
    private OutputStream out;
    private volatile boolean open;
    private ScheduledExecutorService keepalive;
    boolean useJson = true;
    String model = "";
    int platform;
    /** Flag bits 3-4: the original app treats 2 as "streaming switched off". */
    int sat2ip;
    long timeoutMs = 8000;
    private volatile int lastRequest;

    Receiver(Listener listener) { this.listener = listener; }

    static byte[] frame(byte[] body) {
        byte[] head = String.format(Locale.US, "Start%07dEnd", body.length).getBytes(StandardCharsets.US_ASCII);
        byte[] all = Arrays.copyOf(head, head.length + body.length);
        System.arraycopy(body, 0, all, head.length, body.length);
        return all;
    }

    /** Returns model name, flags from the 108-byte identity block, or null if it is not one. */
    static Object[] identity(byte[] block, int length) {
        if (length != 108) return null;
        byte[] p = new byte[108];
        for (int i = 0; i < 108; i++) p[i] = (byte) (block[107 - i] ^ 0x5B);
        if (!new String(p, 0, 12, StandardCharsets.US_ASCII).equals("39WwijOog54a")) return null;
        int end = 20;
        while (end < 52 && p[end] != 0) end++;
        return new Object[] { new String(p, 20, end - 20, StandardCharsets.US_ASCII).trim(), p[84] & 0xFF, p[72] & 0xFF };
    }

    /** Receivers announce themselves on UDP 25860; we only listen. */
    static List<Map<String, Object>> discover(int millis) throws IOException {
        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        try (DatagramSocket s = new DatagramSocket(null)) {
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(25860));
            long end = System.currentTimeMillis() + millis;
            byte[] buf = new byte[512];
            while (System.currentTimeMillis() < end) {
                s.setSoTimeout((int) Math.max(1, end - System.currentTimeMillis()));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { break; }
                Object[] id = identity(p.getData(), p.getLength());
                if (id == null) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ip", p.getAddress().getHostAddress());
                m.put("model", id[0]);
                found.put((String) m.get("ip"), m);
            }
        }
        return new ArrayList<>(found.values());
    }

    void connect(String host, int port) throws IOException {
        socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 6000);
            socket.setSoTimeout(8000);
            in = new DataInputStream(socket.getInputStream());
            out = socket.getOutputStream();
            String login = xmlHead() + "<Command request=\"998\"><data>StarTwin Remote</data><uuid>startwin-remote-app</uuid></Command>";
            send(login.getBytes(StandardCharsets.UTF_8));
            byte[] block = new byte[108];
            in.readFully(block);
            Object[] id = identity(block, 108);
            if (id == null) throw new Failure("not a G-MScreen receiver", -2);
            int flags = (Integer) id[1];
            if ((flags & 1) != 0) throw new Failure("receiver is full", -3);
            model = (String) id[0];
            platform = (Integer) id[2];
            sat2ip = (flags >> 3) & 3;
            useJson = (flags & 0x40) != 0;
            socket.setSoTimeout(0);
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        open = true;
        Thread reader = new Thread(this::readLoop, "receiver-reader");
        reader.setDaemon(true);
        reader.start();
        keepalive = Executors.newSingleThreadScheduledExecutor();
        keepalive.scheduleWithFixedDelay(() -> {
            try { post(26, null); } catch (IOException ignored) { }
        }, 10, 10, TimeUnit.SECONDS);
    }

    private static String xmlHead() {
        return "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>";
    }

    private synchronized void send(byte[] body) throws IOException {
        out.write(frame(body));
        out.flush();
    }

    private void readLoop() {
        try {
            byte[] head = new byte[16];
            while (open) {
                in.readFully(head);
                if (head[0] != 'G' || head[1] != 'C' || head[2] != 'D' || head[3] != 'H') {
                    StringBuilder hex = new StringBuilder("bad header");
                    for (byte x : head) hex.append(String.format(" %02x", x & 0xFF));
                    throw new IOException(hex.toString());
                }
                ByteBuffer b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
                int length = b.getInt(4), type = b.getInt(8), status = b.getInt(12);
                if (length < 0 || length > MAX_BODY) throw new IOException("bad length");
                byte[] raw = new byte[length];
                in.readFully(raw);
                if (type >= 2000 && type < 3000) { listener.changed(type); continue; }
                BlockingQueue<Object[]> q = waiters.get(type);
                if (q != null) q.offer(new Object[] { status, raw });
            }
        } catch (IOException e) {
            boolean wasOpen = open;
            close();
            if (wasOpen) listener.lost("#" + lastRequest + " " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " " + e.getMessage()));
        }
    }

    private byte[] encode(int request, Map<String, String> item, Map<String, String> fields) {
        if (useJson) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("request", String.valueOf(request));
            if (fields != null) body.putAll(fields);
            if (item != null) body.put("array", Collections.singletonList(item));
            return Json.write(body).getBytes(StandardCharsets.UTF_8);
        }
        StringBuilder inner = new StringBuilder();
        if (fields != null) fields.forEach((k, v) -> tag(inner, k, v));
        if (item != null) {
            inner.append("<parm>");
            item.forEach((k, v) -> tag(inner, k, v));
            inner.append("</parm>");
        }
        String open = xmlHead() + "<Command request=\"" + request + "\"";
        String xml = inner.length() == 0 ? open + " />" : open + ">" + inner + "</Command>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }

    private static void tag(StringBuilder b, String k, String v) {
        String safe = v.replace("&", "&amp;").replace("<", "&lt;");
        b.append('<').append(k).append('>').append(safe).append("</").append(k).append('>');
    }

    private void post(int request, Map<String, String> item) throws IOException {
        if (!open) throw new Failure("not connected", -1);
        if (request != 26) lastRequest = request;
        send(encode(request, item, null));
    }

    /** Sends a request and waits for the reply of the same type. */
    private synchronized List<Map<String, String>> ask(int request, Map<String, String> item, Map<String, String> fields)
            throws IOException {
        if (!open) throw new Failure("not connected", -1);
        BlockingQueue<Object[]> q = new LinkedBlockingQueue<>();
        waiters.put(request, q);
        try {
            lastRequest = request;
            send(encode(request, item, fields));
            Object[] reply = q.poll(timeoutMs, TimeUnit.MILLISECONDS);
            if (reply == null) throw new Failure("timeout", 5);
            int status = (Integer) reply[0];
            if (status != 0) throw new Failure("request " + request + " failed", status);
            return decode((byte[]) reply[1]);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure("interrupted", -1);
        } finally {
            waiters.remove(request);
        }
    }

    private List<Map<String, String>> decode(byte[] raw) throws IOException {
        List<Map<String, String>> records = new ArrayList<>();
        if (raw.length == 0) return records;
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        try (InputStream z = new InflaterInputStream(new ByteArrayInputStream(raw))) {
            byte[] buf = new byte[4096];
            for (int n; (n = z.read(buf)) > 0; ) {
                plain.write(buf, 0, n);
                if (plain.size() > MAX_BODY) throw new IOException("reply too large");
            }
        }
        try {
            if (useJson) {
                Object o = Json.parse(plain.toString("UTF-8"));
                for (Object r : o instanceof List ? (List<?>) o : Collections.singletonList(o)) {
                    if (!(r instanceof Map)) continue;
                    Map<String, String> m = new LinkedHashMap<>();
                    ((Map<?, ?>) r).forEach((k, v) -> m.put(String.valueOf(k), clean(v)));
                    records.add(m);
                }
            } else {
                DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
                f.setExpandEntityReferences(false);
                String xml = plain.toString("UTF-8");
                if (xml.contains("<!DOCTYPE")) throw new IOException("unexpected DOCTYPE");
                Element root = f.newDocumentBuilder()
                        .parse(new ByteArrayInputStream(xml.trim().getBytes(StandardCharsets.UTF_8))).getDocumentElement();
                NodeList parms = root.getElementsByTagName("parm");
                if (parms.getLength() == 0) records.add(children(root));
                for (int i = 0; i < parms.getLength(); i++) records.add(children((Element) parms.item(i)));
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("unreadable reply", e);
        }
        return records;
    }

    private static Map<String, String> children(Element e) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling())
            if (n instanceof Element) m.put(n.getNodeName(), clean(n.getTextContent()));
        return m;
    }

    private static String clean(Object v) {
        return v == null ? "" : v.toString().replaceAll("^[\\x00-\\x20]+|[\\x00-\\x20]+$", "");
    }

    private static Map<String, String> map(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    /** Pages through the list 100 at a time until the receiver has no more. */
    List<Map<String, String>> channels() throws IOException {
        int total = -1;
        try {
            List<Map<String, String>> info = ask(15, null, null);
            if (!info.isEmpty()) total = Integer.parseInt(info.get(0).get("ChannelNum"));
        } catch (Failure | NumberFormatException ignored) { }
        List<Map<String, String>> all = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int from = 0; from < 20000 && (total < 0 || from < total); from += 100) {
            int to = total < 0 ? from + 99 : Math.min(from + 99, total - 1);
            List<Map<String, String>> page;
            try {
                page = ask(0, null, map("FromIndex", "" + from, "ToIndex", "" + to));
            } catch (Failure e) {
                if (all.isEmpty()) throw e;
                break;
            }
            int before = all.size();
            for (Map<String, String> c : page) {
                // Older XML receivers say ProgramId/ProgramName instead of ServiceID/ServiceName.
                alias(c, "ServiceID", "ProgramId");
                alias(c, "ServiceName", "ProgramName");
                String id = c.get("ServiceID");
                if (id != null && seen.add(id)) all.add(c);
            }
            if (all.size() == before) break;
        }
        if (all.isEmpty() && total != 0) {
            // Say what came back so an unknown firmware can be diagnosed from a screenshot.
            List<Map<String, String>> first = ask(0, null, map("FromIndex", "0", "ToIndex", "99"));
            String fields = first.isEmpty() ? "empty" : String.join(",", first.get(0).keySet());
            throw new Failure("no channels: " + (useJson ? "JSON " : "XML ") + "total=" + total + " " + fields, -6);
        }
        return all;
    }

    private static void alias(Map<String, String> m, String name, String other) {
        if (!m.containsKey(name) && m.containsKey(other)) m.put(name, m.get(other));
    }

    String playing() throws IOException {
        List<Map<String, String>> r = ask(3, null, null);
        return r.isEmpty() ? "" : r.get(0).getOrDefault("Data", "");
    }

    void tune(String id, String radio) throws IOException {
        ask(1000, map("TvState", radio, "ProgramId", id), null);
    }

    String streamUrl(String id, String radio) throws IOException {
        if (sat2ip == 2) throw new Failure("streaming is off", -7);
        Map<String, String> item = map("TvState", radio, "ProgramId", id);
        // The original app adds these for transcoding platforms; without them the box hangs up.
        if (platform == 32 || platform == 71 || platform == 72 || platform == 74) {
            item.put("iResolutionRatio", "1");
            item.put("iBitrate", "0");
        }
        List<Map<String, String>> r = ask(1009, item, null);
        String url = r.isEmpty() ? "" : r.get(0).getOrDefault("url", "");
        if (url.isEmpty()) throw new Failure("no stream", -4);
        return url;
    }

    void stopStream() throws IOException { post(1012, null); }
    void key(int code) throws IOException { post(1040, map("KeyValue", "" + code)); }
    void power() throws IOException { post(1041, null); }

    @Override public void close() {
        open = false;
        if (keepalive != null) keepalive.shutdownNow();
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
    }
}
