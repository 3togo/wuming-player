package com.wuming.android.tv.server.process;


import com.wuming.android.tv.App;
import com.wuming.android.tv.server.CastMediaAccess;
import com.wuming.android.tv.utils.AppLog;

import java.io.File;
import java.io.IOException;
import java.util.Map;

/** Lossless TS-to-MP4 remuxing and segment downloading for cast relay. */
final class TsToMp4Remuxer {

    private static final String TAG = "CastMediaRelay";

    static final long MP4_REMUX_LIMIT = 32L * 1024 * 1024;
    private static final long MP4_CACHE_LIMIT = 64L * 1024 * 1024;
    private static final CastRemuxCache MP4_CACHE = new CastRemuxCache(MP4_CACHE_LIMIT, 8);

    private TsToMp4Remuxer() {
    }

    static CastRemuxCache.Lease obtainRemuxedMp4(CastMediaAccess.Relay relay, AggregatedMedia media) {
        CastRemuxCache.Key key = new CastRemuxCache.Key(relay.url(), relay.headers());
        try {
            return MP4_CACHE.open(key, () -> buildRemuxedMp4(media, key.headers()));
        } catch (IOException error) {
            AppLog.e(TAG, "TS to MP4 preparation failed; falling back to progressive TS", error);
            return null;
        }
    }

    private static File buildRemuxedMp4(AggregatedMedia media, Map<String, String> headers) throws IOException {
        File temp = null;
        File mp4 = null;
        try {
            temp = downloadSegments(media, headers);
            mp4 = File.createTempFile("cast-", ".mp4", relayContextDir());
            if (!remuxToMp4(temp, mp4)) return null;
            File result = mp4;
            mp4 = null;
            return result;
        } finally {
            if (temp != null) temp.delete();
            if (mp4 != null) mp4.delete();
        }
    }

    private static File relayContextDir() {
        File dir = App.get().getCacheDir();
        return dir != null ? dir : new File("/data/local/tmp");
    }

    private static File downloadSegments(AggregatedMedia media, Map<String, String> headers) throws IOException {
        long[] sizes = new long[media.segments.size()];
        for (int i = 0; i < sizes.length; i++) sizes[i] = media.starts[i + 1] - media.starts[i];
        return CastSegmentDownloader.download(relayContextDir(), sizes, MP4_REMUX_LIMIT,
                index -> RelayHttpClient.upstreamCall(media.segments.get(index), headers, null, null));
    }

    static boolean remuxToMp4(File tsFile, File mp4File) {
        return TsMedia3Remuxer.remux(tsFile, mp4File, MP4_REMUX_LIMIT, MP4_CACHE_LIMIT);
    }

}
