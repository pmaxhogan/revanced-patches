package app.morphe.extension.youtube.patches.originaltitles;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounds the timers that look a video up again when the server said it is not ready: a few times for
 * a video, for a few videos at a time, and not for a time that is far away.
 */
final class AiLookUpLimits {

    private final int maxPerVideo;
    private final int maxWaiting;
    private final long maxDelayMillis;
    private final Map<String, Integer> times;
    private int waiting;

    AiLookUpLimits(int maxPerVideo, int maxWaiting, long maxDelayMillis, int maxVideosRemembered) {
        this.maxPerVideo = maxPerVideo;
        this.maxWaiting = maxWaiting;
        this.maxDelayMillis = maxDelayMillis;
        this.times = new LinkedHashMap<>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
                return size() > maxVideosRemembered;
            }
        };
    }

    /**
     * @return If a timer can be set for the video. Then it counts as waiting until {@link #fired()}.
     */
    synchronized boolean tryReserve(String videoId, long delayMillis) {
        if (delayMillis > maxDelayMillis || waiting >= maxWaiting) {
            return false;
        }
        final int used = times.getOrDefault(videoId, 0);
        if (used >= maxPerVideo) {
            return false;
        }
        times.put(videoId, used + 1);
        waiting++;
        return true;
    }

    /** A timer fired, or could not be set. */
    synchronized void fired() {
        if (waiting > 0) {
            waiting--;
        }
    }

    synchronized int waiting() {
        return waiting;
    }
}
