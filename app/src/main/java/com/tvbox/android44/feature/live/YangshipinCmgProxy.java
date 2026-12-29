package com.tvbox.android44.feature.live;

import android.util.Log;

import com.bu.cc.tv.NativeCmgDecryptor;
import com.tvbox.android44.data.remote.HttpClients;
import com.tvbox.android44.data.remote.YangshipinNativeResolver;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * In-process loopback HTTP proxy for Yangshipin live playback inside TVBox.
 *
 * Endpoints:
 *   GET /play.m3u8?pid=<livepid>&sid=<streamId>&defn=fhd|shd|hd
 *       Resolves the signed playurl (native resolver), fetches the upstream HLS playlist,
 *       rewrites segment lines to /seg?u=<encoded upstream segment url>.
 *   GET /seg?u=<urlencoded upstream ts url>
 *       Downloads the encrypted TS, decrypts with the native CMG runtime (YangshipinTsDecryptor),
 *       returns clear video/mp2t.
 *   GET /health
 *
 * Everything stays inside the TVBox app process; no external server, no WebView.
 */
public final class YangshipinCmgProxy {
    public interface Callback {
        void onStarted(String baseUrl);
        void onError(String message);
    }

    private static final Object LOCK = new Object();
    private static YangshipinCmgProxy sInstance;

