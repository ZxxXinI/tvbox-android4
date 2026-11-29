package com.tvbox.android44.data.repository;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import com.google.gson.JsonObject;
import com.tvbox.android44.common.AppExecutors;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.remote.HttpClients;
import com.tvbox.android44.domain.model.ApiLine;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28})
public class VideoSourceCatalogRepositoryTest {
    private final AppExecutors executors = new AppExecutors() {
        @Override public ExecutorService network() { return disk(); }
    };
    private final MockWebServer server = new MockWebServer();
    private SharedPreferences prefs;
    private KeyPair key;

    @Before public void setup() throws Exception {
        server.start();
        HttpClients.init(executors);
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("catalog-test", Context.MODE_PRIVATE);
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        key = generator.generateKeyPair();
    }

    @After public void teardown() throws Exception {
        executors.shutdown();
        server.shutdown();
    }

    private VideoSourceCatalogRepository repository() {
        return new VideoSourceCatalogRepository(executors, prefs, server.url("/sources.json"), key.getPublic());
    }

    private static String payload(long revision, String id, String host) {
        return "{\"revision\":" + revision + ",\"sources\":[{\"id\":\"" + id
                + "\",\"name\":\"Source\",\"baseUrls\":[\"https://" + host
                + "/vod/\",\"https://mirror.example/vod/\"]}]}";
    }

    private String signed(String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(key.getPrivate());
        signer.update(bytes);
        JsonObject envelope = new JsonObject();
        envelope.addProperty("payload", Base64.encodeToString(bytes, Base64.NO_WRAP));
        envelope.addProperty("signature", Base64.encodeToString(signer.sign(), Base64.NO_WRAP));
        return envelope.toString();
    }

    private void drain() throws Exception {
        for (int i = 0; i < 3; i++) executors.disk().submit(() -> {}).get(10, TimeUnit.SECONDS);
    }

    private void check(VideoSourceCatalogRepository repo, String day, long elapsed) throws Exception {
        executors.disk().execute(() -> repo.beginCheck(day, elapsed));
        drain();
    }

    @Test public void verifiedSnapshotIsLoadedAtRestartAndUsesConditionalDailyChecks() throws Exception {
        VideoSourceCatalogRepository repo = repository();
        drain();
        assertEquals("liangzi", repo.defaults().get(0).id);
        String content = signed("\uFEFF" + payload(2, "ruyi", "primary.example"));
        server.enqueue(new MockResponse().setHeader("ETag", "\"v2\"").setBody(content));
        check(repo, "2026-11-27", 0);
        assertEquals("ruyi", repo.defaults().get(0).id);
        assertEquals(2, repo.defaults().get(0).addresses().size());
        assertNull(server.takeRequest(1, TimeUnit.SECONDS).getHeader("If-None-Match"));
        assertEquals(content, prefs.getString("envelope", null));

        VideoSourceCatalogRepository restarted = repository();
        drain();
        check(restarted, "2026-11-27", 0);
        assertEquals(1, server.getRequestCount());
        server.enqueue(new MockResponse().setResponseCode(304));
        check(restarted, "2026-11-28", 1);
        RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
        assertEquals("\"v2\"", request.getHeader("If-None-Match"));
        assertEquals("2026-11-28", prefs.getString("checked_day", null));
        assertEquals(content, prefs.getString("envelope", null));
    }

    @Test public void rejectsOldConflictingCorruptAndRedirectedCatalogs() throws Exception {
        VideoSourceCatalogRepository repo = repository();
        String good = signed(payload(3, "ruyi", "original.example"));
        server.enqueue(new MockResponse().setBody(good).setHeader("ETag", "\"original\""));
        check(repo, "2026-11-27", 0);
        String different = payload(3, "ruyi", "conflict.example");
        String corrupted = good.replace(Base64.encodeToString(payload(3, "ruyi", "original.example")
                .getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP),
                Base64.encodeToString(different.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        assertNotEquals(good, corrupted);
        MockResponse[] rejected = {
                new MockResponse().setBody(signed(payload(2, "ruyi", "old.example"))),
                new MockResponse().setBody(signed(different)),
                new MockResponse().setBody(corrupted),
                new MockResponse().setResponseCode(302).setHeader("Location", server.url("/redirect")),
                new MockResponse().setBody(signed(payload(4, "custom-source", "bad.example"))),
                new MockResponse().setBody(new String(new char[(int) VideoSourceCatalogRepository.MAX_BYTES + 1])),
                new MockResponse().setResponseCode(503)
        };
        for (int i = 0; i < rejected.length; i++) {
            server.enqueue(rejected[i]);
            check(repo, "2026-11-28", (i + 1L) * 900000L);
            assertEquals("https://original.example/vod/", repo.defaults().get(0).baseUrl);
            assertEquals("2026-11-27", prefs.getString("checked_day", null));
        }
        check(repo, "2026-11-28", rejected.length * 900000L + 899999L);
        assertEquals(rejected.length + 1, server.getRequestCount());
        server.enqueue(new MockResponse().setBody(signed(payload(4, "ruyi", "new.example"))));
        check(repo, "2026-11-28", (rejected.length + 1L) * 900000L);
        assertEquals("https://new.example/vod/", repo.defaults().get(0).baseUrl);
    }

    @Test public void removedPreferredSourceDoesNotOverwritePreferenceOrCustomSources() throws Exception {
        VideoSourceCatalogRepository repo = repository();
        drain();
        SettingsRepository settings = new SettingsRepository(RuntimeEnvironment.getApplication(), repo);
        settings.setCurrentApi("niuniu");
        ApiLine custom = settings.addCustomApi("Local", "http://local.example/api/");
        server.enqueue(new MockResponse().setBody(signed(payload(1, "ruyi", "online.example"))));
        check(repo, "2026-11-27", 0);
        assertEquals("ruyi", settings.currentApi().id);
        assertTrue(settings.isPreferredApi("niuniu"));
        assertEquals(custom.id, settings.allApis().get(1).id);
        server.enqueue(new MockResponse().setBody(signed(payload(2, "niuniu", "restored.example"))));
        check(repo, "2026-11-28", 900000L);
        assertEquals("niuniu", settings.currentApi().id);
    }
}
