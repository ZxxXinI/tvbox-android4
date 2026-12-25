package com.tvbox.android44.data.repository;

import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.domain.model.LiveChannelGroup;
import com.tvbox.android44.testutil.AsyncTest;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28}, application = TvBoxApp.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class LiveRepositoryTest {
    private static final long SIX_HOURS = TimeUnit.HOURS.toMillis(6);
    private MockWebServer server;
    private String subscription;
    private File file;
    private long now = 1_000_000L;
    private LiveRepository repository;

    @Before public void start() throws Exception {
        server = new MockWebServer();
        server.start();
        subscription = server.url("/list.txt").toString();
        TvBoxApp.get().settings().setIptvUrl(subscription);
        file = new File(TvBoxApp.get().getFilesDir(), "iptv-fixture");
        repository = newRepository();
    }

    @After public void stop() throws Exception {
        TvBoxApp.get().executors().shutdown();
        server.shutdown();
    }

    @Test public void reusesPersistedListUntilSixHoursThenPublishesNewList() throws Exception {
        server.enqueue(playlist("First"));
        assertEquals("First", name(load(false).get(0)));
        assertEquals(1, server.getRequestCount());

        repository = newRepository();
        now += SIX_HOURS - 1;
        List<Result<List<LiveChannelGroup>>> cached = load(false);
        assertEquals(1, cached.size());
        assertEquals("First", name(cached.get(0)));
        assertEquals(1, repository.nextCustomRefreshDelay(subscription));
        assertEquals(1, server.getRequestCount());

        now++;
        server.enqueue(playlist("Second"));
        List<Result<List<LiveChannelGroup>>> refreshed = load(false);
        assertEquals(2, refreshed.size());
        assertEquals("First", name(refreshed.get(0)));
        assertEquals("Second", name(refreshed.get(1)));
        assertEquals(SIX_HOURS, repository.nextCustomRefreshDelay(subscription));
        assertEquals(2, server.getRequestCount());
    }

    @Test public void emptyOrFailedRefreshKeepsOldListAndManualRefreshBypassesBackoff() throws Exception {
        server.enqueue(playlist("First"));
        load(false);
        now += SIX_HOURS;
        server.enqueue(new MockResponse().setBody("Empty group,#genre#\n"));
        List<Result<List<LiveChannelGroup>>> empty = load(false);
        assertEquals("First", name(empty.get(0)));
        assertTrue(empty.get(1).isFailure());
        assertEquals(TimeUnit.MINUTES.toMillis(10), repository.nextCustomRefreshDelay(subscription));
        assertEquals("First", name(load(false).get(0)));
        assertEquals(2, server.getRequestCount());

        server.enqueue(new MockResponse().setResponseCode(503));
        assertTrue(load(true).get(1).isFailure());
        repository = newRepository();
        server.enqueue(playlist("Recovered"));
        List<Result<List<LiveChannelGroup>>> recovered = load(true);
        assertEquals("First", name(recovered.get(0)));
        assertEquals("Recovered", name(recovered.get(1)));
    }

    @Test public void aDifferentSubscriptionDoesNotUseTheOldDiskList() throws Exception {
        server.enqueue(playlist("Old"));
        load(false);
        TvBoxApp.get().settings().setIptvUrl(server.url("/different.txt").toString());
        repository = newRepository();
        server.enqueue(playlist("New"));
        List<Result<List<LiveChannelGroup>>> result = load(false);
        assertEquals(1, result.size());
        assertEquals("New", name(result.get(0)));
    }

    private LiveRepository newRepository() {
        TvBoxApp app = TvBoxApp.get();
        return new LiveRepository(app.executors().network(), app.settings(), file, () -> now);
    }

    private List<Result<List<LiveChannelGroup>>> load(boolean force) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        List<Result<List<LiveChannelGroup>>> results = new ArrayList<>();
        repository.load(force, (result, refreshing) -> {
            results.add(result);
            if (!refreshing) done.countDown();
        });
        AsyncTest.await(done);
        return results;
    }

    private MockResponse playlist(String name) {
        return new MockResponse().setBody("Group,#genre#\n" + name + "," + server.url("/live.m3u8"));
    }

    private static String name(Result<List<LiveChannelGroup>> result) {
        return result.data().get(0).channels.get(0).name;
    }
}
