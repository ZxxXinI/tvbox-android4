package com.tvbox.android44.data.repository;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tvbox.android44.common.AppExecutors;
import com.tvbox.android44.data.local.BuiltInSources;
import com.tvbox.android44.data.remote.HttpClients;
import com.tvbox.android44.domain.model.ApiLine;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Process-wide, signed default catalog. Only verified and persisted data becomes active. */
public final class VideoSourceCatalogRepository {
    private static final String URL = "http://120.46.147.127/tvbox/sources.json";
    static final long MAX_BYTES = 128 * 1024L;
    private static final long RETRY_DELAY = TimeUnit.MINUTES.toMillis(15);
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String PUBLIC_KEY =
            "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAp+JLogMI"
            + "IWMjh16O+cH+fetXeCtxHEn3G//nzhOr80YNN61u1SFIJzfbyeaY"
            + "9PCk1wk4hu9NcrBNJvD/UJOxWOIWOTsy+XdHEdjrgXAymhCJ2Zuj"
            + "ZNog93Lr2vql+Cd59tAOAn1ZpeflJAPmxIZbJkVxIO9gZlPYaGed"
            + "wmGofpiQxdmDGBBuS0uWSFAZPMEkUHQ2enHsT1If+dPvbYg37mGR"
            + "QqxWAGD7yZfnfhf6yEdsuCBRlHBQwMvw+j6h9Q5FAaC2c5Z56hLw"
            + "7+L8kkRn3cA+lfhE18ECBxrOiEE+E9Ba4bGtHkEjRoATAxIUZ31y"
            + "zsk1rH5wz9iu1CiRwC9cZG2L6+6kNEIQfj1PGN4AxsqV9mWDt2V/"
            + "Gu58H+bgBuiMhYEjzqRDGybrkwCLkjl9o3yZHnHDfBtJl1Ud2W5u"
            + "awKRWtSFB1/UFG0UcZiIkSmLW+upSXbFNOfWP/0vTN+H4foooX9p"
            + "PihA6gL7ZOaypgrvRcEpM5/hLL8r0qsxdGqBAgMBAAE=";

    private final AppExecutors executors;
    private final SharedPreferences prefs;
    private final HttpUrl endpoint;
    private final OkHttpClient client;
    private final PublicKey key;
    private volatile List<ApiLine> defaults = Collections.unmodifiableList(BuiltInSources.all());
    private volatile boolean loaded;
    // Snapshot, retry state and preferences are handled by the single disk executor.
    private Snapshot snapshot;
    private boolean inFlight;
    private long lastAttempt = -1;
    private final List<Runnable> checkCallbacks = new ArrayList<>();

    public VideoSourceCatalogRepository(AppExecutors executors, SharedPreferences prefs) {
        this(executors, prefs, HttpUrl.get(URL), productionKey());
    }

    VideoSourceCatalogRepository(AppExecutors executors, SharedPreferences prefs, HttpUrl endpoint, PublicKey key) {
        this.executors = executors;
        this.prefs = prefs;
        this.endpoint = endpoint;
        this.key = key;
        client = HttpClients.withTimeout(6000).newBuilder()
                .followRedirects(false).followSslRedirects(false).build();
        executors.disk().execute(this::loadCache);
    }

    public List<ApiLine> defaults() { return defaults; }

    public void whenCacheLoaded(Runnable callback) {
        if (loaded) callback.run();
        else executors.disk().execute(() -> executors.main(callback));
    }

