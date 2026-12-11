package app.morphe.extension.youtube.patches.originaltitles;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The client side of the retitle protocol, without any network or Android code so it can be tested:
 * the hashes that name a video to the server without sending its id, the parsing of the answers,
 * and the checks of what the user typed in the settings.
 * <p>
 * A retitle server answers a lookup by the first 4 hex characters of the SHA-256 of the video id with
 * every entry it holds under that prefix, and the client picks its own entry by the first 32 hex characters.
 * Only the request that asks for a title to be generated carries the video id.
 */
final class AiTitleProtocol {

    static final int PREFIX_LENGTH = 4;
    static final int ENTRY_KEY_LENGTH = 32;

    /** Titles longer than this are not titles, and are not shown. YouTube allows 100. */
    static final int MAX_TITLE_LENGTH = 200;

    /** Time the requests stop when the server asks for no specific time. */
    static final long DEFAULT_PAUSE_SECONDS = 5 * 60;

    /** Longest time the requests stop because the server asked for it. */
    static final long MAX_PAUSE_SECONDS = 60 * 60;

    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");

    private AiTitleProtocol() {
    }

    /**
     * What a request found out, as far as the title of one video is concerned.
     */
    static final class Outcome {

        enum Kind {
            /** The server has a title: {@link #title}. */
            TITLE,
            /** There is no title, and the video is not asked about again before {@link #retryAtSeconds}. */
            NONE,
            /** The title is not ready, and is looked up again after {@link #retryAtSeconds}. */
            LOOK_UP_LATER,
            /** The server holds nothing for the video, so a title can be asked for. */
            NOT_FOUND,
            /**
             * The server cannot read the video from YouTube, and the video is looked up again
             * after {@link #retryAtSeconds} unless this app supplies its captions.
             */
            NEED,
            /** The token may not supply captions: stop supplying until the settings change. */
            SUPPLY_NOT_ALLOWED,
            /** The token is missing, wrong or revoked: stop until the settings change. */
            UNAUTHORIZED,
            /** The server limits or pauses the requests: stop all requests for {@link #pauseSeconds}. */
            BACK_OFF,
            /** Anything else, such as an answer that is not understood. Only this video is left alone for a while. */
            FAILED,
        }

        final Kind kind;
        @Nullable
        final String title;
        /** Unix time in seconds, for {@link Kind#NONE} and {@link Kind#LOOK_UP_LATER}. */
        final long retryAtSeconds;
        /** Seconds, for {@link Kind#BACK_OFF}. */
        final long pauseSeconds;

        private Outcome(Kind kind, @Nullable String title, long retryAtSeconds, long pauseSeconds) {
            this.kind = kind;
            this.title = title;
            this.retryAtSeconds = retryAtSeconds;
            this.pauseSeconds = pauseSeconds;
        }

        static Outcome title(String title) {
            return new Outcome(Kind.TITLE, title, 0, 0);
        }

        static Outcome none(long retryAtSeconds) {
            return new Outcome(Kind.NONE, null, retryAtSeconds, 0);
        }

        static Outcome lookUpLater(long retryAtSeconds) {
            return new Outcome(Kind.LOOK_UP_LATER, null, retryAtSeconds, 0);
        }

        static Outcome notFound() {
            return new Outcome(Kind.NOT_FOUND, null, 0, 0);
        }

        static Outcome need(long retryAtSeconds) {
            return new Outcome(Kind.NEED, null, retryAtSeconds, 0);
        }

        static Outcome supplyNotAllowed() {
            return new Outcome(Kind.SUPPLY_NOT_ALLOWED, null, 0, 0);
        }

        static Outcome unauthorized() {
            return new Outcome(Kind.UNAUTHORIZED, null, 0, 0);
        }

        static Outcome backOff(long pauseSeconds) {
            return new Outcome(Kind.BACK_OFF, null, 0, pauseSeconds);
        }

