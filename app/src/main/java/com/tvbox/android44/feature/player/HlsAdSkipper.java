package com.tvbox.android44.feature.player;

import android.net.Uri;

import com.google.android.exoplayer2.source.hls.playlist.DefaultHlsPlaylistParserFactory;
import com.google.android.exoplayer2.source.hls.playlist.HlsMediaPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsMultivariantPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsPlaylistParserFactory;
import com.google.android.exoplayer2.upstream.ParsingLoadable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Observes an explicitly marked midroll without altering the playlist or its timeline. */
final class HlsAdSkipper implements HlsPlaylistParserFactory {
    private static final int MAX_PLAYLIST_BYTES = 512 * 1024;
    private static final Pattern AD_MARKER = Pattern.compile("#\\s*ppvod-ad-injected\\s+v1",
            Pattern.CASE_INSENSITIVE);
    private final HlsPlaylistParserFactory delegate = new DefaultHlsPlaylistParserFactory();
    private volatile Schedule schedule;
    private Range lastAttempt;
    private long retryAfterMs;

    @Override public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser() {
        return observe(delegate.createPlaylistParser());
    }

    @Override public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser(
            HlsMultivariantPlaylist master, HlsMediaPlaylist previous) {
        ParsingLoadable.Parser<HlsPlaylist> parser = delegate.createPlaylistParser(master, previous);
        return master.variants.size() == 1 && master.audios.isEmpty() && master.videos.isEmpty()
                ? observe(parser) : parser;
    }

    private ParsingLoadable.Parser<HlsPlaylist> observe(ParsingLoadable.Parser<HlsPlaylist> parser) {
        return (uri, input) -> {
            byte[] prefix = readPrefix(input);
            HlsPlaylist result = parser.parse(uri, new SequenceInputStream(new ByteArrayInputStream(prefix), input));
            if (result instanceof HlsMediaPlaylist) {
                HlsMediaPlaylist media = (HlsMediaPlaylist) result;
                schedule = prefix.length <= MAX_PLAYLIST_BYTES && media.hasEndTag
                        ? findSchedule(uri, new String(prefix, "UTF-8"), media) : null;
            }
            return result;
        };
    }

    long skipTarget(long positionMs, long durationMs, long nowMs) {
        Schedule current = schedule;
        if (current == null || durationMs != current.durationMs) return -1;
        if (lastAttempt != null && !lastAttempt.contains(positionMs) && nowMs >= retryAfterMs) {
            lastAttempt = null;
        }
        for (Range range : current.ranges) {
            if (range.contains(positionMs)
                    && (lastAttempt == null || lastAttempt.startMs != range.startMs)) {
                lastAttempt = range;
                retryAfterMs = nowMs + 1000L;
                return range.endMs;
            }
        }
        return -1;
    }

    private static Schedule findSchedule(Uri uri, String text, HlsMediaPlaylist media) {
        URI base;
        try {
            base = URI.create(uri.toString());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        List<Range> ranges = new ArrayList<>();
        int index = 0;
        int groupStart = 0;
        boolean marked = false;
        boolean markerBeforeBoundary = false;
        boolean pendingSegment = false;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-MAP:") || line.startsWith("#EXT-X-BYTERANGE:")
                    || line.startsWith("#EXT-X-SKIP:") || line.startsWith("#EXT-X-PART:")
                    || line.startsWith("#EXT-X-GAP") || line.startsWith("#EXT-X-KEY:")) return null;
            if ("#EXT-X-DISCONTINUITY".equals(line)) {
                if (pendingSegment) return null;
                if (marked) addRange(base, media.segments, groupStart, index, ranges);
                groupStart = index;
                marked = markerBeforeBoundary;
                markerBeforeBoundary = false;
            } else if (AD_MARKER.matcher(line).matches() && !pendingSegment) {
                if (index == groupStart) marked = true;
                else markerBeforeBoundary = true;
            } else if (line.startsWith("#EXTINF:")) {
                if (pendingSegment) return null;
                pendingSegment = true;
            } else if (!line.startsWith("#") && !line.startsWith("\ufeff#")) {
                if (!pendingSegment) return null;
                index++;
                pendingSegment = false;
                markerBeforeBoundary = false;
            }
        }
        if (pendingSegment || index != media.segments.size() || ranges.isEmpty()) return null;
        return new Schedule(media.durationUs / 1000L, ranges);
    }

    private static void addRange(URI base, List<HlsMediaPlaylist.Segment> segments,
                                 int start, int end, List<Range> ranges) {
        if (start == 0 || end >= segments.size() || end - start < 2 || end - start > 12) return;
        long fromUs = segments.get(start).relativeStartTimeUs;
        long toUs = segments.get(end).relativeStartTimeUs;
        long durationUs = toUs - fromUs;
        if (durationUs < 8_000_000L || durationUs > 35_000_000L) return;
        try {
            URI main = directory(base, segments.get(start - 1).url);
            URI ad = directory(base, segments.get(start).url);
            if (main.equals(ad) || !main.equals(directory(base, segments.get(end).url))) return;
            for (int i = start + 1; i < end; i++) {
                if (!ad.equals(directory(base, segments.get(i).url))) return;
            }
        } catch (IllegalArgumentException ignored) {
            return;
        }
        ranges.add(new Range((fromUs + 999) / 1000L, (toUs + 999) / 1000L));
    }

    private static URI directory(URI base, String segment) {
        URI resolved = base.resolve(segment).normalize();
        if (resolved.getHost() == null || !("https".equalsIgnoreCase(resolved.getScheme())
                || "http".equalsIgnoreCase(resolved.getScheme()))) {
            throw new IllegalArgumentException("Non-HTTP segment");
        }
        return resolved.resolve(".");
    }

    private static byte[] readPrefix(InputStream input) throws IOException {
        ByteArrayOutputStream prefix = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int limit = MAX_PLAYLIST_BYTES + 1;
        while (prefix.size() < limit) {
            int count = input.read(buffer, 0, Math.min(buffer.length, limit - prefix.size()));
            if (count <= 0) break;
            prefix.write(buffer, 0, count);
        }
        return prefix.toByteArray();
    }

    private static final class Range {
        final long startMs;
        final long endMs;

        Range(long startMs, long endMs) {
            this.startMs = startMs;
            this.endMs = endMs;
        }

        boolean contains(long positionMs) {
            return positionMs >= startMs && positionMs < endMs;
        }
    }

    private static final class Schedule {
        final long durationMs;
        final List<Range> ranges;

        Schedule(long durationMs, List<Range> ranges) {
            this.durationMs = durationMs;
            this.ranges = ranges;
        }
    }
}
