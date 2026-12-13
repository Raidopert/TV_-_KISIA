package com.kisia.tv;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * LeoSearch — встроенный HTTP-сервер и прокси (порт search.js на Java).
 * Каждое соединение обрабатывается в своём потоке — все выборки синхронные.
 *
 *   /                        — index.html (веб-приложение)
 *   /hls.min.js              — hls.js локально (без CDN)
 *   /api/torrents?q=         — rutor.is (HTML → JSON: magnet, размер, сиды)
 *   /api/rutube/search?q=    — Rutube поиск видео
 *   /api/rutube/stream?vid=  — прямая HLS-ссылка через прокси
 *   /api/hls?url=            — HLS-прокси (переписывает m3u8 на себя)
 *   /api/proxy?url=          — прямой прокси потока (Range, Referer)
 *   /torr/...                — ретрансляция на TorrServer (тот же origin → нет CORS)
 */
public class LeoSearchServer {

    private static final String TAG = "LeoSearch";
    private static final String REFERER_RUTUBE = "https://rutube.ru/play/embed/";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";
    private static final String RUTOR_COOKIE = "news=1; redir_ipv6=1";
    public static volatile String torrBase = "http://127.0.0.1:8090";

    private final Context ctx;
    private ServerThread thread;
    private volatile int port = 0;

    public LeoSearchServer(Context ctx) { this.ctx = ctx; }

    public int getPort() { return port; }

    public void start() {
        if (thread != null) return;
        thread = new ServerThread();
        thread.setDaemon(true);
        thread.start();
        long t0 = System.currentTimeMillis();
        while (port == 0 && System.currentTimeMillis() - t0 < 3000) {
            try { Thread.sleep(20); } catch (InterruptedException ignored) {}
        }
    }

    public void stop() {
        if (thread != null) { thread.kill(); thread = null; }
    }

    private class ServerThread extends Thread {
        private java.net.ServerSocket serverSocket;

        @Override public void run() {
            try {
                serverSocket = new java.net.ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new java.net.InetSocketAddress("127.0.0.1", 0));
                port = serverSocket.getLocalPort();
                Log.i(TAG, "LeoSearch on 127.0.0.1:" + port);
                while (!serverSocket.isClosed()) {
                    java.net.Socket client;
                    try { client = serverSocket.accept(); } catch (IOException e) { break; }
                    new Thread(() -> {
                        try { handle(client); } catch (Exception ignored) {}
                    }).start();
                }
            } catch (IOException e) {
                Log.e(TAG, "server dead: " + e);
            }
        }

