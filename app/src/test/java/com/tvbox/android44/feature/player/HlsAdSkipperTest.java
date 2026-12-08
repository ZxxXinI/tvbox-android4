package com.tvbox.android44.feature.player;

import android.net.Uri;

import com.google.android.exoplayer2.source.hls.playlist.HlsMediaPlaylist;

import java.io.ByteArrayInputStream;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28})
public class HlsAdSkipperTest {
    private static final String HEADER = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n";
    private static final String START = "#EXTINF:4,\nmovie/a.ts\n#EXTINF:4,\nmovie/b.ts\n";
    private static final String AD = "#EXTINF:4,\nad/a.ts\n#EXTINF:4,\nad/b.ts\n";
    private static final String END = "#EXTINF:4,\nmovie/c.ts\n#EXTINF:4,\nmovie/d.ts\n";
    private static final String BREAK = "#EXT-X-DISCONTINUITY\n";
    private static final String MARKER = "# ppvod-ad-injected v1\n";

    @Test public void markedGroupSeeksOnTheOriginalTimelineOnlyOncePerVisit() throws Exception {
        HlsAdSkipper skipper = new HlsAdSkipper();
        assertEquals(24000000L, parse(skipper, HEADER + START + BREAK + MARKER + AD + BREAK + END
                + "#EXT-X-ENDLIST\n").durationUs);
        assertEquals(-1L, skipper.skipTarget(7999, 24000, 0));
        assertEquals(-1L, skipper.skipTarget(8000, 24001, 0));
        assertEquals(16000L, skipper.skipTarget(8000, 24000, 0));
        assertEquals(-1L, skipper.skipTarget(8500, 24000, 2000));
        assertEquals(-1L, skipper.skipTarget(17000, 24000, 2500));
        assertEquals(16000L, skipper.skipTarget(9000, 24000, 3000));
    }

    @Test public void markerImmediatelyBeforeBoundaryAppliesToTheNextGroup() throws Exception {
        HlsAdSkipper skipper = new HlsAdSkipper();
        parse(skipper, HEADER + START + MARKER + BREAK + AD + BREAK + END + "#EXT-X-ENDLIST\n");
        assertEquals(16000L, skipper.skipTarget(9000, 24000, 0));
    }

    @Test public void unmarkedSameDirectoryAndLivePlaylistsKeepTheirTimeline() throws Exception {
        for (String playlist : new String[]{
                HEADER + START + BREAK + AD + BREAK + END + "#EXT-X-ENDLIST\n",
                HEADER + START + BREAK + MARKER + AD.replace("ad/", "movie/") + BREAK + END + "#EXT-X-ENDLIST\n",
                HEADER + START + BREAK + MARKER + AD + BREAK + END}) {
            HlsAdSkipper skipper = new HlsAdSkipper();
            assertEquals(24000000L, parse(skipper, playlist).durationUs);
            assertEquals(-1L, skipper.skipTarget(9000, 24000, 0));
        }
    }

    private static HlsMediaPlaylist parse(HlsAdSkipper skipper, String manifest) throws Exception {
        return (HlsMediaPlaylist) skipper.createPlaylistParser().parse(Uri.parse("https://fixture.test/play.m3u8"),
                new ByteArrayInputStream(manifest.getBytes("UTF-8")));
    }
}
