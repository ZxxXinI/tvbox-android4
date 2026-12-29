package com.tvbox.android44.feature.live;

import com.tvbox.android44.domain.model.LiveChannel;
import com.tvbox.android44.domain.model.LiveChannelGroup;
import com.tvbox.android44.domain.model.LiveChannelLine;

import java.util.ArrayList;
import java.util.List;

/**
 * Built-in Yangshipin (央视频) live channel list for the PoC, served when the IPTV address is
 * {@code ysp://live}. Channel rows: {name, livepid, base cnlid (streamId)}.
 * Each channel exposes three lines (fhd/shd/hd) pointing at the in-process CMG proxy.
 */
public final class YangshipinChannels {
    public static final String SOURCE_URL = "ysp://live";

    private static final String[][] ROWS = {
            new String[]{"CCTV1", "600001859", "2024078201"},
            new String[]{"CCTV2", "600001800", "2024075401"},
            new String[]{"CCTV3", "600001801", "2024068501"},
            new String[]{"CCTV4", "600001814", "2029797101"},
            new String[]{"CCTV5", "600001818", "2024078401"},
            new String[]{"CCTV5+", "600001817", "2024078001"},
            new String[]{"CCTV6", "600001802", "2030868901"},
            new String[]{"CCTV7", "600004092", "2024072001"},
            new String[]{"CCTV8", "600001803", "2029793001"},
            new String[]{"CCTV9", "600004078", "2024078601"},
            new String[]{"CCTV10", "600001805", "2024078701"},
            new String[]{"CCTV11", "600001806", "2027248701"},
            new String[]{"CCTV12", "600001807", "2027248801"},
            new String[]{"CCTV13", "600001811", "2029797201"},
            new String[]{"CCTV14", "600001809", "2027248901"},
            new String[]{"CCTV15", "600001815", "2027249001"},
            new String[]{"CCTV16-HD", "600098637", "2027249101"},
            new String[]{"CCTV16(4K）", "600099502", "2027249301"},
            new String[]{"CCTV17", "600001810", "2027249401"},
            new String[]{"CCTV4K", "600002264", "2029810301"},
            new String[]{"CCTV8K", "600156816", "2026774101"},
            new String[]{"CGTN", "600014550", "2024181701"},
            new String[]{"CGTN法语频道", "600084704", "2024181801"},
            new String[]{"CGTN俄语频道", "600084758", "2024181901"},
            new String[]{"CGTN阿拉伯语频道", "600084782", "2024182001"},
            new String[]{"CGTN西班牙语频道", "600084744", "2024182101"},
            new String[]{"CGTN外语纪录频道", "600084781", "2024182301"},
            new String[]{"CCTV风云剧场频道", "600099658", "2025637103"},
            new String[]{"CCTV第一剧场频道", "600099655", "2026874203"},
            new String[]{"CCTV怀旧剧场频道", "600099620", "2026874303"},
            new String[]{"北京卫视", "600002309", "2024052703"},
            new String[]{"江苏卫视", "600002521", "2024171103"},
            new String[]{"东方卫视", "600002483", "2024054503"},
            new String[]{"浙江卫视", "600002520", "2024054703"},
            new String[]{"湖南卫视", "600002475", "2024054803"},
            new String[]{"湖北卫视", "600002508", "2024171203"},
            new String[]{"广东卫视", "600002485", "2024060903"},
            new String[]{"广西卫视", "600002509", "2024060703"},
            new String[]{"吉林卫视", "610007058", "2051219401"},
            new String[]{"黑龙江卫视", "600002498", "2029797003"},
            new String[]{"海南卫视", "600002506", "2024055603"},
            new String[]{"重庆卫视", "600002531", "2024061103"},
            new String[]{"深圳卫视", "600002481", "2024061303"},
            new String[]{"四川卫视", "600002516", "2024061403"},
            new String[]{"河南卫视", "600002525", "2029797303"},
            new String[]{"福建东南卫视", "600002484", "2024061503"},
            new String[]{"云南卫视", "600190402", "2051121303"},
            new String[]{"贵州卫视", "600002490", "2024061603"},
            new String[]{"江西卫视", "600002503", "2024061703"},
            new String[]{"辽宁卫视", "600002505", "2024171303"},
            new String[]{"安徽卫视", "600002532", "2024171403"},
            new String[]{"河北卫视", "600002493", "2024171503"},
            new String[]{"山东卫视", "600002513", "2029787903"},
            new String[]{"天津卫视", "600152137", "2019927003"},
            new String[]{"中国教育电视台1频道", "600171827", "2022823801"},
            new String[]{"新疆卫视", "600152138", "2050898603"},
    };

    private static final String[][] QUALITIES = {
            {"fhd", "蓝光 1080P"},
            {"shd", "超清 720P"},
            {"hd", "高清 540P"},
    };

    private YangshipinChannels() {
    }

    public static boolean isYangshipinSource(String url) {
        return SOURCE_URL.equals(url);
    }

    /** Build the Yangshipin channel groups, using the given proxy base url. */
    public static List<LiveChannelGroup> build(String proxyBaseUrl) {
        List<LiveChannelGroup> groups = new ArrayList<LiveChannelGroup>();
        LiveChannelGroup cctv = new LiveChannelGroup("央视频道");
        LiveChannelGroup other = new LiveChannelGroup("卫视 / 教育");
        groups.add(cctv);
        groups.add(other);
        int number = 0;
        for (String[] row : ROWS) {
            String name = row[0], pid = row[1], sid = row[2];
            LiveChannelGroup group = name.startsWith("CCTV") || name.startsWith("CGTN") ? cctv : other;
            LiveChannel ch = new LiveChannel(group.name, name);
            ch.number = ++number;
            for (String[] q : QUALITIES) {
                String defn = q[0], label = q[1];
                String url = proxyBaseUrl + "/play.m3u8?pid=" + pid + "&sid=" + sid + "&defn=" + defn;
                ch.lines.add(new LiveChannelLine(label, url));
            }
            group.channels.add(ch);
        }
        if (cctv.channels.isEmpty()) groups.remove(cctv);
        if (other.channels.isEmpty()) groups.remove(other);
        return groups;
    }
}