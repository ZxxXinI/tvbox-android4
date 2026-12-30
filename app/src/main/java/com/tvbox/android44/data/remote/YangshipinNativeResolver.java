package com.tvbox.android44.data.remote;

import android.os.SystemClock;

import com.bu.cc.tv.NativeYspSigner;

import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Yangshipin (央视频) stream resolver without a browser/WebView.
 * Ported from NativeWasmTv's {@code YangshipinNativeResolver}: pure Java auth/token/live exchange
 * using the prebuilt native signer ({@link NativeYspSigner}) for {@code tokenRnd}/{@code signature}.
 *
 * Flow: auth -> open/token (native tokenRnd) -> get_live_info (native signature)
 * Returns the HLS playurl + extended_param; the TS segments are CMG-encrypted and must be
 * decrypted with {@code NativeCmgDecryptor} (see YangshipinCmgProxy).
 */
public final class YangshipinNativeResolver {
    private static final String API = "https://player-api.yangshipin.cn/v1/player/";
    private static final String TICKET_KEY = "6a70e9ac007ccc384c28a88dfd2211decb66494bca83bd6178f85732b2eacc9594e4e5ab720ec3a43e87b3c72b86192ff0dfea8fa8f47794d8792668438c";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/148.0.0.0 Safari/537.36";

    public static final class Result {
        public final String url;
        public final String playurl;
        public final String extendedParam;
        public final String defn;
        public final String cnlid;
        public final long clockOffsetMs;
        Result(String url, String playurl, String extendedParam, String defn, String cnlid, long offset) {
            this.url = url; this.playurl = playurl; this.extendedParam = extendedParam;
            this.defn = defn; this.cnlid = cnlid; this.clockOffsetMs = offset;
        }
    }

    private YangshipinNativeResolver() {
    }

    /**
     * Resolve a live stream.
     * @param pid      channel livepid (e.g. 600001859)
     * @param streamId channel cnlid for fhd (e.g. 2024078203)
     * @param defn     fhd / shd / hd
     */
    public static Result resolve(String pid, String streamId, String defn) throws Exception {
        if (!NativeYspSigner.ensureLoaded()) throw new IOException("yangshipin native lib not loaded");
        long time = System.currentTimeMillis();
        String definition = YangshipinApiPayload.sanitizeDefinition(defn);
        YangshipinApiPayload payload = YangshipinApiPayload.create(pid, streamId, definition, time);
        JSONObject auth = request(API + "auth", "POST", headers(payload, false), payload.authBody, 9000);
        JSONObject data = auth.optJSONObject("data");
        if (auth.optInt("code", -1) != 0 || data == null || data.optString("token").length() == 0
                || data.optLong("ts") <= 0) {
            throw new IOException("央视频认证未返回 token/时间 code=" + auth.optInt("code", -1));
        }
        long seconds = data.getLong("ts");
        // If the device clock is far off, rebuild the identity from server time.
        if (Math.abs(seconds * 1000L - time) > 60000L) {
            payload = YangshipinApiPayload.create(pid, streamId, definition, seconds * 1000L);
            auth = request(API + "auth", "POST", headers(payload, false), payload.authBody, 9000);
            data = auth.optJSONObject("data");
            if (auth.optInt("code", -1) != 0 || data == null || data.optString("token").length() == 0
                    || data.optLong("ts") <= 0) throw new IOException("央视频校时认证失败");
            seconds = data.getLong("ts");
        }
        long correctedOffset = seconds * 1000L - System.currentTimeMillis();
        String playerToken = data.getString("token");

        String timestamp = String.valueOf(seconds * 1000L);
        String random = NativeYspSigner.tokenRnd(payload.guid, timestamp);
        if (random == null || random.length() == 0) throw new IOException("央视频签名随机数为空");
        String tokenUrl = "https://h5access.yangshipin.cn/web/open/token?yspappid=519748109&guid="
                + encode(payload.guid) + "&vappid=59306155&vsecret=b42702bf7309a179d102f3d51b1add2fda0bc7ada64cb801"
                + "&raw=1&version=v1&ts=" + timestamp + "&rnd=" + encode(random);
        JSONObject token = request(tokenUrl, "GET", headers(payload, false), null, 9000);
        JSONObject tokenData = token.optJSONObject("data");
        if (token.optInt("ret", -1) != 0 || tokenData == null || tokenData.optString("token").length() == 0) {
            throw new IOException("央视频 SDK token 为空 ret=" + token.optInt("ret", -1));
        }

        String body = YangshipinApiPayload.createLiveBody(streamId, pid, payload.guid, payload.liveRandom,
                seconds, definition);
        String sdkInput = YangshipinApiPayload.createSdkInput(body);
        String fullInput = sdkInput + "-" + payload.guid + "-1-" + payload.requestId;
        String signature = NativeYspSigner.signature(payload.guid, tokenData.getString("token"), fullInput);
        if (signature == null || signature.length() == 0) throw new IOException("央视频 SDK 签名为空");

        JSONObject liveHeaders = headers(payload, true);
        liveHeaders.put("yspplayertoken", playerToken);
        liveHeaders.put("yspticket", ticket(pid, seconds, payload));
        liveHeaders.put("seqid", "1");
        liveHeaders.put("request-id", payload.requestId);
        liveHeaders.put("yspsdkinput", sdkInput);
        liveHeaders.put("yspsdksign", signature + "-" + fullInput);
        JSONObject live = request(API + "get_live_info", "POST", liveHeaders, body, 12000);
        data = live.optJSONObject("data");
        String playurl = data == null ? "" : data.optString("playurl");
        if (live.optInt("code", -1) != 0 || !validUrl(playurl)) {
            throw new IOException("央视频接口未返回可用线路 code=" + live.optInt("code", -1));
        }
        String extended = data.optString("extended_param");
        String url = playurl;
        if (extended.length() > 0 && !url.contains(extended)) url += extended;
        return new Result(url, playurl, extended, data.optString("defn", definition),
                data.optString("cnlid", streamId), correctedOffset);
    }

