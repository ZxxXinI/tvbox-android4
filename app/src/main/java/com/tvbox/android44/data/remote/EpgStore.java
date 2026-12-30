package com.tvbox.android44.data.remote;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.zip.GZIPInputStream;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 精简版 EPG（电视节目单）：从 51zmt 的 XMLTV 源拉取，按频道名精确匹配（不做别名）。
 * 只用于内置央视频源（ysp://live）的频道；匹配不到的频道由 UI 显示「节目单暂不支持」。
 *
 * - 源：http://epg.51zmt.top:8000/e.xml.gz（~100 KB gzip，XMLTV；101 个台，约 100 个有节目）
 * - 我们 56 个频道中 41 个能按名字直接匹配
 * - 缓存：filesDir/epg-51zmt.xml.gz，12 小时内不重复下载；下载失败时回退旧缓存
 */
public final class EpgStore {
    private static final String TAG = "YspEpg";
    private static final String URL = "http://epg.51zmt.top:8000/e.xml.gz";
    private static final String CACHE_NAME = "epg-51zmt.xml.gz";
    private static final long CACHE_TTL_MS = 12L * 60L * 60L * 1000L;

    public static final class Programme {
        public final long start;
        public final long stop;
        public final String title;

        Programme(long start, long stop, String title) {
            this.start = start;
            this.stop = stop;
            this.title = title == null ? "" : title;
        }
    }

    private static final Object LOCK = new Object();
    private static Map<String, List<Programme>> channels;   // channelName -> sorted programmes
    private static boolean loading;
    private static final List<Runnable> pending = new ArrayList<Runnable>();

    private EpgStore() {
    }

    public static boolean isLoaded() {
        synchronized (LOCK) {
            return channels != null;
        }
    }

    public static boolean hasChannel(String name) {
        synchronized (LOCK) {
            return channels != null && channels.containsKey(name);
        }
    }

    /** 某频道的全部节目（按 start 排序）；无此频道/未加载返回 null。 */
    public static List<Programme> programmes(String name) {
        synchronized (LOCK) {
            return channels == null ? null : channels.get(name);
        }
    }

    /** 当前正在播的节目；没有（未加载/无此频道/空档）返回 null。 */
    public static Programme current(String name) {
        List<Programme> list;
        synchronized (LOCK) {
            list = channels == null ? null : channels.get(name);
        }
        if (list == null) return null;
        long now = System.currentTimeMillis();
        for (Programme p : list) {
            if (p.start <= now && now < p.stop) return p;
        }
        return null;
    }

    /** 下一档节目（start 在当前时间之后的第一条）。 */
    public static Programme next(String name) {
        List<Programme> list;
        synchronized (LOCK) {
            list = channels == null ? null : channels.get(name);
        }
        if (list == null) return null;
        long now = System.currentTimeMillis();
        for (Programme p : list) {
            if (p.start > now) return p;
        }
        return null;
    }

    private static long loadedAt;
    private static int loadedDay;

    private static int dayKey(long ms) {
        return Integer.parseInt(new SimpleDateFormat("yyyyMMdd", Locale.US).format(new java.util.Date(ms)));
    }

    private static long dayStart(long ms) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** 仅当天（本地自然日 00:00–24:00）的节目；节目单列表只显示当天，不显示历史/次日。 */
    public static List<Programme> programmesToday(String name) {
        List<Programme> all = programmes(name);
        if (all == null) return null;
        long start = dayStart(System.currentTimeMillis());
        long end = start + 24L * 60L * 60L * 1000L;
        List<Programme> out = new ArrayList<Programme>();
        for (Programme p : all) {
            if (p.stop > start && p.start < end) out.add(p);
        }
        return out;
    }

    /** 缓存有效 = 12 小时内 且 是今天写的（跨天后昨天的缓存作废，会重新下载）。 */
    private static boolean cacheFresh(File file) {
        if (!file.exists()) return false;
        long now = System.currentTimeMillis();
        long age = now - file.lastModified();
        return age >= 0 && age < CACHE_TTL_MS && dayKey(file.lastModified()) == dayKey(now);
    }