    private void loadCache() {
        try {
            String envelope = prefs.getString("envelope", null);
            if (envelope != null) {
                Catalog catalog = verify(envelope, key);
                snapshot = new Snapshot(catalog, envelope, safeEtag(prefs.getString("etag", null)),
                        prefs.getString("checked_day", ""));
                defaults = catalog.sources;
            }
        } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
            // A broken cache is treated as a first install.
        } finally {
            loaded = true;
        }
    }

    public void checkForUpdates() {
        checkForUpdates(null);
    }

    public void checkForUpdates(Runnable onChecked) {
        executors.disk().execute(() -> {
            if (onChecked != null) checkCallbacks.add(onChecked);
            beginCheck(today(), SystemClock.elapsedRealtime());
            if (!inFlight) deliverCheckCallbacks();
        });
    }

    void beginCheck(String day, long elapsed) {
        if (inFlight || (snapshot != null && day.equals(snapshot.day))
                || (lastAttempt >= 0 && elapsed - lastAttempt < RETRY_DELAY)) return;
        inFlight = true;
        lastAttempt = elapsed;
        Snapshot previous = snapshot;
        executors.network().execute(() -> {
            Snapshot next = null;
            try {
                next = fetch(previous, day);
            } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
                // Keep serving the existing defaults on any fetch or validation failure.
            } finally {
                Snapshot result = next;
                executors.disk().execute(() -> finishCheck(result));
            }
        });
    }

    private void finishCheck(Snapshot next) {
        try {
            if (next != null && prefs.edit().putString("envelope", next.envelope)
                    .putString("etag", next.etag).putString("checked_day", next.day).commit()) {
                snapshot = next;
                defaults = next.catalog.sources;
                lastAttempt = -1;
            }
        } finally {
            inFlight = false;
            deliverCheckCallbacks();
        }
    }

    private void deliverCheckCallbacks() {
        for (Runnable callback : checkCallbacks) executors.main(callback);
        checkCallbacks.clear();
    }

    private Snapshot fetch(Snapshot previous, String day) throws IOException, GeneralSecurityException {
        Request.Builder request = new Request.Builder().url(endpoint).header("Cache-Control", "no-cache");
        if (previous != null && previous.etag != null) request.header("If-None-Match", previous.etag);
        try (Response response = client.newCall(request.build()).execute()) {
            if (response.code() == 304 && previous != null && previous.etag != null) {
                return new Snapshot(previous.catalog, previous.envelope, previous.etag, day);
            }
            if (response.code() != 200) return null;
            ResponseBody body = response.body();
            if (body == null || body.contentLength() > MAX_BYTES || body.source().request(MAX_BYTES + 1)) {
                throw new IOException("Invalid catalog response size");
            }
            String envelope = body.source().readUtf8();
            Catalog catalog = verify(envelope, key);
            if (previous != null) {
                if (catalog.revision < previous.catalog.revision) return null;
                if (catalog.revision == previous.catalog.revision) {
                    if (!catalog.content.equals(previous.catalog.content)) return null;
                    return new Snapshot(previous.catalog, previous.envelope, safeEtag(response.header("ETag")), day);
                }
            }
            return new Snapshot(catalog, envelope, safeEtag(response.header("ETag")), day);
        }
    }

    static PublicKey productionKey() {
        try {
            return KeyFactory.getInstance("RSA").generatePublic(
                    new X509EncodedKeySpec(Base64.decode(PUBLIC_KEY, Base64.DEFAULT)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Catalog public key unavailable", e);
        }
    }

    static Catalog verify(String envelope, PublicKey key) throws IOException, GeneralSecurityException {
        if (envelope.length() > MAX_BYTES || envelope.getBytes(UTF8).length > MAX_BYTES) {
            throw new IOException("Catalog too large");
        }
        JsonObject signed = JsonParser.parseString(envelope).getAsJsonObject();
        byte[] payload = Base64.decode(string(signed, "payload"), Base64.DEFAULT);
        byte[] signature = Base64.decode(string(signed, "signature"), Base64.DEFAULT);
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(key);
        verifier.update(payload);
        if (!verifier.verify(signature)) throw new GeneralSecurityException("Catalog signature mismatch");

        String raw = UTF8.newDecoder().decode(ByteBuffer.wrap(payload)).toString();
        JsonObject content = JsonParser.parseString(raw.startsWith("\uFEFF") ? raw.substring(1) : raw).getAsJsonObject();
        JsonElement revisionValue = content.get("revision");
        if (revisionValue == null || !revisionValue.isJsonPrimitive() || !revisionValue.getAsJsonPrimitive().isNumber()) {
            throw new IOException("Invalid catalog revision");
        }
        long revision = revisionValue.getAsBigDecimal().longValueExact();
        JsonArray sources = content.getAsJsonArray("sources");
        if (revision <= 0 || sources == null || sources.size() < 1 || sources.size() > 100) {
            throw new IOException("Invalid catalog size or revision");
        }
        List<ApiLine> parsed = new ArrayList<>(sources.size());
        Set<String> ids = new HashSet<>();
        for (JsonElement item : sources) {
            JsonObject source = item.getAsJsonObject();
            String id = string(source, "id");
            String name = string(source, "name");
            JsonArray urls = source.getAsJsonArray("baseUrls");
            if (!id.matches("[a-z0-9_-]{1,48}") || id.startsWith("custom-") || id.startsWith("custom_")
                    || !ids.add(id) || name.trim().isEmpty() || name.length() > 60
                    || name.matches("(?s).*\\p{Cc}.*") || urls == null || urls.size() < 1 || urls.size() > 4) {
                throw new IOException("Invalid catalog source");
            }
            List<String> addresses = new ArrayList<>(urls.size());
            for (JsonElement element : urls) {
                if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                    throw new IOException("Invalid catalog address");
                }
                String address = element.getAsString();
                HttpUrl url = HttpUrl.parse(address);
                if (address.length() > 512 || !address.equals(address.trim()) || !address.endsWith("/")
                        || !address.regionMatches(true, 0, "https://", 0, 8)
                        || url == null || !url.isHttps() || url.encodedQuery() != null || url.encodedFragment() != null
                        || !url.encodedUsername().isEmpty() || !url.encodedPassword().isEmpty()
                        || address.substring(8).split("/", 2)[0].contains("@")) {
                    throw new IOException("Invalid catalog address");
                }
                addresses.add(url.toString());
            }
            parsed.add(new ApiLine(id, name, addresses, true));
        }
        return new Catalog(revision, content, Collections.unmodifiableList(parsed));
    }

    private static String string(JsonObject object, String name) throws IOException {
        JsonElement field = object.get(name);
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) {
            throw new IOException("Missing catalog field " + name);
        }
        return field.getAsString();
    }

    private static String safeEtag(String etag) {
        return etag != null && etag.length() <= 512 && etag.matches("(W/)?\"[!#-~]*\"") ? etag : null;
    }

    private static String today() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return format.format(new Date());
    }

    static final class Catalog {
        final long revision;
        final JsonObject content;
        final List<ApiLine> sources;

        Catalog(long revision, JsonObject content, List<ApiLine> sources) {
            this.revision = revision;
            this.content = content;
            this.sources = sources;
        }
    }

    private static final class Snapshot {
        final Catalog catalog;
        final String envelope;
        final String etag;
        final String day;

        Snapshot(Catalog catalog, String envelope, String etag, String day) {
            this.catalog = catalog;
            this.envelope = envelope;
            this.etag = etag;
            this.day = day;
        }
    }
}