    private final ServerSocket server;
    private final int port;
    private final ExecutorService pool;
    private final YangshipinTsDecryptor decryptor;
    private final OkHttpClient client;
    private static final long RESOLVE_TTL_MS = 180000L;   // re-sign every 3 min at most
    private final java.util.HashMap<String, Object[]> resolveCache = new java.util.HashMap<String, Object[]>();
    private final LinkedHashMap<String, byte[]> segCache = new LinkedHashMap<String, byte[]>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > 8;
        }
    };
    private volatile boolean running = true;

    private YangshipinCmgProxy() throws IOException {
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        pool = Executors.newFixedThreadPool(4, new ThreadFactory() {
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "ysp-cmg-proxy");
                t.setDaemon(true);
                return t;
            }
        });
        // playerTag MUST be a 13-digit millisecond epoch timestamp (the runtime derives the
        // CMG update-tag sequence from it). A 16-digit microsecond-ish value makes the wasm
        // skip most decode steps -> only part of each slice is decrypted -> green screen.
        decryptor = new YangshipinTsDecryptor(String.valueOf(System.currentTimeMillis()));
        client = HttpClients.withTimeout(20000);
        pool.submit(new Runnable() {
            @Override public void run() { acceptLoop(); }
        });
    }

    public static YangshipinCmgProxy get() throws IOException {
        synchronized (LOCK) {
            if (sInstance == null) sInstance = new YangshipinCmgProxy();
            return sInstance;
        }
    }

    public static YangshipinCmgProxy peek() { synchronized (LOCK) { return sInstance; } }

    public int port() { return port; }

    public String baseUrl() { return "http://127.0.0.1:" + port; }

    public String playUrl(String pid, String streamId, String defn) {
        return baseUrl() + "/play.m3u8?pid=" + enc(pid) + "&sid=" + enc(streamId) + "&defn=" + enc(defn);
    }

    public void close() {
        running = false;
        try { server.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
        synchronized (LOCK) { if (sInstance == this) sInstance = null; }
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (UnsupportedEncodingException e) { return s; }
    }

    private static String dec(String s) {
        try { return URLDecoder.decode(s == null ? "" : s, "UTF-8"); }
        catch (Exception e) { return s == null ? "" : s; }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = server.accept();
                pool.submit(new Runnable() {
                    @Override public void run() { handle(s); }
                });
            } catch (SocketException e) {
                break;
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    private void handle(Socket sock) {
        try {
            sock.setSoTimeout(15000);
            BufferedReaderDelegate rd = new BufferedReaderDelegate(sock.getInputStream());
            String requestLine = rd.readLine();
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String path = parts[1];
            while (true) {
                String h = rd.readLine();
                if (h == null || h.isEmpty()) break;
            }
            if (path.startsWith("/health")) {
                send(sock, 200, "text/plain", "ok".getBytes("UTF-8"));
            } else if (path.startsWith("/play.m3u8")) {
                handlePlaylist(sock, path);
            } else if (path.startsWith("/seg")) {
                handleSeg(sock, path);
            } else {
                send(sock, 404, "text/plain", "not found".getBytes("UTF-8"));
            }
        } catch (Throwable t) {
            // connection aborted by player is normal
            try { send(sock, 500, "text/plain", ("err: " + t).getBytes("UTF-8")); } catch (Throwable ignored) { }
        } finally {
            try { sock.close(); } catch (IOException ignored) { }
        }
    }

    private void handlePlaylist(Socket sock, String path) throws Exception {
        Map<String, String> q = query(path);
        String pid = q.get("pid"), sid = q.get("sid"), defn = q.get("defn");
        if (pid == null || sid == null) { send(sock, 400, "text/plain", "missing pid/sid".getBytes("UTF-8")); return; }
        if (defn == null) defn = "fhd";
        String cacheKey = pid + "|" + sid + "|" + defn;
        YangshipinNativeResolver.Result r = null;
        synchronized (resolveCache) {
            Object[] ent = resolveCache.get(cacheKey);
            if (ent != null && System.currentTimeMillis() - (Long) ent[1] < RESOLVE_TTL_MS) {
                r = (YangshipinNativeResolver.Result) ent[0];
            }
        }
        if (r == null) {
            Log.i("YspProxy", "resolve request pid=" + pid + " sid=" + sid + " defn=" + defn);
            try {
                r = YangshipinNativeResolver.resolve(pid, sid, defn);
            } catch (Throwable t) {
                Log.e("YspProxy", "resolve failed", t);
                send(sock, 502, "text/plain", ("resolve failed: " + t).getBytes("UTF-8"));
                return;
            }
            Log.i("YspProxy", "resolve ok url=" + r.url.substring(0, Math.min(100, r.url.length())));
            synchronized (resolveCache) { resolveCache.put(cacheKey, new Object[]{r, System.currentTimeMillis()}); }
        }
        String upstream = r.url;
        Response resp = client.newCall(new Request.Builder().url(upstream)
                .header("User-Agent", HttpClients.DEFAULT_UA)
                .header("Referer", "https://www.yangshipin.cn/").build()).execute();
        try {
            if (resp.code() != 200 || resp.body() == null) {
                Log.e("YspProxy", "upstream m3u8 HTTP " + resp.code());
                send(sock, 502, "text/plain", ("upstream HTTP " + resp.code()).getBytes("UTF-8"));
                return;
            }
            String text = resp.body().string();
            if (!text.startsWith("#EXTM3U") && !text.contains("#EXTM3U")) {
                send(sock, 502, "text/plain", "upstream is not m3u8".getBytes("UTF-8"));
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (String line : text.split("\n")) {
                String s = line.trim();
                if (s.isEmpty()) continue;
                if (s.startsWith("#")) { sb.append(line).append('\n'); continue; }
                String abs = java.net.URI.create(upstream).resolve(s).toString();
                sb.append(baseUrl()).append("/seg?u=").append(enc(abs)).append('\n');
            }
            send(sock, 200, "application/vnd.apple.mpegurl", sb.toString().getBytes("UTF-8"));
        } finally {
            resp.close();
        }
    }

    private void handleSeg(Socket sock, String path) throws Exception {
        Map<String, String> q = query(path);
        String u = q.get("u");
        if (u == null || !(u.startsWith("http://") || u.startsWith("https://"))) {
            send(sock, 400, "text/plain", "missing u".getBytes("UTF-8"));
            return;
        }
        byte[] clear;
        synchronized (segCache) { clear = segCache.get(u); }
        if (clear == null) {
            Response resp = client.newCall(new Request.Builder().url(u)
                    .header("User-Agent", HttpClients.DEFAULT_UA)
                    .header("Referer", "https://www.yangshipin.cn/").build()).execute();
            try {
                if (resp.code() != 200 || resp.body() == null) {
                    send(sock, 502, "text/plain", ("upstream HTTP " + resp.code()).getBytes("UTF-8"));
                    return;
                }
                byte[] enc = resp.body().bytes();
                Log.i("YspProxy", "seg fetched " + enc.length + " bytes");
                if (isPlainH264(enc)) {
                    // Some channels are NOT CMG-encrypted: they are plain H.264 HLS. Their SPS has
                    // constraint_set flags 0x00 (67640029 / 67640028), whereas CMG channels carry
                    // 0x01 (67640129). Passing them to the CMG decryptor yields no VCL decodes
                    // (decrypt() -> null -> 502) or garbage. Pass the TS through untouched.
                    clear = enc;
                    Log.i("YspProxy", "seg is plain H.264 (not CMG) - pass through " + clear.length + " bytes");
                } else {
                    clear = decryptor.decrypt(enc);
                    if (clear == null) {
                        Log.e("YspProxy", "decrypt failed len=" + enc.length);
                        send(sock, 502, "text/plain", "decrypt failed".getBytes("UTF-8"));
                        return;
                    }
                    Log.i("YspProxy", "seg decrypted " + clear.length + " bytes");
                }
                synchronized (segCache) { segCache.put(u, clear); }
            } finally {
                resp.close();
            }
        }
        send(sock, 200, "video/mp2t", clear);
    }

    /**
     * Detect a plain (non-CMG) H.264 TS segment: locate the first SPS NAL (type 7) and look at
     * its constraint_set flags byte (the 3rd byte of the NAL). Plain channels have 0x00 there
     * (67640029 / 67640028), CMG-encrypted channels have 0x01 (67640129 / 67640128).
     */
    private static boolean isPlainH264(byte[] ts) {
        int n = Math.min(ts.length, 512 * 1024);
        for (int i = 0; i + 8 < n; i++) {
            if (ts[i] != 0 || ts[i + 1] != 0) continue;
            int sc;
            if (ts[i + 2] == 1) sc = i;
            else if (ts[i + 2] == 0 && ts[i + 3] == 1) sc = i + 1;
            else continue;
            int nal = sc + 3;
            if (nal + 3 >= n) break;
            if ((ts[nal] & 0x1f) == 7) {
                int constraint = ts[nal + 2] & 0xff;
                // Plain channels come in several H.264 profiles: High 0x64 with constraint 0x00
                // (CCTV6/新疆/天津/CETV1: 67640029 / 67640028) or Main 0x4d with 0x40
                // (吉林卫视: 674d4028). CMG-encrypted streams carry the "live video decode"
                // marker in the low two bits (0x01..0x02, e.g. 67640129); plain streams have 0.
                return (constraint & 0x03) == 0;
            }
        }
        return false;
    }

    private static Map<String, String> query(String path) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        int i = path.indexOf('?');
        if (i < 0) return out;
        for (String kv : path.substring(i + 1).split("&")) {
            int e = kv.indexOf('=');
            if (e <= 0) continue;
            out.put(dec(kv.substring(0, e)), dec(kv.substring(e + 1)));
        }
        return out;
    }

    private static void send(Socket sock, int status, String ctype, byte[] body) throws IOException {
        String reason = status == 200 ? "OK" : status == 404 ? "Not Found" : "Error";
        String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + ctype + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream os = sock.getOutputStream();
        os.write(head.getBytes("ASCII"));
        os.write(body);
        os.flush();
    }

    /** Minimal InputStream line reader (ASCII/UTF-8) without external deps. */
    private static final class BufferedReaderDelegate {
        private final InputStream in;
        private final byte[] buf = new byte[4096];
        private int pos, len;

        BufferedReaderDelegate(InputStream in) { this.in = in; }

        String readLine() throws IOException {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            while (true) {
                int c = read();
                if (c < 0) { if (bo.size() == 0) return null; break; }
                if (c == '\n') break;
                if (c != '\r') bo.write(c);
            }
            return bo.toString("UTF-8");
        }

        private int read() throws IOException {
            if (pos >= len) {
                len = in.read(buf);
                pos = 0;
                if (len <= 0) return -1;
            }
            return buf[pos++] & 0xff;
        }
    }
}
