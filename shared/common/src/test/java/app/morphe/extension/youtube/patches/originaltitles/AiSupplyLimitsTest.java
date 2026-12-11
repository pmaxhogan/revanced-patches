package app.morphe.extension.youtube.patches.originaltitles;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import app.morphe.extension.youtube.patches.originaltitles.AiSupplyLimits.Verdict;

public class AiSupplyLimitsTest {

    /** 2026-12-10 12:00:00 UTC, in milliseconds. */
    private static final long NOON = 1_796_904_000_000L;
    private static final long MINUTE = 60_000L;
    private static final long HOUR = 60 * MINUTE;

    private final AtomicLong now = new AtomicLong(NOON);

    private AiSupplyLimits limits(int dailyCap) {
        return new AiSupplyLimits(now::get, ZoneOffset.UTC, dailyCap);
    }

    @Test
    public void aVideoIsReadAtMostEveryThreeSeconds() {
        AiSupplyLimits limits = limits(300);
        assertEquals(Verdict.GO, limits.check());
        limits.recordRead();
        assertEquals(Verdict.WAIT, limits.check());
        assertEquals(3_000, limits.waitMillis());
        now.addAndGet(2_999);
        assertEquals(Verdict.WAIT, limits.check());
        assertEquals(1, limits.waitMillis());
        now.addAndGet(1);
        assertEquals(Verdict.GO, limits.check());
    }

    @Test
    public void aDayHasACapOfVideosAndTheNextDayStartsOver() {
        AiSupplyLimits limits = limits(3);
        for (int i = 0; i < 3; i++) {
            assertEquals(Verdict.GO, limits.check());
            limits.recordRead();
            now.addAndGet(3_000);
        }
        assertEquals(3, limits.readToday());
        assertEquals(Verdict.DAILY_CAP, limits.check());
        // 11 hours later it is 23:00 and still the same day.
        now.addAndGet(11 * HOUR - 9_000);
        assertEquals(Verdict.DAILY_CAP, limits.check());
        // After midnight.
        now.addAndGet(HOUR + MINUTE);
        assertEquals(Verdict.GO, limits.check());
        assertEquals(0, limits.readToday());
    }

    @Test
    public void theDefaultCapIsThreeHundredVideosADay() {
        AiSupplyLimits limits = limits(AiSupplyLimits.DEFAULT_DAILY_CAP);
        for (int i = 0; i < 300; i++) {
            assertEquals(Verdict.GO, limits.check());
            limits.recordRead();
            now.addAndGet(3_000);
        }
        // 300 reads of 3 seconds are 15 minutes, in the same day.
        assertEquals(Verdict.DAILY_CAP, limits.check());
    }

    @Test
    public void aBotCheckStopsAllReadsForThirtyMinutesAndTheNextOneForTwiceAsLong() {
        AiSupplyLimits limits = limits(300);
        limits.botCheck();
        assertEquals(Verdict.BOT_PAUSED, limits.check());
        assertEquals(30 * MINUTE, limits.botPauseRemainingMillis());
        now.addAndGet(30 * MINUTE - 1);
        assertEquals(Verdict.BOT_PAUSED, limits.check());
        now.addAndGet(1);
        assertEquals(Verdict.GO, limits.check());

        limits.botCheck();
        assertEquals(60 * MINUTE, limits.botPauseRemainingMillis());
        now.addAndGet(60 * MINUTE);
        limits.botCheck();
        assertEquals(120 * MINUTE, limits.botPauseRemainingMillis());
    }

    @Test
    public void theBotCheckPauseGrowsUpToSixHours() {
        AiSupplyLimits limits = limits(300);
        long expected = 30 * MINUTE;
        for (int i = 0; i < 12; i++) {
            limits.botCheck();
            assertEquals(Math.min(expected, 6 * HOUR), limits.botPauseRemainingMillis());
            now.addAndGet(limits.botPauseRemainingMillis());
            expected *= 2;
        }
        limits.botCheck();
        assertEquals(6 * HOUR, limits.botPauseRemainingMillis());
    }

    @Test
    public void aReadThatWorkedStartsThePauseOverAndANewBotCheckWhileItLastsIsNotLonger() {
        AiSupplyLimits limits = limits(300);
        limits.botCheck();
        now.addAndGet(30 * MINUTE);
        limits.botCheck();
        assertEquals(60 * MINUTE, limits.botPauseRemainingMillis());
        // Again at once: the pause is the one that is running.
        limits.botCheck();
        assertEquals(60 * MINUTE, limits.botPauseRemainingMillis());
        now.addAndGet(60 * MINUTE);
        limits.readSucceeded();
        limits.botCheck();
        assertEquals(30 * MINUTE, limits.botPauseRemainingMillis());
    }

    @Test
    public void aBotPauseComesBeforeTheOtherLimits() {
        AiSupplyLimits limits = limits(1);
        limits.recordRead();
        limits.botCheck();
        assertEquals(Verdict.BOT_PAUSED, limits.check());
    }

