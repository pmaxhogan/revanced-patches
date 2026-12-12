package app.vantage.extension.music;

import android.util.Log;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.utils.Utils;
import app.reseam.runtime.Export;

/**
 * Plays a song whose download ended early past the point where the saved part ends.
 *
 * <p>Music stores a length next to the bytes it saves. A download that ends early can leave a length
 * that only covers the saved part. The player looks at the downloads before it streams, takes that
 * length for the length of the song, and then reads nothing for the next segment and fails with
 * "position out of range" for every later one, on every retry. It never streams the rest.
 *
 * <p>A stored length shorter than what is asked for is wrong, so it is ignored here. The app's cache
 * source then does what it does for any bytes it does not have: it reads them from the network, or
 * saves them if the song is being saved again.
 *
 * <p>Once the network has delivered the first missing part, the download is removed with the app's own
 * action, so the song shows as not downloaded and can be saved again. Nothing is removed while offline,
 * since the missing part never arrives. The action keeps the file of a song that is in a downloaded
 * album or playlist, so such a song is streamed past its end each time.
 */
@SuppressWarnings("unused")
public final class CutOffDownload {
    private static final String TAG = "VantageCutOff";

    /** What the app uses for a length it does not know. */
    private static final long UNKNOWN_LENGTH = -1;

    /** The app's id of the list that holds the songs saved one by one. */
    private static final String SINGLE_SONGS_PLAYLIST_ID = "PPSV";

    /** The player opens a new source for each segment, and the removal takes a moment. */
    private static final long REMOVE_AGAIN_AFTER_MILLISECONDS = 60_000;

    /** Cache keys of the cut-off downloads, by the cache source that is about to stream the rest. */
    private static final Map<Object, String> streaming = Collections.synchronizedMap(new WeakHashMap<>());

    /** When the removal of a video was last asked for. */
    private static final Map<String, Long> removed = new HashMap<>();

    private static volatile WeakReference<Object> trackDownloads = new WeakReference<>(null);

    private CutOffDownload() {
    }

    /** Injection point. Called with the app's object that saves and removes single songs. */
    @Export
    public static void onTrackDownloads(Object controller) {
        trackDownloads = new WeakReference<>(controller);
    }

    /**
     * Injection point. Called when a cache source opens a request, with the length the cache stores.
     *
     * @param source  The cache source.
     * @param request What it was asked to open.
     * @return The stored length, or -1 to go on without it.
     */
    @Export
    public static long onStoredLength(long stored, Object source, Object request) {
        final long position = requestPosition(request), length = requestLength(request);
        final long usable = usableLength(stored, position, length);
        if (usable == stored) return stored;
        try {
            final Object cache = sourceCache(source);
            final String key = requestKey(request);
            final boolean downloads = isDownloads(cache), saving = sourceSink(source) != null;
            Log.i(TAG, key + ": stored length " + stored + " is too short for " + position + "+" + length
                    + (downloads ? " (downloads)" : " (streaming cache)") + (saving ? " (saving)" : ""));
            if (key != null && shouldRemove(stored, position, downloads, saving,
                    isSaved(cache, key, position, length))) {
                streaming.put(source, key);
            } else {
                streaming.remove(source);
            }
        } catch (Throwable ex) {
            Log.e(TAG, "could not check the download", ex);
        }
        return usable;
    }

    /** Injection point. Called when a cache source has opened a request, so its first bytes are available. */
    @Export
    public static void onOpened(Object source) {
        if (streaming.isEmpty()) return;
        String videoId = videoId(streaming.remove(source));
        if (videoId == null) return;
        synchronized (removed) {
            final long now = System.currentTimeMillis();
            Long last = removed.get(videoId);
            if (last != null && now - last < REMOVE_AGAIN_AFTER_MILLISECONDS) return;
            removed.put(videoId, now);
        }
        Utils.runOnMainThread(() -> remove(videoId));
    }

    private static void remove(String videoId) {
        try {
            Utils.showToastShort("Incomplete download: streaming the rest");
            Object controller = trackDownloads.get();
            if (controller == null) {
                Log.i(TAG, videoId + ": streaming the rest, the app is not ready to remove the download");
                return;
            }
            Log.i(TAG, videoId + ": streaming the rest, removing the download");
            removeDownload(controller, videoId, SINGLE_SONGS_PLAYLIST_ID);
        } catch (Throwable ex) {
            Log.e(TAG, "could not remove the download", ex);
        }
    }

    /** @return The stored length, or -1 if the request goes past it. */
    static long usableLength(long stored, long position, long length) {
        if (stored == UNKNOWN_LENGTH || length == UNKNOWN_LENGTH) return stored;
        // For a request without a length, the app's downloads source fills in the stored length itself,
        // counted from the start of the song and not from the position.
        if (length == stored) return stored;
        return stored - position < length ? UNKNOWN_LENGTH : stored;
    }

    /**
     * @param downloads If the bytes are of a download, and not of the streaming cache.
     * @param saving    If the source saves what it streams, so a download is running.
     * @param saved     If the requested bytes are saved, so only the stored length is wrong.
     * @return If the request starts past the end of a cut-off download, so its first byte has to be streamed.
     */
    static boolean shouldRemove(long stored, long position, boolean downloads, boolean saving, boolean saved) {
        return downloads && !saving && !saved && position >= stored;
    }

    /** @return The video of a cache key, such as "videoId.251.1797023737536869", or null if it is no such key. */
    static String videoId(String key) {
        if (key == null || key.indexOf('.') != 11) return null;
        String videoId = key.substring(0, 11);
        return videoId.matches("[A-Za-z0-9_-]{11}") ? videoId : null;
    }

    // The patch writes the bodies of these, since the names in the app are obfuscated.

    /** @return The cache key of a request, or null if it has none. */
    @Export
    public static native String requestKey(Object request);

    /** @return The first byte of a request. */
    @Export
    public static native long requestPosition(Object request);

    /** @return The number of bytes of a request, or -1 if it has none. */
    @Export
    public static native long requestLength(Object request);

    /** @return The cache a source reads. */
    @Export
    public static native Object sourceCache(Object source);

    /** @return Where a source saves what it streams, or null if it only reads. */
    @Export
    public static native Object sourceSink(Object source);

    /** @return If the cache holds the downloads. */
    @Export
    public static native boolean isDownloads(Object cache);

    /** @return If the cache has all of these bytes. */
    @Export
    public static native boolean isSaved(Object cache, String key, long position, long length);

    /** Removes a song from a downloaded list, and its file if no other downloaded list has the song. */
    @Export
    public static native void removeDownload(Object controller, String videoId, String playlistId);
}
