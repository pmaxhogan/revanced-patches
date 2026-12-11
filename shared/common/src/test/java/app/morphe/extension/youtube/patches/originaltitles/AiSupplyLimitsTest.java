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
}