    /** A store that is kept as long as the test, as the preferences of the app are after the process is killed. */
    private static final class MemoryStore implements AiSupplyLimits.Store {
        AiSupplyLimits.State kept;
        int loads;
        int saves;
        boolean failing;

        @Override
        public AiSupplyLimits.State load() {
            loads++;
            if (failing) {
                throw new IllegalStateException("no disk");
            }
            return kept;
        }

        @Override
        public void save(AiSupplyLimits.State state) {
            saves++;
            if (failing) {
                throw new IllegalStateException("no disk");
            }
            kept = state;
        }
    }

    private AiSupplyLimits restarted(MemoryStore store, int dailyCap) {
        return new AiSupplyLimits(now::get, ZoneOffset.UTC, dailyCap, store);
    }

    @Test
    public void aBotPauseGoesOnAfterTheProcessWasKilledAndTheNextOneIsLonger() {
        MemoryStore store = new MemoryStore();
        AiSupplyLimits first = restarted(store, 300);
        first.botCheck();
        now.addAndGet(10 * MINUTE);

        AiSupplyLimits second = restarted(store, 300);
        assertEquals(Verdict.BOT_PAUSED, second.check());
        assertEquals(20 * MINUTE, second.botPauseRemainingMillis());
        now.addAndGet(20 * MINUTE);
        assertEquals(Verdict.GO, second.check());

        // The second bot check after a restart is the second of the streak: twice as long.
        AiSupplyLimits third = restarted(store, 300);
        third.botCheck();
        assertEquals(60 * MINUTE, third.botPauseRemainingMillis());
        AiSupplyLimits fourth = restarted(store, 300);
        assertEquals(Verdict.BOT_PAUSED, fourth.check());
        assertEquals(60 * MINUTE, fourth.botPauseRemainingMillis());
        // A read that worked ends the streak, and that is kept too.
        now.addAndGet(60 * MINUTE);
        fourth.readSucceeded();
        AiSupplyLimits fifth = restarted(store, 300);
        fifth.botCheck();
        assertEquals(30 * MINUTE, fifth.botPauseRemainingMillis());
    }

    @Test
    public void theCountOfTheDayGoesOnAfterARestartAndStartsOverTheNextDay() {
        MemoryStore store = new MemoryStore();
        AiSupplyLimits first = restarted(store, 3);
        first.recordRead();
        now.addAndGet(3_000);
        first.recordRead();
        now.addAndGet(3_000);

        AiSupplyLimits second = restarted(store, 3);
        assertEquals(2, second.readToday());
        assertEquals(Verdict.GO, second.check());
        second.recordRead();
        now.addAndGet(3_000);
        AiSupplyLimits third = restarted(store, 3);
        assertEquals(3, third.readToday());
        assertEquals(Verdict.DAILY_CAP, third.check());

        // After midnight, and after another restart.
        now.addAndGet(13 * HOUR);
        AiSupplyLimits fourth = restarted(store, 3);
        assertEquals(Verdict.GO, fourth.check());
        assertEquals(0, fourth.readToday());
    }

    @Test
    public void nothingIsReadUntilTheLimitsAreUsedAndAChangeIsKeptWhenItHappens() {
        MemoryStore store = new MemoryStore();
        AiSupplyLimits limits = restarted(store, 300);
        assertEquals(0, store.loads);
        limits.check();
        limits.check();
        assertEquals(1, store.loads);
        assertEquals(0, store.saves);
        limits.recordRead();
        assertEquals(1, store.saves);
        // A read that worked changes nothing when there was no bot check.
        limits.readSucceeded();
        assertEquals(1, store.saves);
        limits.botCheck();
        assertEquals(2, store.saves);
        // A bot check while the pause lasts is no change.
        limits.botCheck();
        assertEquals(2, store.saves);
    }

    @Test
    public void aStateThatIsNotPossibleIsNotTrusted() {
        MemoryStore store = new MemoryStore();
        // A pause of days, as if the clock was changed, and a count that is negative.
        store.kept = new AiSupplyLimits.State(NOON + 100 * HOUR, 100 * HOUR, 0, -5);
        AiSupplyLimits limits = restarted(store, 300);
        assertEquals(Verdict.BOT_PAUSED, limits.check());
        assertEquals(6 * HOUR, limits.botPauseRemainingMillis());
        assertEquals(0, limits.readToday());
    }

    @Test
    public void limitsThatCannotBeKeptAreThoseOfTheProcess() {
        MemoryStore store = new MemoryStore();
        store.failing = true;
        AiSupplyLimits limits = restarted(store, 2);
        assertEquals(Verdict.GO, limits.check());
        limits.recordRead();
        now.addAndGet(3_000);
        limits.recordRead();
        now.addAndGet(3_000);
        assertEquals(Verdict.DAILY_CAP, limits.check());
        limits.botCheck();
        assertEquals(Verdict.BOT_PAUSED, limits.check());
    }
}
