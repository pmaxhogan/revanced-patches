package app.morphe.extension.youtube.patches.originaltitles;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.utils.Utils;

/**
 * Keeps the limits of the supply of captions in the preferences of the app, in a file of their own, like the
 * other small states of the extension, so that no setting and no change of an upstream file is needed.
 * The first read of the file touches the disk, so the limits are only used off the main thread, and a change
 * is written in the background.
 */
final class AiSupplyLimitsStore implements AiSupplyLimits.Store {

    private static final String PREFERENCES_NAME = "vantage_ai_titles_supply_limits";
    private static final String KEY_BOT_PAUSE_UNTIL = "bot_pause_until";
    private static final String KEY_BOT_PAUSE_LENGTH = "bot_pause_length";
    private static final String KEY_DAY = "day";
    private static final String KEY_READ_TODAY = "read_today";

    @Nullable
    private SharedPreferences preferences() {
        Context context = Utils.getContext();
        return context == null ? null : context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    @Nullable
    @Override
    public AiSupplyLimits.State load() {
        SharedPreferences preferences = preferences();
        if (preferences == null || !preferences.contains(KEY_DAY)) {
            return null;
        }
        return new AiSupplyLimits.State(
                preferences.getLong(KEY_BOT_PAUSE_UNTIL, 0),
                preferences.getLong(KEY_BOT_PAUSE_LENGTH, 0),
                preferences.getLong(KEY_DAY, 0),
                preferences.getInt(KEY_READ_TODAY, 0));
    }

    @Override
    public void save(AiSupplyLimits.State state) {
        SharedPreferences preferences = preferences();
        if (preferences == null) {
            return;
        }
        preferences.edit()
                .putLong(KEY_BOT_PAUSE_UNTIL, state.botPauseUntilMillis())
                .putLong(KEY_BOT_PAUSE_LENGTH, state.botPauseLengthMillis())
                .putLong(KEY_DAY, state.day())
                .putInt(KEY_READ_TODAY, state.readToday())
                .apply();
    }
}
