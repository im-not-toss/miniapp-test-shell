package dev.miniappshell;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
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

    public void setRoot(File dir) {
        rootDir = dir;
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
            s.setSoTimeout(15000);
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
            if (parts.length < 2 || !"GET".equals(parts[0])) {
                sendText(s, 405, "text/plain", "method not allowed");
                return;
            }
            String rawPath = parts[1];
            int q = rawPath.indexOf('?');
            if (q >= 0) rawPath = rawPath.substring(0, q);
            String path = URLDecoder.decode(rawPath, "UTF-8");

            if ("/__shell/probe.html".equals(path) && probeFile != null) {
                sendFile(s, probeFile, headers, true);
                return;
            }
            if ("/__shell/home".equals(path) || ("/".equals(path) && rootDir == null)) {
                String html = provider != null ? provider.homeHtml() : "<html><body>shell</body></html>";
                sendBytes(s, 200, "text/html; charset=utf-8", inject(html).getBytes(StandardCharsets.UTF_8), null);
                return;
            }
            if (rootDir == null) {
                sendText(s, 404, "text/plain", "no bundle loaded");
                return;
            }
            File target = new File(rootDir, path.substring(1));
            if (!target.getCanonicalPath().startsWith(rootDir.getCanonicalPath())) {
                sendText(s, 403, "text/plain", "forbidden");
                return;
            }
            if (target.isDirectory()) target = new File(target, "index.html");
            if (!target.exists() || !target.isFile()) {
                sendText(s, 404, "text/plain", "not found: " + path);
                return;
            }
            sendFile(s, target, headers, isHtml(target.getName()));
        } catch (Exception e) {
            e.printStackTrace();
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
        String head = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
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
