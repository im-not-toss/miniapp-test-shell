package dev.miniappshell;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 로컬 번들 서버.
 * 번들을 file:// 이 아니라 http://127.0.0.1 오리진으로 서빙한다 —
 * file:// 에서는 쿠키·스토리지가 실제 오리진과 다르게 동작해
 * 환경 대조가 무효가 되기 때문이다 (env-probe README 주의 사항).
 * HTML 응답에는 호스트 부트스트랩 스크립트를 <head> 직후에 주입해
 * 페이지 스크립트보다 먼저 __appsInTossConstants·__appsInToss가 있게 한다.
 *
 * 번들은 루트가 아니라 /<appName>/ 아래에 마운트한다. 미니앱은 보통
 * 상대 경로로 API를 호출하므로, 루트 서빙이면 상대 경로 호출이 셸
 * 오리진으로 떨어져 깨진다. 번들 파일이 아닌 요청은 apiProxyBase가
 * 설정돼 있으면 그쪽으로 프록시하고, 꺼져 있으면 설정 안내가 담긴
 * 404 JSON을 돌려줘 조용히 죽지 않게 한다. 마운트 밖 절대 경로
 * 에셋(/assets/...)은 파일이 실제로 있으면 기존처럼 서빙한다.
 */
public class ShellServer {

    public interface BootstrapProvider {
        String bootstrapJs();

        String homeHtml();
    }

    private ServerSocket serverSocket;
    private Thread thread;
    private volatile boolean running;
    private File rootDir;
    private File probeFile;
    private BootstrapProvider provider;
    private volatile String mountPath = "app";
    private volatile String apiProxyBase = "";

    public void setRoot(File dir) {
        rootDir = dir;
    }

    /** 번들 마운트 경로(앞뒤 슬래시 없음). 경로 안전 문자만 남긴다. */
    public void setMountPath(String mount) {
        String m = mount == null ? "" : mount.replaceAll("[^A-Za-z0-9_-]", "");
        mountPath = m.isEmpty() ? "app" : m;
    }

    public String mountPath() {
        return mountPath;
    }

