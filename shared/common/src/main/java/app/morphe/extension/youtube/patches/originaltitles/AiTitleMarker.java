package app.morphe.extension.youtube.patches.originaltitles;

import android.text.SpannableString;
import android.text.Spanned;

import androidx.annotation.Nullable;

import app.morphe.extension.shared.patches.LithoRelayoutPatch;

/**
 * Vantage-only. What tells an AI title apart from a DeArrow title and from an original title:
 * a sparkle in front of it, where DeArrow titles have the DeArrow icon, and the span that
 * lays a text out again when the AI title of its video arrives.
 */
final class AiTitleMarker {

    /** A sparkle and a space. The marker is text, so it is copied with the title. */
    static final String MARKER = "\u2726 ";

    private AiTitleMarker() {
    }

    /**
     * Marks the Litho texts that show the title of a video whose AI title is being asked for.
     * The texts are laid out again when the answer arrives, whatever it is.
     */
    private record AiPendingSpan(String videoId) implements LithoRelayoutPatch.RelayoutSpan {
        @Override
        public boolean isOutdated() {
            return !VantageAiTitles.isPending(videoId);
        }
    }

    /**
     * @return If the title is an AI title, that is not a DeArrow title, and so is shown with the marker.
     */
    static boolean isShown(@Nullable String title) {
        return VantageAiTitles.isAiText(title);
    }

    static String addMarker(String title) {
        return MARKER + title;
    }

    /**
     * @return If the text starts with the marker, so it is a title that was already marked.
     */
    static boolean hasMarker(@Nullable CharSequence text) {
        return text != null && text.length() >= MARKER.length()
                && text.subSequence(0, MARKER.length()).toString().equals(MARKER);
    }

    /**
     * @return The span for a text that is laid out again when the AI title of the video arrives,
     *         or null if the AI title of the video is not being asked for.
     */
    @Nullable
    static LithoRelayoutPatch.RelayoutSpan pendingSpan(String videoId) {
        return VantageAiTitles.isPending(videoId) ? new AiPendingSpan(videoId) : null;
    }

    /**
     * @return The text, the same object if the AI title of the video is not being asked for,
     *         or a copy of it with the span that lays it out again when the answer arrives.
     */
    static CharSequence withPending(CharSequence text, String videoId) {
        LithoRelayoutPatch.RelayoutSpan span = pendingSpan(videoId);
        if (span == null || text.length() == 0) {
            return text;
        }
        SpannableString spanned = new SpannableString(text);
        spanned.setSpan(span, 0, spanned.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return spanned;
    }
}