    private static JSONObject request(String url, String method, JSONObject headers, String body, int timeoutMs)
            throws Exception {
        OkHttpClient client = HttpClients.withTimeout(timeoutMs + 2500);
        Request.Builder rb = new Request.Builder().url(url);
        for (java.util.Iterator<String> it = headers.keys(); it.hasNext(); ) {
            String key = it.next();
            rb.header(key, headers.optString(key));
        }
        if ("GET".equals(method)) {
            rb.get();
        } else {
            String ct = headers.optString("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            rb.post(RequestBody.create(MediaType.parse(ct), body == null ? "" : body));
        }
        long start = SystemClock.elapsedRealtime();
        OkHttpClient c = client;
        Response response = null;
        try {
            response = c.newCall(rb.build()).execute();
            int code = response.code();
            ResponseBody rb2 = response.body();
            String text = rb2 == null ? "" : rb2.string();
            if (code != 200) throw new IOException("央视频 HTTP " + code + " " + text.substring(0, Math.min(120, text.length())));
            return new JSONObject(text);
        } finally {
            if (response != null) response.close();
        }
    }

    private static JSONObject headers(YangshipinApiPayload payload, boolean json) throws Exception {
        JSONObject h = new JSONObject();
        h.put("User-Agent", UA);
        h.put("Origin", "https://www.yangshipin.cn");
        h.put("Referer", "https://www.yangshipin.cn/");
        h.put("Accept", "application/json, text/plain, */*");
        h.put("Content-Type", json ? "application/json;charset=UTF-8" : "application/x-www-form-urlencoded;charset=UTF-8");
        h.put("yspappid", "519748109");
        h.put("Cookie", "guid=" + payload.guid + "; versionName=99.99.99; versionCode=999999; vplatform=109; "
                + "platformVersion=Chrome; deviceModel=148; newLogin=1; pc_version=1.1.16; ysp_uinfo_pc=; "
                + "nseqId=1; nrequest-id=" + payload.requestId);
        return h;
    }

    private static String ticket(String pid, long seconds, YangshipinApiPayload p) {
        String plain = pid + "&" + seconds + "&" + p.guid + "&519748109&" + p.ticketRandom;
        StringBuilder value = new StringBuilder(plain.length() * 2);
        for (int i = 0; i < plain.length(); i++) {
            int key = i * 2 + 2 <= TICKET_KEY.length() ? Integer.parseInt(TICKET_KEY.substring(i * 2, i * 2 + 2), 16) : 0;
            int b = plain.charAt(i) ^ key;
            if (b < 16) value.append('0');
            value.append(Integer.toHexString(b));
        }
        return value.toString();
    }

    private static boolean validUrl(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            return ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) && uri.getUserInfo() == null
                    && host != null && (host.equals("ysp.cctv.cn") || host.endsWith(".ysp.cctv.cn"))
                    && uri.getPath().contains(".m3u8");
        } catch (RuntimeException error) {
            return false;
        }
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }
}
