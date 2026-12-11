package app.morphe.extension.youtube.patches.originaltitles;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** The store, the back-off and the queue of the AI titles. */
public class AiTitleStateTest {

    private final AtomicLong now = new AtomicLong(1_000_000);

    // region store

    @Test
    public void storeFollowsOneVideoThroughItsStates() {
        AiTitleStore store = new AiTitleStore(now::get, 10);
        assertFalse(store.canRequest("video"));
        assertFalse(store.tryBeginRequest("video"));

        store.markEligible("video");
        assertTrue(store.canRequest("video"));
        assertTrue(store.tryBeginRequest("video"));
        assertTrue(store.isPending("video"));
        // Only one caller asks.
        assertFalse(store.tryBeginRequest("video"));
        assertFalse(store.canRequest("video"));

        store.ready("video", "The AI title");
        assertFalse(store.isPending("video"));
        assertEquals("The AI title", store.getReady("video"));
        assertFalse(store.tryBeginRequest("video"));
    }

    @Test
    public void aVideoThatWaitsIsPendingUntilItsTimeAndIsAskedAgainAfterIt() {
        AiTitleStore store = new AiTitleStore(now::get, 10);
        store.markEligible("video");
        store.tryBeginRequest("video");
        store.waitUntil("video", now.get() + 60_000);

        // The texts laid out while it waits are laid out again when it is done.
        assertTrue(store.isPending("video"));
        assertFalse(store.canRequest("video"));
        assertFalse(store.tryBeginRequest("video"));
        assertNull(store.getReady("video"));

        now.addAndGet(60_000);
        assertTrue(store.canRequest("video"));
        assertTrue(store.isPending("video"));
        assertTrue(store.tryBeginRequest("video"));
        assertTrue(store.isPending("video"));
        assertFalse(store.canRequest("video"));
    }

    @Test
    public void lookUpsAgainAreBoundedPerVideoAtOnceAndInDistance() {
        AiLookUpLimits limits = new AiLookUpLimits(3, 2, 600_000, 100);
        // A time that is far away is not waited for.
        assertFalse(limits.tryReserve("a", 600_001));
        assertTrue(limits.tryReserve("a", 600_000));
        assertTrue(limits.tryReserve("b", 0));
        // At most 2 videos wait at the same time.
        assertFalse(limits.tryReserve("c", 1_000));
        assertEquals(2, limits.waiting());
        limits.fired();
        assertTrue(limits.tryReserve("c", 1_000));
        limits.fired();
        limits.fired();
        assertEquals(0, limits.waiting());
        // At most 3 times for one video.
        assertTrue(limits.tryReserve("a", 1_000));
        limits.fired();
        assertTrue(limits.tryReserve("a", 1_000));
        limits.fired();
        assertFalse(limits.tryReserve("a", 1_000));
        assertEquals(0, limits.waiting());
        // Another video is not affected.
        assertTrue(limits.tryReserve("d", 1_000));
    }

    @Test
    public void aTimerThatIsLostDoesNotLeaveAVideoPendingForEver() {
        AiTitleStore store = new AiTitleStore(now::get, 10);
        store.waitUntil("video", now.get() + 1_000);
        now.addAndGet(1_000 + AiTitleStore.WAITING_GRACE_MILLISECONDS);
        assertFalse(store.isPending("video"));
        // It is asked about at the next layout of its title.
        assertTrue(store.canRequest("video"));
        assertTrue(store.tryBeginRequest("video"));
    }

    @Test
    public void markingEligibleDoesNotUndoAnAnswer() {
        AiTitleStore store = new AiTitleStore(now::get, 10);
        store.markEligible("video");
        store.tryBeginRequest("video");
        store.ready("video", "The AI title");
        store.markEligible("video");
        assertEquals("The AI title", store.getReady("video"));
    }

    @Test
    public void noneIsAskedAgainAfterItsTime() {
        AiTitleStore store = new AiTitleStore(now::get, 10);
        store.markEligible("video");
        store.tryBeginRequest("video");
        store.none("video", now.get() + 1000);
        assertFalse(store.canRequest("video"));
        assertNull(store.getReady("video"));
        now.addAndGet(999);
        assertFalse(store.canRequest("video"));
        now.addAndGet(1);
        assertTrue(store.canRequest("video"));
        assertTrue(store.tryBeginRequest("video"));
    }

    @Test
    public void releasedRequestCanBeAskedAgain() {
        AiTitleStore store = new AiTitleStore(now::get, 10);
        store.markEligible("video");
        store.tryBeginRequest("video");
        store.release("video");
        assertFalse(store.isPending("video"));
        assertTrue(store.canRequest("video"));

        // A release does not undo an answer.
        store.tryBeginRequest("video");
        store.ready("video", "The AI title");
        store.release("video");
        assertEquals("The AI title", store.getReady("video"));
    }