    /** 상대 경로 API 프록시 대상. 빈 값이면 프록시를 끈다. */
    public void setApiProxyBase(String base) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        apiProxyBase = b;
    }

    public String apiProxyBase() {
        return apiProxyBase;
    }

    public void setProbeFile(File f) {
        probeFile = f;
    }

    public void setProvider(BootstrapProvider p) {
        provider = p;
    }

    public int start() throws IOException {
        serverSocket = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        running = true;
        thread = new Thread(() -> {
            while (running) {
                try {
                    Socket s = serverSocket.accept();
                    new Thread(() -> handle(s)).start();
                } catch (IOException e) {
                    if (running) e.printStackTrace();
                }
            }
        }, "shell-server");
        thread.setDaemon(true);
        thread.start();
        return serverSocket.getLocalPort();
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
    }

    private void handle(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null) return;
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(),
                            line.substring(colon + 1).trim());
                }
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2 || (!"GET".equals(parts[0]) && !"POST".equals(parts[0]))) {
                sendText(s, 405, "text/plain", "method not allowed");
                return;
            }
            String method = parts[0];
            String rawTarget = parts[1];
            String rawPath = rawTarget;
            String query = "";
            int q = rawPath.indexOf('?');
            if (q >= 0) {
                query = rawPath.substring(q);
                rawPath = rawPath.substring(0, q);
            }
            String path = URLDecoder.decode(rawPath, "UTF-8");
            byte[] body = readBody(in, headers);

            if ("GET".equals(method) && "/__shell/probe.html".equals(path) && probeFile != null) {
                sendFile(s, probeFile, headers, true);
                return;
            }
            if ("GET".equals(method)
                    && ("/__shell/home".equals(path) || ("/".equals(path) && rootDir == null))) {
                String html = provider != null ? provider.homeHtml() : "<html><body>shell</body></html>";
                sendBytes(s, 200, "text/html; charset=utf-8", inject(html).getBytes(StandardCharsets.UTF_8), null);
                return;
            }
            if (rootDir == null) {
                sendNotFound(s, path);
                return;
            }
            // 마운트 아래 경로는 마운트를 벗겨 번들 파일로 찾고, 마운트 밖
            // 절대 경로는 그대로 찾아 기존 에셋 참조를 깨지 않는다.
            String rel = null;
            String mountPrefix = "/" + mountPath;
            if (path.equals(mountPrefix) || path.equals(mountPrefix + "/")) {
                rel = "index.html";
            } else if (path.startsWith(mountPrefix + "/")) {
                rel = path.substring(mountPrefix.length() + 1);
            } else if (path.startsWith("/")) {
                rel = path.substring(1);
            }
            if ("GET".equals(method) && rel != null && !rel.isEmpty()) {
                File target = new File(rootDir, rel);
                if (!target.getCanonicalPath().startsWith(rootDir.getCanonicalPath())) {
                    sendText(s, 403, "text/plain", "forbidden");
                    return;
                }
                if (target.isDirectory()) target = new File(target, "index.html");
                if (target.exists() && target.isFile()) {
                    sendFile(s, target, headers, isHtml(target.getName()));
                    return;
                }
            }
            // 번들 파일이 아니다: 상대 경로 API 호출로 보고 프록시하거나,
            // 프록시가 꺼져 있으면 설정 안내 404를 돌려준다.
            if (!apiProxyBase.isEmpty()) {
                proxy(s, method, rawTarget, headers, body);
            } else {
                sendNotFound(s, path);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private byte[] readBody(InputStream in, Map<String, String> headers) throws IOException {
        String len = headers.get("content-length");
        if (len == null) return new byte[0];
        int n;
        try {
            n = Integer.parseInt(len.trim());
        } catch (NumberFormatException e) {
            return new byte[0];
        }
        if (n <= 0) return new byte[0];
        if (n > 10 * 1024 * 1024) throw new IOException("request body too large: " + n);
        byte[] body = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(body, off, n - off);
            if (r < 0) break;
            off += r;
        }
        if (off == n) return body;
        byte[] trimmed = new byte[off];
        System.arraycopy(body, 0, trimmed, 0, off);
        return trimmed;
    }

    /** 프록시 꺼짐 상태의 404. 상대 경로 API 호출이 조용히 죽지 않게
     * apiProxyBase 설정 방법을 본문에 넣는다. */
    private void sendNotFound(Socket s, String path) throws IOException {
        String json = "{\"ok\":false,\"error\":\"not found: " + jsonEscape(path) + "\","
                + "\"hint\":\"This path is not a bundle file. If the app calls its API "
                + "with a relative path, set apiProxyBase in the shell profile "
                + "(e.g. shellctl profile-set apiProxyBase=https://example.com) "
                + "so the shell proxies it.\"}";
        sendBytes(s, 404, "application/json; charset=utf-8",
                json.getBytes(StandardCharsets.UTF_8), null);
    }

    private static String jsonEscape(String v) {
        return v.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    private void proxy(Socket s, String method, String rawTarget,
                       Map<String, String> headers, byte[] body) throws IOException {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(apiProxyBase + rawTarget);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                String k = e.getKey();
                // 셸 내부 헤더와 홉 단위 헤더는 전달하지 않는다.
                if (k.equals("host") || k.equals("connection") || k.equals("content-length")
                        || k.startsWith("x-shell-")) {
                    continue;
                }
                conn.setRequestProperty(k, e.getValue());
            }
            if (body.length > 0) {
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] respBody = is == null ? new byte[0] : readAll(is);
            String type = conn.getContentType();
            StringBuilder extra = new StringBuilder();
            for (Map.Entry<String, java.util.List<String>> e : conn.getHeaderFields().entrySet()) {
                if (e.getKey() == null) continue;
                String k = e.getKey().toLowerCase();
                if (k.equals("content-length") || k.equals("content-type")
                        || k.equals("connection") || k.equals("transfer-encoding")) {
                    continue;
                }
                for (String v : e.getValue()) {
                    extra.append(e.getKey()).append(": ").append(v).append("\r\n");
                }
            }
            sendBytes(s, code, type == null ? "application/octet-stream" : type,
                    respBody, extra.length() == 0 ? null : extra.toString());
        } catch (Exception e) {
            String json = "{\"ok\":false,\"error\":\"api proxy failed: "
                    + jsonEscape(String.valueOf(e.getMessage()))
                    + "\",\"apiProxyBase\":\"" + jsonEscape(apiProxyBase) + "\"}";
            sendBytes(s, 502, "application/json; charset=utf-8",
                    json.getBytes(StandardCharsets.UTF_8), null);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private boolean isHtml(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".html") || n.endsWith(".htm");
    }

    private String inject(String html) {
        if (provider == null) return html;
        String script = "<script data-shell-bootstrap=\"1\">\n" + provider.bootstrapJs() + "\n</script>";
        String lower = html.toLowerCase();
        int head = lower.indexOf("<head");
        if (head >= 0) {
            int close = html.indexOf('>', head);
            if (close >= 0) return html.substring(0, close + 1) + script + html.substring(close + 1);
        }
        int htmlTag = lower.indexOf("<html");
        if (htmlTag >= 0) {
            int close = html.indexOf('>', htmlTag);
            if (close >= 0) return html.substring(0, close + 1) + script + html.substring(close + 1);
        }
        return script + html;
    }

    private void sendFile(Socket s, File f, Map<String, String> headers, boolean html) throws IOException {
        long len = f.length();
        if (html) {
            byte[] bytes;
            try (InputStream is = new FileInputStream(f)) {
                bytes = readAll(is);
            }
            String body = inject(new String(bytes, StandardCharsets.UTF_8));
            sendBytes(s, 200, "text/html; charset=utf-8",
                    body.getBytes(StandardCharsets.UTF_8), null);
            return;
        }
        String range = headers.get("range");
        long start = 0;
        long end = len - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            try {
                String[] p = range.substring(6).split("-", 2);
                if (!p[0].isEmpty()) start = Long.parseLong(p[0]);
                if (p.length > 1 && !p[1].isEmpty()) end = Long.parseLong(p[1]);
                if (start <= end && start < len) {
                    end = Math.min(end, len - 1);
                    partial = true;
                } else {
                    start = 0;
                    end = len - 1;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        OutputStream out = s.getOutputStream();
        long bodyLen = end - start + 1;
        String head = "HTTP/1.1 " + (partial ? "206 Partial Content" : "200 OK") + "\r\n"
                + "Content-Type: " + mime(f.getName()) + "\r\n"
                + "Content-Length: " + bodyLen + "\r\n"
                + "Accept-Ranges: bytes\r\n"
                + (partial ? "Content-Range: bytes " + start + "-" + end + "/" + len + "\r\n" : "")
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        try (InputStream is = new FileInputStream(f)) {
            long skipped = is.skip(start);
            if (skipped < start) return;
            byte[] buf = new byte[16384];
            long remain = bodyLen;
            while (remain > 0) {
                int n = is.read(buf, 0, (int) Math.min(buf.length, remain));
                if (n < 0) break;
                out.write(buf, 0, n);
                remain -= n;
            }
        }
        out.flush();
    }

    private void sendBytes(Socket s, int code, String type, byte[] body, String extra) throws IOException {
        OutputStream out = s.getOutputStream();
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + (extra == null ? "" : extra)
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 201: return "Created";
            case 204: return "No Content";
            case 301: return "Moved Permanently";
            case 302: return "Found";
            case 304: return "Not Modified";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 500: return "Internal Server Error";
            case 502: return "Bad Gateway";
            default: return "Status";
        }
    }

    private void sendText(Socket s, int code, String type, String text) throws IOException {
        sendBytes(s, code, type, text.getBytes(StandardCharsets.UTF_8), null);
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        boolean any = false;
        while ((c = in.read()) != -1) {
            any = true;
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
        }
        if (!any && bos.size() == 0) return null;
        return bos.toString("UTF-8");
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    static String mime(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html; charset=utf-8";
        if (n.endsWith(".js") || n.endsWith(".mjs")) return "text/javascript; charset=utf-8";
        if (n.endsWith(".css")) return "text/css; charset=utf-8";
        if (n.endsWith(".json")) return "application/json; charset=utf-8";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".woff2")) return "font/woff2";
        if (n.endsWith(".woff")) return "font/woff";
        if (n.endsWith(".ico")) return "image/x-icon";
        if (n.endsWith(".txt")) return "text/plain; charset=utf-8";
        return "application/octet-stream";
    }
}
