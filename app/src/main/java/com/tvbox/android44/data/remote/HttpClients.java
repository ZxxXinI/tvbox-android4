package com.tvbox.android44.data.remote;

import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.common.AppExecutors;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.CipherSuite;
import okhttp3.ConnectionSpec;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 统一 HTTP 入口：OkHttp 3.12 冻结分支（API 9+，自带 API19 TLS1.2 兼容处理）。
 * 禁止在别处再建 HttpURLConnection 或混入 OkHttp 4/5。
 */
public final class HttpClients {

    public static final String DEFAULT_UA = "okhttp/3.12.13";
    /** 豆瓣系域名需浏览器 UA + Referer（API 与图片 CDN 均校验）。 */
    private static final String DOUBAN_UA =
            "Mozilla/5.0 (Linux; Android 4.4.4) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Version/4.0 Chrome/33.0.0.0 Mobile Safari/537.36";

    private static OkHttpClient base;

    private HttpClients() {
    }

    public static void init(AppExecutors executors) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectionSpecs(connectionSpecs(android.os.Build.VERSION.SDK_INT))
                .connectTimeout(AppConstants.HTTP_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(AppConstants.HTTP_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(AppConstants.HTTP_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .followSslRedirects(true);
        // Some pre-Android-8 firmwares lack ISRG Root X1 in their system trust store.
        // Keep hostname verification and both trust managers' certificate validation.
        if (android.os.Build.VERSION.SDK_INT < 26) {
            try (java.io.InputStream root = com.tvbox.android44.app.TvBoxApp.get()
                    .getResources().openRawResource(com.tvbox.android44.R.raw.isrg_root_x1)) {
                javax.net.ssl.X509TrustManager trustManager = LegacyCertificateTrust.fromRoot(root);
                javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getInstance("TLS");
                context.init(null, new javax.net.ssl.TrustManager[]{trustManager}, null);
                builder.sslSocketFactory(Tls12SocketFactory.wrap(context.getSocketFactory(),
                        android.os.Build.VERSION.SDK_INT), trustManager);
            } catch (java.security.GeneralSecurityException | IOException e) {
                android.util.Log.e("HttpClients", "Legacy root setup failed; using system trust", e);
                javax.net.ssl.SSLSocketFactory tls12 = Tls12SocketFactory.createIfNecessary(
                        android.os.Build.VERSION.SDK_INT);
                javax.net.ssl.X509TrustManager system = systemDefaultTrustManager();
                if (tls12 != null && system != null) builder.sslSocketFactory(tls12, system);
            }
        }
        base = builder
                .addInterceptor(new Interceptor() {
                    @Override
                    public Response intercept(Chain chain) throws IOException {
                        Request r = chain.request();
                        String host = r.url().host();
                        boolean douban = host.contains("douban");
                        if (douban && r.header("Referer") == null) {
                            r = r.newBuilder()
                                    .header("Referer", "https://m.douban.com/")
                                    .header("Origin", "https://m.douban.com")
                                    .build();
                        }
                        if (r.header("User-Agent") == null) {
                            r = r.newBuilder()
                                    .header("User-Agent", douban ? DOUBAN_UA : DEFAULT_UA)
                                    .build();
                        }
                        return chain.proceed(r);
                    }
                })
                .build();
    }

    static List<ConnectionSpec> connectionSpecs(int sdkInt) {
        ConnectionSpec modern = ConnectionSpec.MODERN_TLS;
        if (sdkInt < 20) {
            // Jelly Bean and KitKat support these ECDSA suites, but not ECDSA with AES-GCM.
            // OkHttp 3.12 omits both from its default list.
            List<CipherSuite> suites = new ArrayList<>(modern.cipherSuites());
            suites.add(CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA);
            suites.add(CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA);
            modern = new ConnectionSpec.Builder(modern)
                    .cipherSuites(suites.toArray(new CipherSuite[0]))
                    .build();
        }
        return Arrays.asList(modern, ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT);
    }

    /** 系统默认信任锚（仅用于配合自定义 SSLSocketFactory，校验行为不变）。 */
    private static javax.net.ssl.X509TrustManager systemDefaultTrustManager() {
        try {
            javax.net.ssl.TrustManagerFactory tmf =
                    javax.net.ssl.TrustManagerFactory.getInstance(
                            javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((java.security.KeyStore) null);
            for (javax.net.ssl.TrustManager tm : tmf.getTrustManagers()) {
                if (tm instanceof javax.net.ssl.X509TrustManager) {
                    return (javax.net.ssl.X509TrustManager) tm;
                }
            }
        } catch (Exception ignored) {
            // 获取失败时调用方回退系统默认 SSLSocketFactory
        }
        return null;
    }

    /** 共享连接池与分发器的派生客户端（自定义整体超时）。 */
    public static OkHttpClient withTimeout(long timeoutMs) {
        return base.newBuilder()
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build();
    }

    public static OkHttpClient client() {
        return base;
    }
}
