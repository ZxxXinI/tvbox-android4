package com.tvbox.android44.feature.live;

import android.app.Activity;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.domain.model.LiveChannel;
import com.tvbox.android44.feature.platformlive.PlatformLiveActivity;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28}, qualifiers = "w960dp-h540dp-land", application = TvBoxApp.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class LivePagesTest {
    private MockWebServer server;
    private ActivityController<? extends Activity> controller;

    @Before public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
    }

    @After public void tearDown() throws Exception {
        if (controller != null) controller.pause().stop().destroy();
        TvBoxApp.get().executors().shutdown();
        server.shutdown();
    }

    @Test public void channelRowsAreFocusableAndSelectTheBoundChannel() {
        ActivityController<HostActivity> host = Robolectric.buildActivity(HostActivity.class)
                .create().start().resume().visible();
        controller = host;
        Activity activity = host.get();
        RecyclerView list = new RecyclerView(activity);
        list.setLayoutManager(new LinearLayoutManager(activity));
        AtomicInteger chosen = new AtomicInteger(-1);
        LiveTvActivity.ChannelAdapter adapter = new LiveTvActivity.ChannelAdapter(chosen::set);
        adapter.setChannels(Arrays.asList(channel("Group A", "First", 1),
                channel("Group A", "Second", 2), channel("Group B", "Third", 3)), 0);
        list.setAdapter(adapter);
        activity.setContentView(list);
        layout(activity);

        View first = item(list, 0);
        TextView row = first.findViewById(R.id.channel_row);
        assertEquals("1  First", row.getText().toString());
        assertTrue(row.isSelected());
        assertArrayEquals(new android.graphics.drawable.Drawable[4], row.getCompoundDrawables());
        assertFalse(row.isFocusableInTouchMode());
        assertTrue(row.requestFocus());
        assertTrue(row.performClick());
        assertEquals(0, chosen.get());
    }

    @Test @Config(sdk = 28)
    public void televisionPickerMovesBetweenColumnsAndTunesOnlyOnConfirm() throws Exception {
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if ("/channels.txt".equals(request.getPath())) {
                    return new MockResponse().setBody("Group A,#genre#\nFirst," + server.url("/live.m3u8")
                            + "\nGroup B,#genre#\nSecond," + server.url("/other.m3u8")
                            + "\nThird," + server.url("/third.m3u8"));
                }
                return new MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE);
            }
        });
        TvBoxApp.get().settings().setIptvUrl(server.url("/channels.txt").toString());
        ActivityController<LiveTvActivity> tv = Robolectric.buildActivity(LiveTvActivity.class)
                .create().start().resume().visible();
        controller = tv;
        LiveTvActivity activity = tv.get();
        View catalog = activity.findViewById(R.id.live_catalog);
        View panel = activity.findViewById(R.id.live_channel_panel);
        await(() -> !catalog.isShown());
        assertFalse(panel.isShown());
        assertTrue(activity.findViewById(R.id.live_player_view).hasFocus());

        sendKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertTrue(panel.isShown());
        layout(activity);
        RecyclerView channels = activity.findViewById(R.id.live_channel_list);
        assertEquals(1, channels.getAdapter().getItemCount());
        assertEquals("1  First", ((TextView) item(channels, 0)).getText().toString());
        assertTrue(item(channels, 0).hasFocus());
        int screenWidth = activity.findViewById(R.id.live_root).getWidth();
        assertEquals((int) (screenWidth / 4.3f), panel.getWidth(), 1);

        LinearLayout groupRows = activity.findViewById(R.id.live_group_rows);
        View firstGroup = groupRows.getChildAt(0);
        View secondGroup = groupRows.getChildAt(1);
        assertTrue(firstGroup.isSelected());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_UP);
        assertTrue(item(channels, 0).hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertTrue(firstGroup.hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(secondGroup.hasFocus());
        assertTrue(secondGroup.isSelected());
        assertEquals(2, channels.getAdapter().getItemCount());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        layout(activity);
        assertTrue(item(channels, 0).hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(item(channels, 1).hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(item(channels, 1).hasFocus());
        assertEquals("First", activity.getPreferences(Activity.MODE_PRIVATE).getString("lastName", null));

        activity.onBackPressed();
        assertFalse(panel.isShown());
        assertFalse(activity.isFinishing());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        layout(activity);
        assertTrue(item(channels, 0).hasFocus());
        assertTrue(firstGroup.isSelected());

        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        layout(activity);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertTrue(secondGroup.hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertTrue(item(channels, 1).hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertFalse(panel.isShown());
        assertEquals("Third", activity.getPreferences(Activity.MODE_PRIVATE).getString("lastName", null));

        tapVideo(activity);
        assertTrue(panel.isShown());
        layout(activity);
        tapVideo(activity);
        assertFalse(panel.isShown());
        layout(activity);
        tapVideo(activity);
        assertTrue(panel.isShown());
        layout(activity);
        assertTrue(item(channels, 1).isSelected());
        assertTrue(item(channels, 1).hasFocus());
        assertTrue(firstGroup.performClick());
        layout(activity);
        assertEquals("1  First", ((TextView) item(channels, 0)).getText().toString());
        assertTrue(item(channels, 0).performClick());
        assertFalse(panel.isShown());
        assertEquals("First", activity.getPreferences(Activity.MODE_PRIVATE).getString("lastName", null));
        sendKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertTrue(panel.isShown());
        activity.onBackPressed();
        activity.onBackPressed();
        assertTrue(activity.isFinishing());
    }

    private static void tapVideo(Activity activity) {
        View root = activity.findViewById(R.id.live_root);
        float x = root.getWidth() * 0.75f;
        float y = root.getHeight() * 0.5f;
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_UP, x, y, 0);
        try {
            assertTrue(activity.dispatchTouchEvent(down));
            assertTrue(activity.dispatchTouchEvent(up));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    private static void sendKey(Activity activity, int code) {
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    @Test public void televisionFailureKeepsRetryAndSourceConfigurationAvailable() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse().setResponseCode(503));
        TvBoxApp.get().settings().setIptvUrl(server.url("/channels.txt").toString());
        ActivityController<LiveTvActivity> tv = Robolectric.buildActivity(LiveTvActivity.class)
                .create().start().resume().visible();
        controller = tv;
        Activity activity = tv.get();
        View retry = activity.findViewById(R.id.live_channel_state).findViewById(R.id.state_retry);
        await(retry::isShown);
        assertTrue(activity.findViewById(R.id.live_browse_source).isShown());
        assertTrue(retry.performClick());
        assertEquals("/channels.txt", server.takeRequest(5, TimeUnit.SECONDS).getPath());
        assertEquals("/channels.txt", server.takeRequest(5, TimeUnit.SECONDS).getPath());
        await(retry::isShown);
        tv.get().onBackPressed();
        assertTrue(tv.get().isFinishing());
    }

    @Test public void platformFiltersStayVisibleAndPlayerReturnsToTheSameRoom() throws Exception {
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String path = request.getRequestUrl().encodedPath();
                if (path.endsWith("/sites")) {
                    return json("{\"sites\":[{\"id\":\"sample\",\"name\":\"Site\"},{\"id\":\"other\",\"name\":\"Other\"}]}");
                }
                if (path.endsWith("/categories")) {
                    if (request.getRequestUrl().queryParameter("parentId") == null) {
                        return json("{\"parentCategories\":[{\"id\":\"parent\",\"name\":\"Parent\"}]}");
                    }
                    return json("{\"categories\":[{\"id\":\"sub\",\"name\":\"Child\",\"parentId\":\"parent\"}]}");
                }
                if (path.endsWith("/rooms")) {
                    String room = "other".equals(request.getRequestUrl().queryParameter("site"))
                            ? "Another room" : "Live room";
                    return json("{\"rooms\":[{\"roomId\":\"42\",\"title\":\"" + room
                            + "\",\"living\":true},{\"roomId\":\"43\",\"title\":\"Second room\","
                            + "\"living\":true}],\"hasMore\":false}");
                }
                return new MockResponse().setResponseCode(503);
            }
        });
        TvBoxApp.get().settings().setPlatformLiveUrl(server.url("/").toString());
        ActivityController<PlatformLiveActivity> platform = Robolectric.buildActivity(PlatformLiveActivity.class)
                .create().start().resume().visible();
        controller = platform;
        PlatformLiveActivity activity = platform.get();
        RecyclerView list = activity.findViewById(R.id.platform_list);

        await(() -> list.isShown() && list.getAdapter().getItemCount() == 2);
        layout(activity);
        RecyclerView sites = activity.findViewById(R.id.platform_sites);
        RecyclerView groups = activity.findViewById(R.id.platform_groups);
        RecyclerView categories = activity.findViewById(R.id.platform_categories);
        assertTrue(sites.isShown() && groups.isShown() && categories.isShown());
        assertTrue(item(sites, 0).isSelected());
        assertFalse(item(categories, 0).isFocusableInTouchMode());
        assertEquals("Parent", ((TextView) item(groups, 0)).getText().toString());
        assertEquals("Child", ((TextView) item(categories, 0)).getText().toString());
        View room = item(list, 0);
        assertEquals("Live room", ((TextView) room.findViewById(R.id.room_title)).getText().toString());
        assertTrue(room.requestFocus());
        View opened = item(list, 1);
        assertFalse(opened.isFocusableInTouchMode());
        assertTrue(opened.performClick());
        assertFalse(list.isShown());
        assertTrue(activity.findViewById(R.id.platform_player_back).isShown());

        await(() -> activity.findViewById(R.id.platform_player_retry).isShown());
        activity.onBackPressed();
        assertTrue(list.isShown());
        assertTrue(opened.hasFocus());
        assertTrue(item(sites, 1).performClick());
        await(() -> list.isShown() && list.getAdapter().getItemCount() == 2);
        layout(activity);
        assertTrue(item(sites, 1).isSelected());
        assertEquals("Another room", ((TextView) item(list, 0)
                .findViewById(R.id.room_title)).getText().toString());
        activity.onBackPressed();
        assertTrue(activity.isFinishing());
    }

    public static class HostActivity extends Activity {}

    private static LiveChannel channel(String group, String name, int number) {
        LiveChannel channel = new LiveChannel(group, name);
        channel.number = number;
        return channel;
    }

    private static MockResponse json(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json; charset=utf-8").setBody(body);
    }

    private static View item(RecyclerView list, int position) {
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(position);
        assertNotNull(holder);
        return holder.itemView;
    }

    private static void layout(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 960, 540);
    }

    private static void await(BooleanSupplier ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!ready.getAsBoolean() && System.nanoTime() < end) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            new java.util.concurrent.CountDownLatch(1).await(10, TimeUnit.MILLISECONDS);
        }
        assertTrue("UI did not reach expected state", ready.getAsBoolean());
    }
}
