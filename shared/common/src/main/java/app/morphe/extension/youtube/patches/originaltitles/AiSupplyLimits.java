package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.util.function.LongSupplier;

/**
 * How much of YouTube the supply of captions may read: one video every 3 seconds, a number of videos a day,
 * and nothing for a while after YouTube took the app for a bot. The pause is 30 minutes, doubles each time
 * it happens again up to 6 hours, and starts over after a read that worked.
 * <p>
 * What the limits hold is kept by a {@link Store} when it changes, and read from it the first time it is needed,
 * as the process of an app is often killed, and a pause that is over after every start, or a count of videos that
 * starts at 0 every time, is no limit. The limits do not know where it is kept.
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

    /** What the limits hold, so that it can be kept when it changes. */
    record State(long botPauseUntilMillis, long botPauseLengthMillis, long day, int readToday) {
    }

    /** Keeps the state of the limits. Used off the main thread. */
    interface Store {
        /** @return The state that was kept, or null if there is none. */
        @Nullable
        State load();

        void save(State state);
    }

    private final LongSupplier clock;
    private final ZoneId zone;
    private final int dailyCap;
    @Nullable
    private final Store store;
    private boolean loaded;

    private long nextReadMillis;
    private long botPauseUntilMillis;
    private long botPauseLengthMillis;
    private long day = Long.MIN_VALUE;
    private int readToday;

    AiSupplyLimits(LongSupplier clock, ZoneId zone, int dailyCap) {
        this(clock, zone, dailyCap, null);
    }

    AiSupplyLimits(LongSupplier clock, ZoneId zone, int dailyCap, @Nullable Store store) {
        this.clock = clock;
        this.zone = zone;
        this.dailyCap = dailyCap;
        this.store = store;
    }

    /** Reads what was kept, once. A pause that is further away than the longest one is a clock that changed. */
    private void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        if (store == null) {
            return;
        }
        State state;
        try {
            state = store.load();
        } catch (RuntimeException ex) {
            return;
        }
        if (state == null) {
            return;
        }
        final long now = clock.getAsLong();
        botPauseUntilMillis = Math.max(0, Math.min(state.botPauseUntilMillis(), now + MAX_BOT_PAUSE_MILLIS));
        botPauseLengthMillis = Math.max(0, Math.min(state.botPauseLengthMillis(), MAX_BOT_PAUSE_MILLIS));
        day = state.day();
        readToday = Math.max(0, state.readToday());
    }

    private void save() {
        if (store == null) {
            return;
        }
        try {
            store.save(new State(botPauseUntilMillis, botPauseLengthMillis, day, readToday));
        } catch (RuntimeException ignored) {
            // Not kept, and the limits are those of this process.
        }
    }

    private void rollOverDay(long now) {
        final long today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay();
        if (today != day) {
            day = today;
            readToday = 0;
        }
    }

    synchronized Verdict check() {
        load();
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
        load();
        return Math.max(0, botPauseUntilMillis - clock.getAsLong());
    }

    /** A video is about to be read. */
    synchronized void recordRead() {
        load();
        final long now = clock.getAsLong();
        rollOverDay(now);
        readToday++;
        nextReadMillis = now + READ_INTERVAL_MILLIS;
        save();
    }

    /** YouTube took the app for a bot. A second one while the pause lasts does not make it longer. */
    synchronized void botCheck() {
        load();
        final long now = clock.getAsLong();
        if (now < botPauseUntilMillis) {
            return;
        }
        botPauseLengthMillis = botPauseLengthMillis == 0
                ? FIRST_BOT_PAUSE_MILLIS : Math.min(botPauseLengthMillis * 2, MAX_BOT_PAUSE_MILLIS);
        botPauseUntilMillis = now + botPauseLengthMillis;
        save();
    }

    /** A video was read without a bot check. */
    synchronized void readSucceeded() {
        load();
        if (botPauseLengthMillis != 0) {
            botPauseLengthMillis = 0;
            save();
        }
    }

    synchronized int readToday() {
        load();
        rollOverDay(clock.getAsLong());
        return readToday;
    }
}
