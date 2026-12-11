package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.ArrayList;

/**
 * Limits the requests for AI titles, so scrolling a feed does not make dozens of requests at once:
 * a few run at the same time, and the others wait in a queue that drops its oldest video when it is full.
 */
final class AiTitleQueue {

    private final int maxInFlight;
    private final int maxQueued;
    private final Deque<String> queued = new ArrayDeque<>();
    private int inFlight;

    AiTitleQueue(int maxInFlight, int maxQueued) {
        this.maxInFlight = maxInFlight;
        this.maxQueued = maxQueued;
    }

    /**
     * @return The video that was dropped to make room, or null if none was.
     */
    @Nullable
    synchronized String offer(String videoId) {
        if (queued.contains(videoId)) {
            return null;
        }
        String dropped = queued.size() >= maxQueued ? queued.pollFirst() : null;
        queued.addLast(videoId);
        return dropped;
    }

    /**
     * @return The next video to ask about, which counts as in flight until {@link #finished()},
     *         or null if none is waiting or the limit is reached.
     */
    @Nullable
    synchronized String next() {
        if (inFlight >= maxInFlight || queued.isEmpty()) {
            return null;
        }
        inFlight++;
        return queued.pollFirst();
    }

    synchronized void finished() {
        if (inFlight > 0) {
            inFlight--;
        }
    }

    synchronized int inFlight() {
        return inFlight;
    }

    synchronized int queuedCount() {
        return queued.size();
    }

    /** @return The videos that were waiting, which are no longer queued. */
    synchronized List<String> clear() {
        List<String> videoIds = new ArrayList<>(queued);
        queued.clear();
        return videoIds;
    }
}