    @Test
    public void aiTitleIsKnownByVideoAndByText() {
        AiTitleStore store = new AiTitleStore(now::get, 10);
        store.markEligible("video");
        store.tryBeginRequest("video");
        assertFalse(store.isAiTitle("video", "The AI title"));
        store.ready("video", "The AI title");

        assertTrue(store.isAiTitle("video", "The AI title"));
        assertTrue(store.isAiTitle("video", "  The AI title "));
        assertFalse(store.isAiTitle("video", "The original title"));
        assertFalse(store.isAiTitle("other", "The AI title"));
        assertFalse(store.isAiTitle(null, "The AI title"));
        assertFalse(store.isAiTitle("video", null));
        assertTrue(store.isAiText("The AI title"));
        assertFalse(store.isAiText("The original title"));
        assertFalse(store.isAiText(null));
    }

    @Test
    public void storeIsBounded() {
        AiTitleStore store = new AiTitleStore(now::get, 3);
        for (int i = 0; i < 5; i++) {
            store.markEligible("video" + i);
            store.tryBeginRequest("video" + i);
            store.ready("video" + i, "Title " + i);
        }
        assertNull(store.getReady("video0"));
        assertNull(store.getReady("video1"));
        assertEquals("Title 4", store.getReady("video4"));
        assertFalse(store.isAiText("Title 0"));
        assertTrue(store.isAiText("Title 4"));
    }

    // endregion

    // region back-off

    @Test
    public void everythingStopsForTheTimeTheServerAsked() {
        AiTitleBackoff backoff = new AiTitleBackoff(now::get);
        assertTrue(backoff.canRequest("settings"));
        backoff.pauseFor(90);
        assertFalse(backoff.canRequest("settings"));
        assertEquals(90_000, backoff.pauseRemainingMillis());
        now.addAndGet(89_999);
        assertFalse(backoff.canRequest("settings"));
        now.addAndGet(1);
        assertTrue(backoff.canRequest("settings"));
    }

    @Test
    public void networkErrorStopsRequestsForFiveMinutes() {
        AiTitleBackoff backoff = new AiTitleBackoff(now::get);
        backoff.networkError();
        now.addAndGet(5 * 60_000 - 1);
        assertFalse(backoff.canRequest("settings"));
        now.addAndGet(1);
        assertTrue(backoff.canRequest("settings"));
        backoff.pauseFor(0);
        assertEquals(5 * 60_000, backoff.pauseRemainingMillis());
    }

    @Test
    public void laterErrorNeverShortensThePause() {
        AiTitleBackoff backoff = new AiTitleBackoff(now::get);
        backoff.pauseFor(600);
        backoff.pauseFor(10);
        assertEquals(600_000, backoff.pauseRemainingMillis());
    }

    @Test
    public void refusedTokenStopsUntilTheSettingsChange() {
        AiTitleBackoff backoff = new AiTitleBackoff(now::get);
        backoff.unauthorized("server\nold token");
        assertFalse(backoff.canRequest("server\nold token"));
        now.addAndGet(24 * 60 * 60_000L);
        assertFalse(backoff.canRequest("server\nold token"));
        assertTrue(backoff.canRequest("server\nnew token"));
        // The change is remembered, the old token is not refused again by the stale state.
        assertTrue(backoff.canRequest("server\nnew token"));
    }

    // endregion

    // region queue

    @Test
    public void queueRunsAtMostTwoAndKeepsTheOrder() {
        AiTitleQueue queue = new AiTitleQueue(2, 10);
        for (String id : List.of("a", "b", "c", "d")) {
            assertNull(queue.offer(id));
        }
        assertEquals("a", queue.next());
        assertEquals("b", queue.next());
        assertNull(queue.next());
        assertEquals(2, queue.inFlight());
        queue.finished();
        assertEquals("c", queue.next());
        assertNull(queue.next());
        queue.finished();
        queue.finished();
        assertEquals("d", queue.next());
        assertNull(queue.next());
    }

    @Test
    public void fullQueueDropsItsOldestVideo() {
        AiTitleQueue queue = new AiTitleQueue(2, 3);
        assertNull(queue.offer("a"));
        assertNull(queue.offer("b"));
        assertNull(queue.offer("c"));
        assertEquals("a", queue.offer("d"));
        assertEquals("b", queue.offer("e"));
        assertEquals(3, queue.queuedCount());
        assertEquals("c", queue.next());
        assertEquals("d", queue.next());
        assertNull(queue.next());
    }

    @Test
    public void videoIsQueuedOnce() {
        AiTitleQueue queue = new AiTitleQueue(2, 3);
        assertNull(queue.offer("a"));
        assertNull(queue.offer("a"));
        assertEquals(1, queue.queuedCount());
    }

    @Test
    public void clearedQueueReturnsTheWaitingVideos() {
        AiTitleQueue queue = new AiTitleQueue(1, 5);
        queue.offer("a");
        queue.offer("b");
        queue.offer("c");
        assertEquals("a", queue.next());
        assertEquals(List.of("b", "c"), queue.clear());
        assertEquals(0, queue.queuedCount());
        assertNull(queue.next());
        queue.finished();
        queue.finished();
        assertEquals(0, queue.inFlight());
    }

    // endregion
}