        void kill() {
            try { serverSocket.close(); } catch (IOException ignored) {}
        }
    }

    // ============ Приём запроса ============
    private void handle(java.net.Socket client) {
        try {
            client.setSoTimeout(90000);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            String req = readLine(in);
            if (req == null || req.isEmpty()) { client.close(); return; }
            String[] parts = req.split(" ");
            String method = parts[0];
            String target = parts.length > 1 ? parts[1] : "/";
            Map<String, String> headers = new HashMap<>();
            String line;
            int contentLen = 0;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0) {
                    String k = line.substring(0, c).trim().toLowerCase();
                    String v = line.substring(c + 1).trim();
                    headers.put(k, v);
                    if (k.equals("content-length")) {
                        try { contentLen = Integer.parseInt(v); } catch (NumberFormatException ignored) {}
                    }
                }
            }
            byte[] body = contentLen > 0 ? readFully(in, contentLen) : new byte[0];
            try {
                route(method, target, headers, body, out);
                out.flush();
            } catch (Exception e) {
                Log.e(TAG, "route error: " + e);
            }
            client.close();
        } catch (Exception e) {
            try { client.close(); } catch (IOException ignored) {}
        }
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\r') continue;
            if (b == '\n') break;
            sb.append((char) b);
        }
        if (b == -1 && sb.length() == 0) return null;
        return sb.toString();
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r == -1) break;
            off += r;
        }
        return buf;
    }

    private static byte[] readStream(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int r;
        while ((r = in.read(buf)) != -1) bos.write(buf, 0, r);
        return bos.toByteArray();
    }

    // ============ Ответы ============
    private void respond(OutputStream out, int code, String ct, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: " + ct + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Access-Control-Allow-Headers: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(body);
    }

    private static String reason(int c) {
        switch (c) {
            case 200: return "OK";
            case 204: return "No Content";
            case 206: return "Partial Content";
            case 400: return "Bad Request";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 502: return "Bad Gateway";
            default: return "Error";
        }
    }

    private void jsonOut(OutputStream out, int code, String json) throws IOException {
        respond(out, code, "application/json; charset=utf-8", b(json));
    }

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private void serveAsset(OutputStream out, String name) throws IOException {
        String mime = name.endsWith(".html") ? "text/html; charset=utf-8"
                : name.endsWith(".js") ? "application/javascript; charset=utf-8"
                : name.endsWith(".png") ? "image/png" : "application/octet-stream";
        try (InputStream is = ctx.getAssets().open("web/" + name)) {
            respond(out, 200, mime, readStream(is));
        } catch (IOException e) {
            respond(out, 404, "text/plain", b("no asset " + name));
        }
    }

    // ============ Роутинг (синхронный, в потоке соединения) ============
    private void route(String method, String target, Map<String, String> headers, byte[] body, OutputStream out) throws IOException {
        if (method.equals("OPTIONS")) { respond(out, 200, "text/plain", new byte[0]); return; }
        String path = target;
        String query = "";
        int qm = target.indexOf('?');
        if (qm >= 0) { path = target.substring(0, qm); query = target.substring(qm + 1); }
        Map<String, String> q = parseQuery(query);

        if (path.equals("/")) { serveAsset(out, "index.html"); return; }
        if (path.equals("/hls.min.js")) { serveAsset(out, "hls.min.js"); return; }
        if (path.equals("/favicon.ico")) { respond(out, 404, "text/plain", b("no")); return; }
        if (path.equals("/ping")) { jsonOut(out, 200, "{\"ok\":true,\"name\":\"leosearch-java\"}"); return; }
        if (path.equals("/logo.png") || path.contains("/assets/")) {
            String name = path.substring(path.lastIndexOf('/') + 1);
            serveAsset(out, "assets/" + name);
            return;
        }

        if (path.equals("/api/torrents")) {
            String quer = q.get("q") != null ? q.get("q") : "";
            if (quer.isEmpty()) { jsonOut(out, 200, "{\"results\":[]}"); return; }
            Fetch r = fetch("https://rutor.is/search/0/1/000/0/" + enc(quer), RUTOR_COOKIE, "https://rutor.is/", null);
            if (r.code != 200) { jsonOut(out, 200, "{\"results\":[],\"error\":\"rutor HTTP " + r.code + "\"}"); return; }
            String results = parseRutor(r.text());
            if (results.equals("[]")) {
                String first = quer.split("\\s+")[0];
                Fetch r2 = fetch("https://rutor.is/search/0/1/000/0/" + enc(first), RUTOR_COOKIE, "https://rutor.is/", null);
                String r2json = r2.code == 200 ? parseRutor(r2.text()) : "[]";
                jsonOut(out, 200, "{\"results\":" + r2json + ",\"note\":\"точная фраза не нашлась, показаны результаты по «" + first + "»\"}");
            } else {
                jsonOut(out, 200, "{\"results\":" + results + "}");
            }
            return;
        }

        if (path.equals("/api/rutube/search")) {
            String quer = q.get("q") != null ? q.get("q") : "";
            if (quer.isEmpty()) { jsonOut(out, 200, "{\"results\":[]}"); return; }
            String page = q.get("page") != null ? q.get("page") : "1";
            Fetch r = fetch("https://rutube.ru/api/search/video/?query=" + enc(quer) + "&st=v&target=search_video&page=" + page,
                    null, "https://rutube.ru/", "application/json");
            if (r.code != 200) { jsonOut(out, 200, "{\"error\":\"Rutube search HTTP " + r.code + "\",\"results\":[]}"); return; }
            jsonOut(out, 200, parseRutubeSearch(r.text()));
            return;
        }

        if (path.equals("/api/rutube/stream")) {
            String vid = q.get("vid") != null ? q.get("vid") : "";
            if (!vid.matches("[a-f0-9]{32}")) { jsonOut(out, 400, "{\"error\":\"bad vid\"}"); return; }
            Fetch r = fetch("https://rutube.ru/api/play/options/" + vid + "/?format=json",
                    null, REFERER_RUTUBE + vid, "application/json");
            if (r.code != 200) { jsonOut(out, 200, "{\"error\":\"play/options HTTP " + r.code + "\"}"); return; }
            String m3u8 = extractBalancer(r.text());
            if (m3u8 == null) { jsonOut(out, 200, "{\"error\":\"нет стрима (возможно, дрянской регион/DRM)\"}"); return; }
            jsonOut(out, 200, "{\"stream\":\"http://127.0.0.1:" + port + "/api/hls?url=" + enc(m3u8)
                    + "\",\"origin\":\"" + m3u8 + "\",\"vid\":\"" + vid + "\"}");
            return;
        }

        if (path.equals("/api/hls")) {
            String url = q.get("url") != null ? q.get("url") : "";
            if (!url.startsWith("http")) { respond(out, 400, "text/plain", b("url?")); return; }
            // Балансировщик Rutube плавуче отдаёт 403 — ретраим до 3 раз с паузой
            Fetch r = null;
            for (int attempt = 0; attempt < 3; attempt++) {
                r = fetch(url, null, REFERER_RUTUBE, "*/*");
                if (r.code == 200) break;
                Log.w(TAG, "hls attempt " + attempt + " code " + r.code + " " + url.substring(0, Math.min(70, url.length())));
                if (r.code != 403 && r.code != 429 && r.code != 404) break; // ретраим только плавающие ошибки
                try { Thread.sleep(700L * (attempt + 1)); } catch (InterruptedException ie) { break; }
            }
            if (r == null || r.code != 200) { respond(out, 502, "text/plain", b("upstream " + (r != null ? r.code : 0) + " after retries")); return; }
            hlsProxyData(out, url, r);
            return;
        }

        if (path.equals("/api/proxy")) {
            String url = q.get("url") != null ? q.get("url") : "";
            if (!url.startsWith("http")) { respond(out, 400, "text/plain", b("url?")); return; }
            streamProxy(out, url, headers);
            return;
        }

        // /torr/* — ретрансляция на TorrServer: /torr/torrents → http://127.0.0.1:8090/torrents
        if (path.startsWith("/torr/")) {
            String sub = path.substring("/torr".length());
            if (sub.isEmpty()) sub = "/";
            relayToTorr(out, method, torrBase + sub, headers, body);
            return;
        }

        respond(out, 404, "text/plain", b("not found"));
    }

    // ============ Синхронный HTTP-запрос (с gzip и редиректами) ============
    private static class Fetch {
        int code;
        byte[] data;
        String text() { return new String(data, StandardCharsets.UTF_8); }
    }

    private static Fetch fetch(String url, String cookie, String referer, String accept) {
        Fetch f = new Fetch();
        String u = url;
        for (int redirect = 0; redirect < 5; redirect++) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(u).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", UA);
                conn.setRequestProperty("Accept", accept != null ? accept : "*/*");
                conn.setRequestProperty("Accept-Encoding", "gzip, deflate");
                if (cookie != null) conn.setRequestProperty("Cookie", cookie);
                if (referer != null) conn.setRequestProperty("Referer", referer);
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    InputStream es = conn.getErrorStream();
                    if (es != null) readStream(es);
                    if (loc == null || loc.isEmpty()) { f.code = code; return f; }
                    u = new URL(new URL(u), loc).toString();
                    continue;
                }
                InputStream raw = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                String encd = conn.getContentEncoding();
                InputStream in = raw;
                if (encd != null && encd.toLowerCase(Locale.US).contains("gzip") && raw != null) in = new GZIPInputStream(raw);
                else if (encd != null && encd.toLowerCase(Locale.US).contains("deflate") && raw != null)
                    in = new InflaterInputStream(raw, new Inflater(true));
                f.code = code;
                f.data = in != null ? readStream(in) : new byte[0];
                return f;
            } catch (Exception e) {
                f.code = 0;
                f.data = new byte[0];
                return f;
            }
        }
        f.code = 504;
        return f;
    }

    // ============ rutor.is парсер: строки таблицы → JSON ============
    private static String parseRutor(String html) {
        StringBuilder out = new StringBuilder("[");
        Pattern rowP = Pattern.compile("<tr[^>]*class=\"(?:gai|tum)\"[^>]*>[\\s\\S]*?</tr>");
        Pattern tdP = Pattern.compile("<td[^>]*>[\\s\\S]*?</td>");
        Pattern magnetP = Pattern.compile("href=\"(magnet:\\?[^\" ]+)\"");
        Pattern aP = Pattern.compile("<a[^>]*href=\"(/torrent/\\d+/[^\"]*)\"[^>]*>([\\s\\S]*?)</a>");
        Pattern spanP = Pattern.compile("(green|red)\"[^>]*>([\\s\\S]*?)</span>");
        Matcher rows = rowP.matcher(html);
        boolean first = true;
        while (rows.find()) {
            String row = rows.group();
            Matcher tds = tdP.matcher(row);
            String[] td = new String[6];
            int n = 0;
            while (tds.find() && n < 6) td[n++] = tds.group();
            if (n < 5) continue;
            String magnet = null;
            Matcher m = magnetP.matcher(td[1]);
            if (m.find()) magnet = m.group(1);
            Matcher ta = aP.matcher(td[1]);
            String href = null, title = null;
            if (ta.find()) { href = ta.group(1); title = ta.group(2); }
            if (magnet == null && href == null) continue;
            String seeds = "0", leech = "0";
            Matcher sp = spanP.matcher(td[4]);
            while (sp.find()) {
                if (sp.group(1).equals("green")) seeds = sp.group(2);
                else leech = sp.group(2);
            }
            if (!first) out.append(',');
            first = false;
            out.append("{\"title\":\"").append(esc(title != null ? strip(title) : "без названия"))
               .append("\",\"size\":\"").append(esc(strip(td[3])))
               .append("\",\"seeds\":\"").append(esc(strip(seeds)))
               .append("\",\"leech\":\"").append(esc(strip(leech)))
               .append("\",\"magnet\":").append(magnet != null ? "\"" + esc(magnet) + "\"" : "null")
               .append(",\"page\":").append(href != null ? "\"https://rutor.is" + esc(href) + "\"" : "null")
               .append('}');
        }
        out.append(']');
        return out.toString();
    }

    private static String strip(String s) {
        return s.replaceAll("<[^>]+>", "").replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&quot;", "\"").replace("&#39;", "'").trim();
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ").replace("\t", " ");
    }

    // ============ Rutube: поиск → JSON ============
    private static String parseRutubeSearch(String json) {
        StringBuilder out = new StringBuilder("{\"results\":[");
        // Вытаскиваем блоки результатов: id, title, duration, thumbnail_url, author
        Pattern itemP = Pattern.compile("\\{\"id\":\\s*\"([a-f0-9]{32})\"[\\s\\S]*?\"title\":\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        Pattern nextItemP = Pattern.compile("\\{\"id\":\\s*\"[a-f0-9]{32}\"");
        Matcher m = itemP.matcher(json);
        boolean first = true;
        while (m.find()) {
            String id = m.group(1);
            String title = unesc(m.group(2));
            // блок до следующего результата (внутри есть вложенные "id" от author — они не матчат 32-hex-маску)
            Matcher nm = nextItemP.matcher(json);
            int blockEnd = json.length();
            if (nm.find(m.end())) blockEnd = nm.start();
            String block = json.substring(m.start(), blockEnd);
            long dur = 0;
            Matcher dm = Pattern.compile("\"duration\":\\s*(\\d+)").matcher(block);
            if (dm.find()) { try { dur = Long.parseLong(dm.group(1)); } catch (NumberFormatException ignored) {} }
            String thumb = "";
            Matcher tm = Pattern.compile("\"thumbnail_url\":\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(block);
            if (tm.find()) thumb = unesc(tm.group(1));
            if (!first) out.append(',');
            first = false;
            out.append("{\"id\":\"").append(id).append("\",\"title\":\"").append(esc(title))
               .append("\",\"duration\":\"").append(fmtDur(dur)).append("\",\"thumb\":\"").append(esc(thumb))
               .append("\",\"is_live\":false}");
        }
        out.append("]}");
        return out.toString();
    }

    private static String unesc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'n': sb.append(' '); break;
                    case 't': sb.append(' '); break;
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'u':
                        if (i + 4 < s.length()) {
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (NumberFormatException e) { sb.append(n); }
                        } else sb.append(n);
                        break;
                    default: sb.append(n);
                }
            } else sb.append(c);
        }
        return sb.toString();
    }

    private static String fmtDur(long sec) {
        long h = sec / 3600, m = sec % 3600 / 60, s = sec % 60;
        return (h > 0 ? h + ":" : "") + String.format(Locale.US, "%02d:%02d", m, s);
    }

    // ============ Rutube: balancer m3u8 из play/options ============
    private static String extractBalancer(String json) {
        Matcher m = Pattern.compile("\"default\"\\s*:\\s*\"(https?://[^\"]+\\.m3u8[^\"]*)\"").matcher(json);
        if (m.find()) return m.group(1);
        m = Pattern.compile("\"hls\"\\s*:\\s*\"(https?://[^\"]+\\.m3u8[^\"]*)\"").matcher(json);
        if (m.find()) return m.group(1);
        m = Pattern.compile("(https?://[^\"]+\\.m3u8[^\"]*)").matcher(json);
        if (m.find()) return m.group(1);
        return null;
    }

    // ============ HLS-прокси: m3u8 переписываем на себя, сегменты байтами ============
    private void hlsProxy(OutputStream out, String target) throws IOException {
        Fetch r = fetch(target, null, REFERER_RUTUBE, "*/*");
        if (r.code != 200) { respond(out, 502, "text/plain", b("upstream " + r.code)); return; }
        hlsProxyData(out, target, r);
    }

    private void hlsProxyData(OutputStream out, String target, Fetch r) throws IOException {
        String body = r.text();
        boolean isManifest = target.contains(".m3u8") || body.contains("#EXTM3U") || body.contains("#EXT-X");
        if (!isManifest) {
            respond(out, 200, "video/mp2t", r.data);
            return;
        }
        String baseDir = target.substring(0, target.lastIndexOf('/') + 1);
        int hostEnd = target.indexOf('/', 8);
        String hostPart = hostEnd > 0 ? target.substring(0, hostEnd + 1) : target;
        StringBuilder sb = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) { sb.append(line); }
            else {
                String abs = t.startsWith("http") ? t
                        : t.startsWith("/") ? hostPart + t.substring(1)
                        : baseDir + t;
                sb.append("http://127.0.0.1:").append(port).append("/api/hls?url=").append(enc(abs));
            }
            sb.append('\n');
        }
        respond(out, 200, "application/vnd.apple.mpegurl; charset=utf-8", b(sb.toString()));
    }

    // ============ Стрим-прокси (Range) ============
    private void streamProxy(OutputStream out, String target, Map<String, String> reqHeaders) throws IOException {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(target).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Referer", REFERER_RUTUBE);
            conn.setRequestProperty("Accept", "*/*");
            String range = reqHeaders.get("range");
            if (range != null) conn.setRequestProperty("Range", range);
            int code = conn.getResponseCode();
            if (code >= 400) { respond(out, 502, "text/plain", b("upstream " + code)); return; }
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
            for (String k : new String[]{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"}) {
                String v = conn.getHeaderField(k);
                if (v != null) head.append(k).append(": ").append(v).append("\r\n");
            }
            head.append("Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n");
            out.write(head.toString().getBytes(StandardCharsets.UTF_8));
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) { out.write(buf, 0, n); out.flush(); }
            }
        } catch (Exception e) {
            try { respond(out, 502, "text/plain", b("proxy error: " + e.getMessage())); } catch (IOException ignored) {}
        }
    }

    // ============ TorrServer-ретрансляция ============
    private void relayToTorr(OutputStream out, String method, String dest, Map<String, String> headers, byte[] body) throws IOException {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(dest).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(90000);
            if (body.length > 0) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.getOutputStream().write(body);
                conn.getOutputStream().flush();
            }
            String range = headers.get("range");
            if (range != null) conn.setRequestProperty("Range", range);
            int code = conn.getResponseCode();
            if (code == -1) { jsonOut(out, 200, "{\"error\":\"TorrServer на " + torrBase + " недоступен\"}"); return; }
            String ct = conn.getContentType() != null ? conn.getContentType() : "application/json";
            if (dest.contains("/play/")) {
                // видео-поток — стримим чанками (Range работает)
                StringBuilder head = new StringBuilder();
                head.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
                for (String k : new String[]{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"}) {
                    String v = conn.getHeaderField(k);
                    if (v != null) head.append(k).append(": ").append(v).append("\r\n");
                }
                head.append("Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n");
                out.write(head.toString().getBytes(StandardCharsets.UTF_8));
                try (InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
                    if (in != null) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) != -1) { out.write(buf, 0, n); out.flush(); }
                    }
                }
            } else {
                byte[] respBody = readStream(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                respond(out, code, ct, respBody);
            }
        } catch (Exception e) {
            jsonOut(out, 200, "{\"error\":\"TorrServer на " + torrBase + " недоступен (" + e.getMessage() + ")\"}");
        }
    }

    // ============ утилиты ============
    private static Map<String, String> parseQuery(String query) {
        Map<String, String> q = new HashMap<>();
        if (query == null || query.isEmpty()) return q;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) q.put(dec(pair.substring(0, eq)), dec(pair.substring(eq + 1)));
            else if (!pair.isEmpty()) q.put(dec(pair), "");
        }
        return q;
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("%7E", "~");
        } catch (Exception e) { return s; }
    }

    private static String dec(String s) {
        try { return java.net.URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }
}
