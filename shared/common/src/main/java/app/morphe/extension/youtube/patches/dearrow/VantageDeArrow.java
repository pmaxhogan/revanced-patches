package app.morphe.extension.youtube.patches.dearrow;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.Set;

import app.morphe.extension.shared.utils.Utils;

/**
 * Vantage-only. Kept in its own file so the fork's delta in {@link DeArrowBrandingRequest} stays one line.
 * <p>
 * A video with no DeArrow title can be a video nobody submitted a title for, or a video whose chosen
 * submission is the original title, which means the community decided to keep it. DeArrowTitle has
 * a null title for both, so the second case is remembered here when the branding is parsed.
 */
public final class VantageDeArrow {

    /** Videos whose submissions keep the original title, bounded like the branding cache. */
    private static final Set<String> keepsOriginalVideos = Collections.newSetFromMap(
            Collections.synchronizedMap(Utils.createSizeRestrictedMap(1000)));

    /**
     * Videos that DeArrow gave an answer for, an answer that it has no data for the video too. A failure
     * of the request, or an answer that is not JSON, is not one: DeArrow has not said then that it
     * has no title for the video.
     */
    private static final Set<String> answeredVideos = Collections.newSetFromMap(
            Collections.synchronizedMap(Utils.createSizeRestrictedMap(1000, true)));

    private VantageDeArrow() {
    }

    /**
     * @return If DeArrow answered for the video, so that it is known that it has no title if it gave none.
     */
    public static boolean wasAnswered(String videoId) {
        return answeredVideos.contains(videoId);
    }

    /**
     * Called when DeArrow answered for a video: its branding was parsed, or it has none (a 404).
     * Clears what an earlier answer said.
     *
     * @param titles The submitted titles, or null if the video has no branding.
     */
    static void noteSubmissions(String videoId, @Nullable JSONArray titles) {
        answeredVideos.add(videoId);
        if (keepsOriginal(titles)) {
            keepsOriginalVideos.add(videoId);
        } else {
            keepsOriginalVideos.remove(videoId);
        }
    }

    /**
     * @return If the last DeArrow answer for the video was to keep the original title.
     */
    public static boolean keepsOriginal(String videoId) {
        return keepsOriginalVideos.contains(videoId);
    }

    /**
     * Chooses the submission as {@code DeArrowBrandingRequest.findSubmission} does: the first one that is
     * locked or not downvoted.
     *
     * @return If the submission that is used is the original title.
     */
    static boolean keepsOriginal(@Nullable JSONArray submissions) {
        if (submissions == null) {
            return false;
        }
        for (int i = 0, length = submissions.length(); i < length; i++) {
            JSONObject submission = submissions.optJSONObject(i);
            if (submission == null || (!submission.optBoolean("locked") && submission.optInt("votes") < 0)) {
                continue;
            }
            return submission.optBoolean("original");
        }
        return false;
    }
}
