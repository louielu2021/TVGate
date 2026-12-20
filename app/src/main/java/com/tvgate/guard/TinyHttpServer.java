package com.tvgate.guard;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/**
 * 极简 HTTP 服务器：只用 Java 标准 java.net，Android 原生可用。
 * 供手机（局域网 / Tailscale）访问家长页与 API。
 */
public class TinyHttpServer {
    public interface Handler {
        /** 返回 {code, contentType, body} */
        Object[] handle(String method, String path, String rawQuery, String body);
    }

    private final int port;
    private final Handler handler;
    private ServerSocket server;
    private ExecutorService pool;
    private volatile boolean running;

    public TinyHttpServer(int port, Handler handler) {
        this.port = port;
        this.handler = handler;
    }

    public void start() {
        try {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(port));
            pool = Executors.newCachedThreadPool();
            running = true;
            Log.i("TVGate", "HTTP服务启动:" + port);
            while (running) {
                try {
                    final Socket s = server.accept();
                    pool.execute(new Runnable() {
                        @Override public void run() { serve(s); }
                    });
                } catch (Exception e) {
                    if (running) Log.w("TVGate", "accept异常:" + e.getMessage());
                }
            }
        } catch (Exception e) {
            Log.e("TVGate", "HTTP服务启动失败", e);
        }
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        if (pool != null) pool.shutdownNow();
    }

    private void serve(Socket s) {
        try {
            s.setSoTimeout(10000);
            BufferedReader br = new BufferedReader(
                new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = br.readLine();
            if (line == null) { s.close(); return; }
            String[] parts = line.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String target = parts.length > 1 ? parts[1] : "/";

            int qidx = target.indexOf('?');
            String path = qidx >= 0 ? target.substring(0, qidx) : target;
            String query = qidx >= 0 ? target.substring(qidx + 1) : "";

            int contentLen = 0;
            String h;
            while ((h = br.readLine()) != null && !h.isEmpty()) {
                if (h.toLowerCase().startsWith("content-length:")) {
                    try { contentLen = Integer.parseInt(h.split(":")[1].trim()); }
                    catch (Exception ignored) {}
                }
            }
            String body = "";
            if (contentLen > 0) {
                // 【2026-11-29 修复】单次 read 可能只读到部分字节（TCP 分包），
                // 导致 /api/settings、/api/quiz/answer 的 JSON 被截断而解析失败。循环读满。
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[Math.min(contentLen, 4096)];
                int total = 0, n;
                while (total < contentLen && (n = br.read(buf, 0, Math.min(buf.length, contentLen - total))) != -1) {
                    sb.append(buf, 0, n);
                    total += n;
                }
                body = sb.toString();
            }

            Object[] r = handler.handle(method, path, query, body);
            int code = (Integer) r[0];
            String ctype = (String) r[1];
            String resp = (String) r[2];
            String reason = code == 200 ? "OK" : (code == 401 ? "Unauthorized" :
                             (code == 400 ? "Bad Request" : "Error"));
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            OutputStream os = s.getOutputStream();
            os.write(("HTTP/1.1 " + code + " " + reason + "\r\n")
                     .getBytes(StandardCharsets.US_ASCII));
            os.write(("Content-Type: " + ctype + "\r\n").getBytes(StandardCharsets.US_ASCII));
            os.write(("Content-Length: " + out.length + "\r\n").getBytes(StandardCharsets.US_ASCII));
            os.write("Connection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            os.write(out);
            os.flush();
        } catch (Exception e) {
            Log.d("TVGate", "请求处理异常:" + e.getMessage());
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }
}
