package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * What is known about the AI titles, kept apart from every cache of the original and DeArrow titles:
 * an AI title is never the original title and never a DeArrow title, so it is only ever stored here.
 * <p>
 * A video is {@link State#ELIGIBLE} once DeArrow answered and has no title for it,
 * {@link State#PENDING} while its title is being asked for, {@link State#WAITING} until a time at which
 * it is looked up again, {@link State#READY} with the title,
 * or {@link State#NONE} until a time if the server has no title for it.
 */
final class AiTitleStore {

    enum State {ELIGIBLE, PENDING, WAITING, READY, NONE}

    /**
     * A video that waits to be looked up again counts as pending a little longer than its time,
     * as the timer that looks it up is not exact, and is not pending for ever if the timer is lost.
     */
    static final long WAITING_GRACE_MILLISECONDS = 30_000;

    private record Entry(State state, @Nullable String title, long retryAtMillis) {
    }

    private final LongSupplier clock;

    /** Video id -> state, bounded like the other caches of the titles. */
    private final Map<String, Entry> entries;

    /** The AI titles, to tell them by their text where the video id is not known. */
    private final Set<String> titles;

    AiTitleStore(LongSupplier clock, int maxVideos) {
        this.clock = clock;
        this.entries = boundedMap(maxVideos);
        this.titles = Collections.newSetFromMap(boundedMap(maxVideos));
    }

    private static <K, V> Map<K, V> boundedMap(int maxSize) {
        return new LinkedHashMap<>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxSize;
            }
        };
    }

    /**
     * DeArrow has no title for the video, so an AI title can be asked for. Known videos are left as they are.
     */
    synchronized void markEligible(String videoId) {
        entries.putIfAbsent(videoId, new Entry(State.ELIGIBLE, null, 0));
    }

    /**
     * @return If a title can be asked for now: the video is eligible, or the time of its answer
     *         that had no title has passed.
     */
    synchronized boolean canRequest(String videoId) {
        Entry entry = entries.get(videoId);
        return entry != null && (entry.state() == State.ELIGIBLE
                || ((entry.state() == State.NONE || entry.state() == State.WAITING)
                && clock.getAsLong() >= entry.retryAtMillis()));
    }

    /**
     * @return If the video was eligible and is now pending, so the caller is the one that asks for the title.
     */
    synchronized boolean tryBeginRequest(String videoId) {
        if (!canRequest(videoId)) {
            return false;
        }
        entries.put(videoId, new Entry(State.PENDING, null, 0));
        return true;
    }

    /** The request did not finish, such as when it was dropped or the requests are paused. */
    synchronized void release(String videoId) {
        Entry entry = entries.get(videoId);
        if (entry != null && entry.state() == State.PENDING) {
            entries.put(videoId, new Entry(State.ELIGIBLE, null, 0));
        }
    }

    synchronized void ready(String videoId, String title) {
        entries.put(videoId, new Entry(State.READY, title, 0));
        titles.add(title);
    }

    /** The video is looked up again at the time, and its texts are laid out again when that is done. */
    synchronized void waitUntil(String videoId, long retryAtMillis) {
        entries.put(videoId, new Entry(State.WAITING, null, retryAtMillis));
    }

    synchronized void none(String videoId, long retryAtMillis) {
        entries.put(videoId, new Entry(State.NONE, null, retryAtMillis));
    }

    synchronized boolean isPending(String videoId) {
        Entry entry = entries.get(videoId);
        return entry != null && (entry.state() == State.PENDING
                || (entry.state() == State.WAITING
                && clock.getAsLong() < entry.retryAtMillis() + WAITING_GRACE_MILLISECONDS));
    }

    @Nullable
    synchronized String getReady(String videoId) {
        Entry entry = entries.get(videoId);
        return entry != null && entry.state() == State.READY ? entry.title() : null;
    }

    /**
     * @return If the title is the AI title of the video.
     */
    synchronized boolean isAiTitle(@Nullable String videoId, @Nullable String title) {
        if (videoId == null || title == null) {
            return false;
        }
        Entry entry = entries.get(videoId);
        return entry != null && entry.state() == State.READY && entry.title().equals(title.trim());
    }

    /**
     * @return If the text is the AI title of some video, for the texts that are not known by their video.
     */
    synchronized boolean isAiText(@Nullable String title) {
        return title != null && titles.contains(title.trim());
    }
}
