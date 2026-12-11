package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import java.util.function.LongSupplier;

/**
 * Stops all the requests to the retitle server, apart from the requests of the title of the other
 * services: the pause of {@code RequestBackoff} and the one of DeArrow are not used or changed.
 * <p>
 * After a temporary error (the server limits or pauses the requests, or it cannot be reached in time)
 * no request is sent until the time the server asked for, or 5 minutes. After a refused token
 * no request is sent until the settings change.
 */
final class AiTitleBackoff {

    private final LongSupplier clock;

    private long pausedUntilMillis;

    /** The settings the token was refused with, or null if it was not refused. */
    @Nullable
    private String refusedSettings;

    AiTitleBackoff(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * @param settings The current settings, such as the server address and the token, which are
     *                 only compared with the settings the token was refused with.
     */
    synchronized boolean canRequest(String settings) {
        if (refusedSettings != null) {
            if (refusedSettings.equals(settings)) {
                return false;
            }
            refusedSettings = null;
        }
        return clock.getAsLong() >= pausedUntilMillis;
    }

    /** The requests stop for the time, which is never shortened by an error of a request sent before. */
    synchronized void pauseFor(long seconds) {
        final long until = clock.getAsLong() + (seconds > 0 ? seconds : AiTitleProtocol.DEFAULT_PAUSE_SECONDS) * 1000;
        pausedUntilMillis = Math.max(pausedUntilMillis, until);
    }

    /** A timeout or a network error. */
    synchronized void networkError() {
        pauseFor(AiTitleProtocol.DEFAULT_PAUSE_SECONDS);
    }

    synchronized void unauthorized(String settings) {
        refusedSettings = settings;
    }

    synchronized long pauseRemainingMillis() {
        return Math.max(0, pausedUntilMillis - clock.getAsLong());
    }
}