        static Outcome failed() {
            return new Outcome(Kind.FAILED, null, 0, 0);
        }
    }

    static boolean isVideoId(@Nullable String videoId) {
        return videoId != null && VIDEO_ID_PATTERN.matcher(videoId).matches();
    }

    /**
     * @return The SHA-256 of the video id as lowercase hex.
     */
    static String sha256Hex(String videoId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(videoId.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            // Every Java runtime has SHA-256.
            throw new IllegalStateException(ex);
        }
    }

    /**
     * @return The first 4 hex characters of the hash, the only part of it that is sent in a lookup.
     */
    static String prefix(String videoId) {
        return sha256Hex(videoId).substring(0, PREFIX_LENGTH);
    }

    /**
     * @return The first 32 hex characters of the hash, the key of the entry of the video in a lookup answer.
     */
    static String entryKey(String videoId) {
        return sha256Hex(videoId).substring(0, ENTRY_KEY_LENGTH);
    }

    /**
     * @return The base address with no trailing slash, or null if it is empty or not usable. Only https
     *         addresses are used, so the token is never sent without encryption, and addresses with
     *         credentials, a query or a fragment are not used.
     */
    @Nullable
    static String normalizeBaseUrl(@Nullable String url) {
        if (url == null) {
            return null;
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty() || WHITESPACE_PATTERN.matcher(trimmed).find()) {
            return null;
        }
        try {
            URI uri = new URI(trimmed);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isEmpty()
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return null;
            }
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            return "https://" + uri.getRawAuthority() + path;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * @return The token, or null if it cannot be sent as a header value. An empty token is valid,
     *         as a server in public mode needs none.
     */
    @Nullable
    static String normalizeToken(@Nullable String token) {
        if (token == null) {
            return "";
        }
        String trimmed = token.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                return null;
            }
        }
        return trimmed;
    }

    /**
     * @return The title as it is shown, or null if there is none. Control characters and the characters
     *         that change the direction of the text are removed, the whitespace is made of single spaces,
     *         and a title that is empty or too long is not a title.
     */
    @Nullable
    static String cleanTitle(@Nullable String title) {
        if (title == null) {
            return null;
        }
        StringBuilder builder = new StringBuilder(title.length());
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (Character.isISOControl(c) && !Character.isWhitespace(c)) {
                continue;
            }
            if ((c >= '\u202a' && c <= '\u202e') || (c >= '\u2066' && c <= '\u2069') || c == '\u200e' || c == '\u200f') {
                continue;
            }
            builder.append(c);
        }
        String cleaned = WHITESPACE_PATTERN.matcher(builder).replaceAll(" ").trim();
        return cleaned.isEmpty() || cleaned.length() > MAX_TITLE_LENGTH ? null : cleaned;
    }

    /**
     * @param header The Retry-After header in seconds, or null.
     * @return The seconds the requests stop for, from {@link #DEFAULT_PAUSE_SECONDS}
     *         if the header is missing or is not a number of seconds, up to {@link #MAX_PAUSE_SECONDS}.
     */
    static long parsePauseSeconds(@Nullable String header) {
        if (header != null) {
            try {
                final long seconds = Long.parseLong(header.trim());
                if (seconds > 0) {
                    return Math.min(seconds, MAX_PAUSE_SECONDS);
                }
            } catch (NumberFormatException ignored) {
                // The time can also be a date, which is not used.
            }
        }
        return DEFAULT_PAUSE_SECONDS;
    }

    /**
     * @param status      Response code of {@code GET /v1/titles/{prefix}}.
     * @param body        Response body, or null if none.
     * @param retryAfter  Retry-After header, or null.
     * @param nowSeconds  Unix time in seconds.
     */
    static Outcome parseLookup(int status, @Nullable String body, String videoId,
                               @Nullable String retryAfter, long nowSeconds) {
        // A 404 is not "no entry": the server answers a prefix it holds nothing for with 200 and no entries.
        // A 404 is an address that is not the server, which must not be sent a video id.
        if (status != 200) {
            return parseError(status, retryAfter);
        }
        try {
            JSONObject entries = new JSONObject(body == null ? "" : body).optJSONObject("entries");
            JSONObject entry = entries == null ? null : entries.optJSONObject(entryKey(videoId));
            if (entry == null) {
                return Outcome.notFound();
            }
            return entryOutcome(entry, nowSeconds);
        } catch (Exception ex) {
            return Outcome.failed();
        }
    }

    /**
     * @param status Response code of {@code POST /v1/titles}.
     */
    static Outcome parseGenerate(int status, @Nullable String body, @Nullable String retryAfter, long nowSeconds) {
        if (status != 200 && status != 202) {
            return parseError(status, retryAfter);
        }
        try {
            JSONObject json = new JSONObject(body == null ? "" : body);
            String state = json.optString("status");
            if (status == 202 || "pending".equals(state)) {
                return Outcome.lookUpLater(retryAt(json, nowSeconds));
            }
            if ("ok".equals(state)) {
                String title = cleanTitle(json.optString("title", null));
                return title == null ? Outcome.none(nowSeconds + DEFAULT_PAUSE_SECONDS) : Outcome.title(title);
            }
            if ("none".equals(state)) {
                return Outcome.none(retryAt(json, nowSeconds));
            }
            if ("need".equals(state)) {
                return Outcome.need(retryAt(json, nowSeconds));
            }
            return Outcome.failed();
        } catch (Exception ex) {
            return Outcome.failed();
        }
    }

    /**
     * @param status Response code of {@code POST /v1/titles} that carried captions. The answers are those of
     *               {@link #parseGenerate}, and a 403 is a token that may not supply.
     *               The 400 and 413 answers, and any other 403, are {@link Outcome.Kind#FAILED}: the same body
     *               would be refused again, so the video is left alone for hours and not read again.
     */
    static Outcome parseSupply(int status, @Nullable String body, @Nullable String retryAfter, long nowSeconds) {
        if (status == 403) {
            try {
                if ("supply_not_allowed".equals(new JSONObject(body == null ? "" : body).optString("error"))) {
                    return Outcome.supplyNotAllowed();
                }
            } catch (Exception ignored) {
                // Not the answer of the server.
            }
            return Outcome.failed();
        }
        return parseGenerate(status, body, retryAfter, nowSeconds);
    }

    private static Outcome entryOutcome(JSONObject entry, long nowSeconds) {
        if (entry.has("title") && !entry.isNull("title")) {
            String title = cleanTitle(entry.optString("title", null));
            return title == null ? Outcome.none(nowSeconds + DEFAULT_PAUSE_SECONDS) : Outcome.title(title);
        }
        if (entry.optBoolean("none")) {
            // A video can be asked about again once the time of its entry has passed.
            if (entry.has("retryAfter") && entry.optLong("retryAfter") > 0 && entry.optLong("retryAfter") <= nowSeconds) {
                return Outcome.notFound();
            }
            return Outcome.none(retryAt(entry, nowSeconds));
        }
        return Outcome.none(nowSeconds + DEFAULT_PAUSE_SECONDS);
    }

    /** @return The time from the server, or a default time from now if there is none or it has passed. */
    private static long retryAt(JSONObject json, long nowSeconds) {
        final long retryAt = json.optLong("retryAfter", 0);
        return retryAt > nowSeconds ? retryAt : nowSeconds + DEFAULT_PAUSE_SECONDS;
    }

    private static Outcome parseError(int status, @Nullable String retryAfter) {
        if (status == 401) {
            return Outcome.unauthorized();
        }
        if (status == 429 || (status >= 500 && status <= 599)) {
            return Outcome.backOff(parsePauseSeconds(retryAfter));
        }
        return Outcome.failed();
    }
}
