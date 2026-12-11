package app.morphe.extension.youtube.patches.originaltitles;

import java.time.Instant;
import java.time.ZoneId;
import java.util.function.LongSupplier;

/**
 * How much of YouTube the supply of captions may read: one video every 3 seconds, a number of videos a day,
 * and nothing for a while after YouTube took the app for a bot. The pause is 30 minutes, doubles each time
 * it happens again up to 6 hours, and starts over after a read that worked. Nothing is kept after a restart.
 */
final class AiSupplyLimits {

    static final long READ_INTERVAL_MILLIS = 3_000;
    static final long FIRST_BOT_PAUSE_MILLIS = 30 * 60 * 1000L;
    static final long MAX_BOT_PAUSE_MILLIS = 6 * 60 * 60 * 1000L;
    static final int DEFAULT_DAILY_CAP = 300;

    enum Verdict {
        /** The video can be read now. */
        GO,
        /** The video can be read after {@link #waitMillis()}. */
        WAIT,
        /** No video is read until the pause after a bot check has passed. */
        BOT_PAUSED,
        /** No video is read until the next day. */
        DAILY_CAP,
    }

    private final LongSupplier clock;
    private final ZoneId zone;
    private final int dailyCap;

    private long nextReadMillis;
    private long botPauseUntilMillis;
    private long botPauseLengthMillis;
    private long day = Long.MIN_VALUE;
    private int readToday;

    AiSupplyLimits(LongSupplier clock, ZoneId zone, int dailyCap) {
        this.clock = clock;
        this.zone = zone;
        this.dailyCap = dailyCap;
    }

    private void rollOverDay(long now) {
        final long today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay();
        if (today != day) {
            day = today;
            readToday = 0;
        }
    }

    synchronized Verdict check() {
        final long now = clock.getAsLong();
        rollOverDay(now);
        if (now < botPauseUntilMillis) {
            return Verdict.BOT_PAUSED;
        }
        if (readToday >= dailyCap) {
            return Verdict.DAILY_CAP;
        }
        return now < nextReadMillis ? Verdict.WAIT : Verdict.GO;
    }

    synchronized long waitMillis() {
        return Math.max(0, nextReadMillis - clock.getAsLong());
    }

    synchronized long botPauseRemainingMillis() {
        return Math.max(0, botPauseUntilMillis - clock.getAsLong());
    }

    /** A video is about to be read. */
    synchronized void recordRead() {
        final long now = clock.getAsLong();
        rollOverDay(now);
        readToday++;
        nextReadMillis = now + READ_INTERVAL_MILLIS;
    }

    /** YouTube took the app for a bot. A second one while the pause lasts does not make it longer. */
    synchronized void botCheck() {
        final long now = clock.getAsLong();
        if (now < botPauseUntilMillis) {
            return;
        }
        botPauseLengthMillis = botPauseLengthMillis == 0
                ? FIRST_BOT_PAUSE_MILLIS : Math.min(botPauseLengthMillis * 2, MAX_BOT_PAUSE_MILLIS);
        botPauseUntilMillis = now + botPauseLengthMillis;
    }

    /** A video was read without a bot check. */
    synchronized void readSucceeded() {
        botPauseLengthMillis = 0;
    }

    synchronized int readToday() {
        rollOverDay(clock.getAsLong());
        return readToday;
    }
}
