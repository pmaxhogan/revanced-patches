package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The parts of supplying the captions of a video to a retitle server that need no network or Android code,
 * so they can be tested: which caption track to use, the captions as the server wants them, and the body
 * of the request. {@link AiTranscriptSupplier} reads the video from YouTube and sends the body.
 */
final class AiTranscript {

    /** Segments of a transcript that are sent at most. */
    static final int MAX_SEGMENTS = 12_000;

    /** The server refuses a body over 2 MB, so a body is made smaller than that. */
    static final int MAX_BODY_BYTES = 1_800_000;

    static final int MAX_DESCRIPTION_CHARS = 500;

    /**
     * The player client of the request, the same as the one of the titles server, which is the one measured
     * to answer with the captions of a video and with {@code isCrawlable}. Both are read signed out.
     */
    static final String CLIENT_NAME = "ANDROID";
    static final String CLIENT_VERSION = "21.26.364";
    static final String CLIENT_HEADER_NAME = "3";
    static final String USER_AGENT = "com.google.android.youtube/" + CLIENT_VERSION + " (Linux; U; Android 11) gzip";

    /** @return The body of the player request of a video. */
    static byte[] playerRequestBody(String videoId) throws JSONException {
        JSONObject client = new JSONObject()
                .put("clientName", CLIENT_NAME)
                .put("clientVersion", CLIENT_VERSION)
                .put("androidSdkVersion", 30)
                .put("osName", "Android")
                .put("osVersion", "11")
                .put("hl", "en")
                .put("gl", "US");
        return new JSONObject()
                .put("context", new JSONObject().put("client", client))
                .put("videoId", videoId)
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)
                .toString().getBytes(StandardCharsets.UTF_8);
    }

    private static final Pattern ORIGINAL_WORD = Pattern.compile("\\boriginal\\b", Pattern.CASE_INSENSITIVE);

    private AiTranscript() {
    }

    /** A caption track of the player response. */
    record Track(String baseUrl, String languageCode, boolean automatic) {
        String kind() {
            return automatic ? "asr" : "manual";
        }
    }

    /** A line of a transcript, as {@code [startMilliseconds, text]}. */
    record Segment(long startMs, String text) {
    }

    /**
     * The caption tracks of a video that can be read.
     *
     * @param ambiguous If the video has several automatic tracks, as a video that is dubbed by a model has one
     *                  for each dub, and the language of its original audio cannot be told. Nothing is known
     *                  then of the captions of the video, and not even that it has none, so it is not supplied.
     */
    record Tracks(List<Track> tracks, boolean ambiguous) {
    }

    /** In the address of a caption track that a newer model of YouTube wrote. */
    private static final String MODEL_VARIANT = "variant=gemini";

    /**
     * @return The tracks of the player response that hold captions of the video itself:
     *         not the translated ones, and not the ones a model wrote that are not automatic captions.
     *         Where the language of the original audio of the video is known, see {@link #originalLanguage},
     *         only the tracks in that language are kept, the manual ones too.
     *         <p>
     *         The automatic captions of a video can themselves be a variant of a model: on a video with
     *         dubbed audio the automatic track of the original language was measured to be one, with no
     *         other track in that language. Such a track is the speech of the video and is kept, unless
     *         the video also has automatic captions in that language that are not a variant.
     */
    static Tracks parseTracks(JSONObject player) throws JSONException {
        List<Track> tracks = new ArrayList<>();
        JSONObject captions = player.optJSONObject("captions");
        JSONObject renderer = captions == null ? null : captions.optJSONObject("playerCaptionsTracklistRenderer");
        JSONArray array = renderer == null ? null : renderer.optJSONArray("captionTracks");
        if (array == null) {
            return new Tracks(tracks, false);
        }
        for (int i = 0; i < array.length(); i++) {
            JSONObject entry = array.optJSONObject(i);
            if (entry == null) {
                continue;
            }
            String baseUrl = entry.optString("baseUrl", "");
            final boolean automatic = "asr".equals(entry.optString("kind"));
            if (baseUrl.isEmpty() || baseUrl.contains("tlang=")
                    || (baseUrl.contains(MODEL_VARIANT) && !automatic)) {
                continue;
            }
            String language = entry.optString("languageCode", "");
            if (language.isEmpty()) {
                language = languageOfUrl(baseUrl);
            }
            tracks.add(new Track(baseUrl, language, automatic));
        }
        tracks = withoutDoubledVariants(tracks);
        // A video with several audio tracks has captions for each dub, and an automatic track for each one.
        // Only the tracks in the language of the original audio are the speech of the video itself, and a
        // video that has none has no captions, which is a fact the server can be told.
        final String original = originalLanguage(player, renderer);
        List<Track> kept = new ArrayList<>();
        if (original != null) {
            for (Track track : tracks) {
                if (baseLanguage(track.languageCode()).equals(original)) {
                    kept.add(track);
                }
            }
            return new Tracks(kept, false);
        }
        int automatic = 0;
        for (Track track : tracks) {
            if (track.automatic()) {
                automatic++;
            }
        }
        if (automatic <= 1) {
            return new Tracks(tracks, false);
        }
        // Several automatic tracks and no way to tell the original: none of them is trusted, and as it is
        // not known if the video has captions, it is not supplied.
        for (Track track : tracks) {
            if (!track.automatic()) {
                kept.add(track);
            }
        }
        return new Tracks(kept, true);
    }

    /**
     * @return The tracks without the automatic ones that are a variant of a model where the video has
     *         another automatic track in the same language: the two hold the same speech.
     */
    private static List<Track> withoutDoubledVariants(List<Track> tracks) {
        List<Track> kept = new ArrayList<>();
        for (Track track : tracks) {
            boolean doubled = false;
            if (track.automatic() && track.baseUrl().contains(MODEL_VARIANT)) {
                for (Track other : tracks) {
                    if (other.automatic() && !other.baseUrl().contains(MODEL_VARIANT)
                            && baseLanguage(other.languageCode()).equals(baseLanguage(track.languageCode()))) {
                        doubled = true;
                        break;
                    }
                }
            }
            if (!doubled) {
                kept.add(track);
            }
        }
        return kept;
    }

    /**
     * @return The language of the original audio of a video, such as {@code en}, or null if it cannot be told.
     *         The id of the original audio track ends in {@code .4} ({@code en-US.4}), and the ones that were dubbed
     *         by a model in {@code .10}. The formats of the stream say the same in words, which is the fallback:
     *         the track that is not dubbed by a model and is the default or called original.
     */
    @Nullable
    static String originalLanguage(JSONObject player, JSONObject captionsRenderer) {
        JSONArray audioTracks = captionsRenderer.optJSONArray("audioTracks");
        for (int i = 0; audioTracks != null && i < audioTracks.length(); i++) {
            JSONObject audio = audioTracks.optJSONObject(i);
            String id = audio == null ? "" : audio.optString("audioTrackId", "");
            if (id.endsWith(".4") && id.length() > 2) {
                return baseLanguage(id.substring(0, id.length() - 2));
            }
        }
        JSONObject streamingData = player.optJSONObject("streamingData");
        JSONArray formats = streamingData == null ? null : streamingData.optJSONArray("adaptiveFormats");
        for (int i = 0; formats != null && i < formats.length(); i++) {
            JSONObject format = formats.optJSONObject(i);
            JSONObject audio = format == null ? null : format.optJSONObject("audioTrack");
            if (audio == null || audio.optBoolean("isAutoDubbed", false)) {
                continue;
            }
            String id = audio.optString("id", "");
            final int dot = id.lastIndexOf('.');
            if (dot <= 0) {
                continue;
            }
            if (audio.optBoolean("audioIsDefault", false)
                    || ORIGINAL_WORD.matcher(audio.optString("displayName", "")).find()) {
                return baseLanguage(id.substring(0, dot));
            }
        }
        return null;
    }

    /**
     * Chooses the track to read. The language of a video is the one its automatic captions are in, as they are made
     * from what is spoken, so a manual track in that language comes first, then the automatic track.
     * Where there are no automatic captions the language is not known and the first manual track is used.
     * A translated track is never used.
     *
     * @return The track, or null if the video has none.
     */
    @Nullable
    static Track chooseTrack(List<Track> tracks) {
        Track automatic = null;
        for (Track track : tracks) {
            if (track.automatic()) {
                automatic = track;
                break;
            }
        }
        if (automatic != null) {
            final String language = baseLanguage(automatic.languageCode());
            for (Track track : tracks) {
                if (!track.automatic() && baseLanguage(track.languageCode()).equals(language)) {
                    return track;
                }
            }
            return automatic;
        }
        for (Track track : tracks) {
            if (!track.automatic()) {
                return track;
            }
        }
        return null;
    }

    /** @return The language without its region, such as {@code en} for {@code en-GB}, in lowercase. */
    static String baseLanguage(@Nullable String languageCode) {
        if (languageCode == null) {
            return "";
        }
        String lower = languageCode.toLowerCase(Locale.ROOT);
        int end = lower.length();
        for (int i = 0; i < lower.length(); i++) {
            if (lower.charAt(i) == '-' || lower.charAt(i) == '_') {
                end = i;
                break;
            }
        }
        return lower.substring(0, end);
    }

    private static String languageOfUrl(String url) {
        for (String prefix : new String[]{"&lang=", "?lang="}) {
            int index = url.indexOf(prefix);
            if (index >= 0) {
                index += prefix.length();
                int end = url.indexOf('&', index);
                return end < 0 ? url.substring(index) : url.substring(index, end);
            }
        }
        return "";
    }

    /**
     * @return The address of the captions as JSON: the format that is in the address is replaced.
     */
    static String captionUrl(String baseUrl) {
        String url = baseUrl.replaceAll("&fmt=[^&]*", "").replaceAll("\\?fmt=[^&]*&?", "?");
        return url + (url.endsWith("?") ? "" : "&") + "fmt=json3";
    }

    /**
     * @return If the address is an https address of YouTube, the only place the captions are read from.
     */
    static boolean isYouTubeUrl(@Nullable String url) {
        if (url == null) {
            return false;
        }
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getRawUserInfo() == null && host != null
                    && (host.equalsIgnoreCase("youtube.com") || host.toLowerCase(Locale.ROOT).endsWith(".youtube.com"));
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * @param json The captions as JSON.
     * @return The lines of the captions in order, without the empty ones. The events that only scroll the
     *         caption window of automatic captions, which repeat the time of real lines, are not lines.
     * @throws JSONException If the captions are not JSON.
     */
    static List<Segment> parseJson3(String json) throws JSONException {
        List<Segment> segments = new ArrayList<>();
        JSONArray events = new JSONObject(json).optJSONArray("events");
        if (events == null) {
            return segments;
        }
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event == null || event.optInt("aAppend", 0) == 1) {
                continue;
            }
            JSONArray parts = event.optJSONArray("segs");
            final long startMs = event.optLong("tStartMs", -1);
            if (parts == null || startMs < 0) {
                continue;
            }
            StringBuilder text = new StringBuilder();
            for (int j = 0; j < parts.length(); j++) {
                JSONObject part = parts.optJSONObject(j);
                if (part != null) {
                    text.append(part.optString("utf8", ""));
                }
            }
            String line = text.toString().replace('\n', ' ').trim();
            if (!line.isEmpty()) {
                segments.add(new Segment(startMs, line));
            }
        }
        return segments;
    }

    /**
     * @return At most {@code max} of the segments: every k-th one, so the whole video stays covered.
     */
    static List<Segment> thin(List<Segment> segments, int max) {
        if (max < 1 || segments.size() <= max) {
            return segments;
        }
        final int k = (segments.size() + max - 1) / max;
        List<Segment> thinned = new ArrayList<>(max);
        for (int i = 0; i < segments.size(); i += k) {
            thinned.add(segments.get(i));
        }
        return thinned;
    }

    /** @return If the answer of the player refuses the request because it is taken for a bot, which says nothing about the video. */
    static boolean isBotCheck(@Nullable JSONObject playabilityStatus) {
        return playabilityStatus != null
                && playabilityStatus.toString().toLowerCase(Locale.ROOT).contains("not a bot");
    }

    /**
     * @return If YouTube refuses a read with a status that says it takes the app for a bot or limits it,
     *         which says nothing about the video: 429 or 403.
     */
    static boolean isBotCheckStatus(int status) {
        return status == 429 || status == 403;
    }

    /**
     * @return If the player says the video is gone or private: its status is {@code ERROR}, or its reason
     *         says the video is private. Any other refusal, such as a bot check, an outdated client, a rate
     *         limit or a restriction of the region or the age, says nothing reliable about the video.
     */
    static boolean isGoneOrPrivate(@Nullable JSONObject playabilityStatus) {
        if (playabilityStatus == null || isBotCheck(playabilityStatus)) {
            return false;
        }
        return "ERROR".equals(playabilityStatus.optString("status"))
                || playabilityStatus.optString("reason", "").toLowerCase(Locale.ROOT).contains("private");
    }

    /**
     * @param videoDetails The {@code videoDetails} of the player response.
     * @return The video as the server wants it. The fields are the ones of the player response; the ones
     *         it does not carry are the ones the protocol says how to fill. {@code isCrawlable} is copied as it
     *         is, and is left out when there is none, which {@link #canBeSupplied} does not accept.
     */
    static JSONObject video(JSONObject videoDetails) throws JSONException {
        JSONObject video = new JSONObject();
        video.put("title", videoDetails.optString("title", ""));
        video.put("author", videoDetails.optString("author", ""));
        video.put("channelId", videoDetails.optString("channelId", ""));
        video.put("lengthSeconds", number(videoDetails, "lengthSeconds", 0));
        video.put("viewCount", videoDetails.has("viewCount")
                ? number(videoDetails, "viewCount", JSONObject.NULL) : JSONObject.NULL);
        JSONArray keywords = new JSONArray();
        JSONArray source = videoDetails.optJSONArray("keywords");
        for (int i = 0; source != null && i < source.length(); i++) {
            String keyword = source.optString(i, "");
            if (!keyword.isEmpty()) {
                keywords.put(keyword);
            }
        }
        video.put("keywords", keywords);
        video.put("shortDescription", firstChars(videoDetails.optString("shortDescription", ""), MAX_DESCRIPTION_CHARS));
        // The string the player response has for the uploads of music, else null.
        video.put("musicVideoType", videoDetails.opt("musicVideoType") instanceof String type ? type : JSONObject.NULL);
        video.put("isLive", videoDetails.optBoolean("isLive", false));
        video.put("isLiveContent", videoDetails.optBoolean("isLiveContent", false));
        video.put("isUpcoming", videoDetails.optBoolean("isUpcoming", false));
        video.put("isPrivate", videoDetails.optBoolean("isPrivate", false));
        if (videoDetails.has("isCrawlable")) {
            video.put("isCrawlable", videoDetails.optBoolean("isCrawlable"));
        }
        return video;
    }

    /**
     * @return If the video can be supplied: the server needs {@code isCrawlable} to tell if it is public,
     *         and does not take a video without it.
     */
    static boolean canBeSupplied(JSONObject videoDetails) {
        return videoDetails.opt("isCrawlable") instanceof Boolean;
    }

    /** The player response writes numbers as strings. */
    private static Object number(JSONObject json, String key, Object fallback) {
        Object value = json.opt(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String string) {
            try {
                return Long.parseLong(string.trim());
            } catch (NumberFormatException ignored) {
                // Not a number.
            }
        }
        return fallback;
    }

    /** @return The first characters of the text, without half of a character that is made of two. */
    static String firstChars(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = max;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    /**
     * @return The body of a supply of a video: its details, the track the segments are from (null if the
     *         video has none) and at most {@link #MAX_SEGMENTS} segments, made smaller than
     *         {@link #MAX_BODY_BYTES} by keeping every k-th segment, or null if even a single segment is too large.
     */
    @Nullable
    static byte[] supplyBody(String videoId, JSONObject videoDetails, @Nullable Track track,
                             List<Segment> segments) throws JSONException {
        JSONObject video = video(videoDetails);
        List<Segment> kept = thin(segments, MAX_SEGMENTS);
        while (true) {
            byte[] body = encode(videoId, video, track, kept);
            if (body.length <= MAX_BODY_BYTES) {
                return body;
            }
            if (kept.size() <= 1) {
                return null;
            }
            kept = thin(kept, kept.size() / 2);
        }
    }

    private static byte[] encode(String videoId, JSONObject video, @Nullable Track track,
                                 List<Segment> segments) throws JSONException {
        JSONObject supply = new JSONObject();
        supply.put("video", video);
        if (track == null) {
            supply.put("track", JSONObject.NULL);
        } else {
            supply.put("track", new JSONObject()
                    .put("languageCode", track.languageCode())
                    .put("kind", track.kind()));
        }
        JSONArray lines = new JSONArray();
        for (Segment segment : segments) {
            lines.put(new JSONArray().put(segment.startMs()).put(segment.text()));
        }
        supply.put("segments", lines);
        return new JSONObject().put("videoId", videoId).put("supply", supply)
                .toString().getBytes(StandardCharsets.UTF_8);
    }

    /** @return The body for a video that the player refuses, such as a private or removed one. */
    static byte[] unavailableBody(String videoId) throws JSONException {
        return new JSONObject().put("videoId", videoId)
                .put("supply", new JSONObject().put("unavailable", true))
                .toString().getBytes(StandardCharsets.UTF_8);
    }
}