    /**
     * 确保 EPG 已加载并保持「当天」新鲜：
     * - 未加载：后台线程加载（当天有效缓存优先，否则下载），完成后主线程回调；
     * - 已加载但已跨天（loadedDay != 今天）：后台重新加载（缓存优先，否则下载），完成后回调；
     * - 已加载且当天：立即回调。
     */
    public static void ensureLoaded(final Context context, final Runnable onUpdate) {
        final Handler main = new Handler(Looper.getMainLooper());
        final Context app = context.getApplicationContext();
        synchronized (LOCK) {
            if (channels != null) {
                boolean stale = loadedDay != dayKey(System.currentTimeMillis());
                if (!stale) {
                    if (onUpdate != null) main.post(onUpdate);
                    return;
                }
                if (onUpdate != null) {
                    pending.add(onUpdate);
                    main.post(onUpdate);
                }
                if (loading) return;
                loading = true;
            } else {
                if (onUpdate != null) pending.add(onUpdate);
                if (loading) return;
                loading = true;
            }
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                Map<String, List<Programme>> data = null;
                File file = new File(app.getFilesDir(), CACHE_NAME);
                try {
                    if (cacheFresh(file)) {
                        data = parseFile(file);
                    }
                    if (data == null) {
                        byte[] gz = fetch();
                        if (gz != null && gz.length > 1000) {
                            try {
                                writeFile(file, gz);
                            } catch (Throwable ignored) {
                            }
                            data = parse(gz);
                        }
                        if (data == null && file.exists()) data = parseFile(file);  // stale fallback
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "EPG load failed: " + e);
                }
                List<Runnable> callbacks;
                synchronized (LOCK) {
                    if (data != null) {
                        channels = data;
                        loadedAt = System.currentTimeMillis();
                        loadedDay = dayKey(loadedAt);
                    }
                    loading = false;
                    callbacks = new ArrayList<Runnable>(pending);
                    pending.clear();
                }
                Log.i(TAG, "EPG loaded=" + (channels != null) + " channels="
                        + (channels == null ? 0 : channels.size()) + " day=" + loadedDay);
                for (Runnable r : callbacks) main.post(r);
            }
        }, "ysp-epg");
        t.setDaemon(true);
        t.start();
    }

    private static byte[] fetch() {
        try {
            OkHttpClient client = HttpClients.withTimeout(30000);
            Request req = new Request.Builder().url(URL)
                    .header("User-Agent", "Mozilla/5.0").build();
            Response resp = client.newCall(req).execute();
            try {
                if (resp.code() != 200 || resp.body() == null) {
                    Log.w(TAG, "EPG HTTP " + resp.code());
                    return null;
                }
                return resp.body().bytes();
            } finally {
                resp.close();
            }
        } catch (Throwable e) {
            Log.w(TAG, "EPG fetch failed: " + e);
            return null;
        }
    }

    private static void writeFile(File file, byte[] data) throws Exception {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(data);
            out.flush();
        } finally {
            out.close();
        }
        if (!tmp.renameTo(file)) {
            file.delete();
            tmp.renameTo(file);
        }
    }

    private static Map<String, List<Programme>> parseFile(File file) {
        try {
            FileInputStream in = new FileInputStream(file);
            try {
                return parse(in);
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            Log.w(TAG, "EPG cache parse failed: " + e);
            return null;
        }
    }

    private static Map<String, List<Programme>> parse(byte[] gz) {
        try {
            return parse(new ByteArrayInputStream(gz));
        } catch (Throwable e) {
            Log.w(TAG, "EPG parse failed: " + e);
            return null;
        }
    }

    private static Map<String, List<Programme>> parse(InputStream raw) throws Exception {
        BufferedInputStream bin = new BufferedInputStream(raw, 64 * 1024);
        bin.mark(2);
        int b1 = bin.read();
        int b2 = bin.read();
        bin.reset();
        InputStream in = (b1 == 0x1f && b2 == 0x8b) ? new GZIPInputStream(bin) : bin;

        Map<String, String> idToName = new HashMap<String, String>();
        Map<String, List<Programme>> byId = new HashMap<String, List<Programme>>();
        XmlPullParser p = Xml.newPullParser();
        p.setInput(in, "UTF-8");
        String curChannelId = null;
        int ev = p.getEventType();
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev != XmlPullParser.START_TAG) continue;
            String tag = p.getName();
            if ("channel".equals(tag)) {
                curChannelId = p.getAttributeValue(null, "id");
            } else if ("display-name".equals(tag)) {
                String text = p.nextText();
                if (curChannelId != null && text != null) {
                    text = text.trim();
                    if (!idToName.containsKey(curChannelId)) idToName.put(curChannelId, text);
                }
            } else if ("programme".equals(tag)) {
                String ch = p.getAttributeValue(null, "channel");
                long start = parseTime(p.getAttributeValue(null, "start"));
                long stop = parseTime(p.getAttributeValue(null, "stop"));
                String title = null;
                int depth = 1;
                while (depth > 0) {
                    ev = p.next();
                    if (ev == XmlPullParser.START_TAG) {
                        depth++;
                        if ("title".equals(p.getName()) && title == null) {
                            title = p.nextText();
                            depth--;   // nextText() consumed the matching END_TAG
                        }
                    } else if (ev == XmlPullParser.END_TAG) {
                        depth--;
                    }
                }
                if (ch != null && start > 0) {
                    List<Programme> list = byId.get(ch);
                    if (list == null) {
                        list = new ArrayList<Programme>();
                        byId.put(ch, list);
                    }
                    list.add(new Programme(start, stop, title));
                }
            }
        }

        Map<String, List<Programme>> out = new HashMap<String, List<Programme>>();
        for (Map.Entry<String, List<Programme>> e : byId.entrySet()) {
            String name = idToName.get(e.getKey());
            if (name == null || name.isEmpty()) continue;
            List<Programme> list = e.getValue();
            Collections.sort(list, new Comparator<Programme>() {
                @Override
                public int compare(Programme a, Programme b) {
                    return a.start < b.start ? -1 : (a.start > b.start ? 1 : 0);
                }
            });
            out.put(name, list);
        }
        return out.isEmpty() ? null : out;
    }

    private static long parseTime(String s) {
        if (s == null) return 0;
        try {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
            return fmt.parse(s.trim()).getTime();
        } catch (Throwable e) {
            return 0;
        }
    }
}
